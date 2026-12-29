using System.Globalization;
using System.Net;
using System.Text.Json;
using Tsuzuki.Core.Library;
using Tsuzuki.Core.Proto;
using Tsuzuki.Core.Sources;
using Tsuzuki.Core.Sources.MangaDex;

namespace Tsuzuki.Core.Tracking;

public interface ITrackerByIdLookup
{
    Task<TrackSearchResult?> FindByIdAsync(string externalId, CancellationToken ct = default);
}

public sealed record TrackerWebLink(int TrackerId, string TrackerName, string Url);

public sealed class AutoTrackLinker(
    ILibraryStore library,
    TrackService tracking,
    MangaDexLinkStore links,
    MangaDexClient mangaDex,
    IReadOnlyList<ITracker> trackers,
    TimeProvider? clock = null,
    Func<bool>? online = null)
{
    private const int TitleTries = 3;
    private const int PauseTries = 12;

    private static readonly (int Id, string Service)[] Services =
    [
        (TrackerIds.Kitsu, "kt"),
        (TrackerIds.MangaUpdates, "mu"),
        (TrackerIds.AniList, "al"),
        (TrackerIds.MyAnimeList, "mal"),
    ];

    private static readonly IReadOnlySet<string> AllowedRatings = new HashSet<string> { "safe", "suggestive" };

    /// <summary>How long the run waits before it tries a held title again.</summary>
    private static readonly TimeSpan[] Waits =
    [
        TimeSpan.FromSeconds(15),
        TimeSpan.FromSeconds(30),
        TimeSpan.FromMinutes(1),
        TimeSpan.FromMinutes(2),
        TimeSpan.FromMinutes(5),
    ];

    /// <summary>Why a title could not be checked.</summary>
    private enum Fault
    {
        /// <summary>The site answered about this entry, or sent something Tsuzuki can't read.</summary>
        Title,

        /// <summary>No answer arrived.</summary>
        Connection,

        /// <summary>The site asked for a pause or is failing.</summary>
        Site,
    }

    private readonly record struct Outcome(bool Bound, bool Missed, Exception? Failure);

    private readonly TimeProvider time = clock ?? TimeProvider.System;
    private readonly Func<bool>? probe = online;

    private int linked;
    private int noLink;
    private int notChecked;
    private bool countsLoaded;
    private long heldTitle;
    private int tries;
    private bool heldBound;
    private bool heldMissed;
    private long retryAt;
    private bool sitePause;
    private string? run;
    private readonly SemaphoreSlim gate = new(1, 1);
    private readonly HashSet<int> waitingForSignIn = [];
    private readonly Queue<long> queue = new();
    private readonly HashSet<long> queued = [];
    private int queueTries;
    private IReadOnlyList<LibraryEntry>? runLibrary;

    public event EventHandler<(long MangaId, ITracker Tracker)>? Bound;

    /// <summary>Titles were put in line: the steps that link them, one a step, are needed.</summary>
    public event EventHandler? Queued;

    private bool enabled = true;

    public bool Enabled
    {
        get => enabled;
        set
        {
            enabled = value;
            if (!value) runLibrary = null;
        }
    }

    public string? Summary { get; private set; }

    public void Listen() => MangaDexLinkFeed.Register(ObserveAsync);

    private async Task ObserveAsync(string uuid, MangaAttributes attributes)
    {
        await links.StoreAsync(uuid, attributes.ContentRating, attributes.Links, time.GetUtcNow()).ConfigureAwait(false);
        if (!Enabled)
        {
            return;
        }
        foreach (var mangaId in await links.ResolveMangaIdsAsync(uuid).ConfigureAwait(false))
        {
            await LinkTitleAsync(mangaId).ConfigureAwait(false);
        }
    }

    public async Task LinkTitleAsync(long mangaId, CancellationToken ct = default)
    {
        if (!Enabled || ActiveLookups() is not { Count: > 0 } lookups)
        {
            return;
        }
        using var order = RequestOrder.Background();
        // One title at a time, whoever asks.
        await gate.WaitAsync(ct).ConfigureAwait(false);
        try
        {
            await LinkNowAsync(mangaId, lookups, ct).ConfigureAwait(false);
        }
        finally
        {
            gate.Release();
        }
    }

    /// <summary>Puts titles in line for the steps of the run, one a step, instead of asking for all of them at once. A title already in line is not added twice.</summary>
    public bool Queue(IEnumerable<long> mangaIds)
    {
        bool added;
        lock (queue)
        {
            added = false;
            foreach (var mangaId in mangaIds)
            {
                if (queued.Add(mangaId))
                {
                    queue.Enqueue(mangaId);
                    added = true;
                }
            }
        }
        if (added)
        {
            Queued?.Invoke(this, EventArgs.Empty);
        }
        return added;
    }

    /// <summary>True while titles wait for the next step.</summary>
    public bool HasQueuedTitles
    {
        get
        {
            lock (queue)
            {
                return queue.Count > 0;
            }
        }
    }

    private bool NextQueued(out long mangaId)
    {
        lock (queue)
        {
            if (queue.TryDequeue(out mangaId))
            {
                queued.Remove(mangaId);
                return true;
            }
            return false;
        }
    }

    /// <summary>Links one title of the run. True while the run goes on, also while it waits for a connection or a pause.</summary>
    public async Task<bool> BackfillStepAsync(CancellationToken ct = default)
    {
        if (!Enabled || ActiveLookups() is not { Count: > 0 } lookups)
        {
            return false;
        }
        using var order = RequestOrder.Background();
        // One title at a time, whoever asks.
        await gate.WaitAsync(ct).ConfigureAwait(false);
        try
        {
            return await StepAsync(lookups, ct).ConfigureAwait(false);
        }
        finally
        {
            gate.Release();
        }
    }

    private async Task<bool> StepAsync(List<(ITracker Tracker, ITrackerByIdLookup Lookup)> lookups, CancellationToken ct)
    {
        var now = time.GetUtcNow();
        if (Paused(now))
        {
            return true;
        }
        if (NextQueued(out var mangaId))
        {
            await LinkQueuedAsync(mangaId, lookups, ct).ConfigureAwait(false);
            return HasQueuedTitles || await CursorAsync().ConfigureAwait(false) is not null;
        }
        var cursor = await CursorAsync().ConfigureAwait(false);
        var key = RunKey(lookups);
        if (cursor is not null && !countsLoaded)
        {
            (linked, noLink, notChecked) = Parse(await links.ReadMetaAsync(MangaDexLinkStore.CountsKey).ConfigureAwait(false));
            // A run that an earlier version started did not say which trackers it links for. It is taken to link for these.
            run = await links.ReadMetaAsync(MangaDexLinkStore.RunKey).ConfigureAwait(false) ?? key;
            countsLoaded = true;
        }
        // A new run, or a tracker signed in while the run goes on: the titles before the cursor get that tracker too.
        // The start is saved at once, so a run that waits at its first title is still there after Tsuzuki is started again.
        var start = cursor is null || NewTracker(key);
        if (start)
        {
            linked = 0;
            noLink = 0;
            notChecked = 0;
            countsLoaded = true;
            run = key;
            LetGo();
            cursor = 0;
            await links.WriteMetaAsync(MangaDexLinkStore.CursorKey, "0").ConfigureAwait(false);
            await links.WriteMetaAsync(MangaDexLinkStore.RunKey, key).ConfigureAwait(false);
            await links.WriteMetaAsync(MangaDexLinkStore.CountsKey, "0:0:0").ConfigureAwait(false);
        }
        if (runLibrary is null || start)
        {
            runLibrary = await library.GetLibraryAsync(ct).ConfigureAwait(false);
        }
        var entry = runLibrary
            .Where(e => e.MangaId > (cursor ?? 0))
            .MinBy(e => e.MangaId);
        if (entry is null)
        {
            await FinishRunAsync(lookups).ConfigureAwait(false);
            return false;
        }
        // The run keeps one picture of the library. A title taken out, or merged into another, since then is not linked: the cursor moves on.
        if (!await library.IsVisibleFavouriteAsync(entry.MangaId, ct).ConfigureAwait(false))
        {
            await links.WriteMetaAsync(MangaDexLinkStore.CursorKey, entry.MangaId.ToString(CultureInfo.InvariantCulture)).ConfigureAwait(false);
            return true;
        }
        if (entry.MangaId != heldTitle)
        {
            LetGo();
            heldTitle = entry.MangaId;
        }
        var outcome = await LinkNowAsync(entry.MangaId, lookups, ct).ConfigureAwait(false);
        heldBound |= outcome.Bound;
        heldMissed |= outcome.Missed;
        if (outcome.Failure is { } failure)
        {
            var fault = Kind(failure);
            if (!LastTry(fault))
            {
                tries++;
                Hold(failure, fault, now, tries);
                return true;
            }
            notChecked++;
        }
        else if (heldBound)
        {
            linked++;
        }
        else if (heldMissed)
        {
            noLink++;
        }
        LetGo();
        await links.WriteMetaAsync(MangaDexLinkStore.CursorKey, entry.MangaId.ToString(CultureInfo.InvariantCulture)).ConfigureAwait(false);
        await links.WriteMetaAsync(MangaDexLinkStore.CountsKey, $"{linked}:{noLink}:{notChecked}").ConfigureAwait(false);
        return true;
    }

    private async Task LinkQueuedAsync(long mangaId, List<(ITracker Tracker, ITrackerByIdLookup Lookup)> lookups, CancellationToken ct)
    {
        var outcome = await LinkNowAsync(mangaId, lookups, ct).ConfigureAwait(false);
        if (outcome.Failure is not { } failure)
        {
            queueTries = 0;
            return;
        }
        var fault = Kind(failure);
        if (fault == Fault.Title)
        {
            // The next run tries this title again and says so in its summary.
            return;
        }
        // No connection, or the site asked for a pause: the title goes to the back of the line and is linked after it.
        queueTries++;
        Hold(failure, fault, time.GetUtcNow(), queueTries);
        Queue([mangaId]);
    }

    /// <summary>The trackers a run links for, with their accounts, so a run can tell whether one joined while it went on.</summary>
    private static string RunKey(List<(ITracker Tracker, ITrackerByIdLookup Lookup)> lookups) =>
        string.Join(";", lookups.Select(x => x.Tracker.Id.ToString(CultureInfo.InvariantCulture) + ":" + (x.Tracker.Account ?? string.Empty)));

    private bool NewTracker(string key) => run is { } earlier && key.Split(';').Any(entry => !earlier.Split(';').Contains(entry));

    /// <summary>The try about to come is the last one: three for a title that fails alone, twelve while nothing answers. While Windows says there is no connection, a try is never the last one.</summary>
    private bool LastTry(Fault fault) =>
        tries + 1 >= (fault == Fault.Title ? TitleTries : PauseTries) && (fault != Fault.Connection || probe?.Invoke() != false);

    private void Hold(Exception failure, Fault fault, DateTimeOffset now, int attempt)
    {
        sitePause = fault == Fault.Site;
        var until = failure is SiteBusyException busy ? busy.Until : now + Waits[Math.Min(attempt, Waits.Length) - 1];
        Volatile.Write(ref retryAt, until.ToUnixTimeMilliseconds());
    }

    private bool Paused(DateTimeOffset now) => Volatile.Read(ref retryAt) > now.ToUnixTimeMilliseconds();

    private void LetGo()
    {
        heldTitle = 0;
        tries = 0;
        heldBound = false;
        heldMissed = false;
    }

    /// <summary>The connection came back or somebody signed in: the run tries again at its next step, not after the wait. A pause the site asked for is kept.</summary>
    public void Wake()
    {
        lock (waitingForSignIn)
        {
            waitingForSignIn.Clear();
        }
        if (!Volatile.Read(ref sitePause))
        {
            Interlocked.Exchange(ref retryAt, 0);
        }
    }

    private async Task<Outcome> LinkNowAsync(long mangaId, List<(ITracker Tracker, ITrackerByIdLookup Lookup)> lookups, CancellationToken ct)
    {
        try
        {
            var tracks = await tracking.GetAsync(mangaId, ct).ConfigureAwait(false);
            var targets = new List<(ITracker Tracker, ITrackerByIdLookup Lookup)>();
            foreach (var lookup in lookups)
            {
                if (tracks.All(t => t.SyncId != lookup.Tracker.Id) && !await tracking.UnlinkedByHandAsync(mangaId, lookup.Tracker.Id).ConfigureAwait(false))
                {
                    targets.Add(lookup);
                }
            }
            if (targets.Count == 0 || await links.ResolveUuidAsync(mangaId).ConfigureAwait(false) is not { } uuid)
            {
                return new Outcome(false, false, null);
            }
            return await BindAsync(mangaId, uuid, targets, ct).ConfigureAwait(false);
        }
        catch (Exception e) when (e is not OperationCanceledException || !ct.IsCancellationRequested)
        {
            return new Outcome(false, false, e);
        }
    }

    private async Task<Outcome> BindAsync(long mangaId, string uuid, List<(ITracker Tracker, ITrackerByIdLookup Lookup)> targets, CancellationToken ct)
    {
        if (await EnsureLinksAsync(uuid, ct).ConfigureAwait(false) is not { } snapshot)
        {
            return new Outcome(false, false, null);
        }
        if (snapshot.ContentRating is { } rating && !AllowedRatings.Contains(rating))
        {
            return new Outcome(false, false, null);
        }
        var now = time.GetUtcNow();
        var bound = false;
        var missed = false;
        Exception? failure = null;
        foreach (var (tracker, lookup) in targets)
        {
            var service = Services.First(s => s.Id == tracker.Id).Service;
            var entry = snapshot.Links.FirstOrDefault(x => x.Service == service)?.ExternalId;
            if (await links.MissedAsync(uuid, service, entry, now).ConfigureAwait(false))
            {
                continue;
            }
            try
            {
                TrackSearchResult? found = null;
                if (entry is not null && TrackerLinks.Resolve(service, entry) is { } target)
                {
                    found = await lookup.FindByIdAsync(target.Id, ct).ConfigureAwait(false);
                }
                if (found is null)
                {
                    await links.MissAsync(uuid, service, entry, now).ConfigureAwait(false);
                    missed = true;
                    continue;
                }
                await tracking.BindAsync(mangaId, tracker, found, await HighestReadAsync(mangaId, ct).ConfigureAwait(false), ct).ConfigureAwait(false);
            }
            catch (TrackerSignInException)
            {
                // The sign-in ended: this tracker is left alone until somebody signs in again, and the others go on.
                lock (waitingForSignIn)
                {
                    waitingForSignIn.Add(tracker.Id);
                }
                tracking.AskToSignIn(tracker);
                continue;
            }
            catch (Exception e) when (e is not OperationCanceledException || !ct.IsCancellationRequested)
            {
                failure ??= e;
                continue;
            }
            await links.ClearMissAsync(uuid, service).ConfigureAwait(false);
            bound = true;
            foreach (var notify in Delegate.EnumerateInvocationList(Bound))
            {
                try
                {
                    notify(this, (mangaId, tracker));
                }
                catch (Exception e) when (e is System.Runtime.InteropServices.COMException or InvalidOperationException)
                {
                    System.Diagnostics.Trace.TraceError("Auto-link notification: {0}", e);
                }
            }
        }
        return new Outcome(bound, missed, failure);
    }

    private static Fault Kind(Exception e) => e switch
    {
        SiteBusyException or SourceBlockedException => Fault.Site,
        HttpRequestException { StatusCode: { } status } => (status == HttpStatusCode.TooManyRequests || (int)status >= 500) ? Fault.Site : Fault.Title,
        HttpRequestException { InnerException: JsonException } => Fault.Title,
        HttpRequestException { InnerException: null } => Fault.Title,
        HttpRequestException => Fault.Connection,
        OperationCanceledException => Fault.Connection,
        _ => Fault.Title,
    };

    private async Task<MangaDexTitleLinks?> EnsureLinksAsync(string uuid, CancellationToken ct)
    {
        if (await links.GetAsync(uuid).ConfigureAwait(false) is { } known
            && known.FetchedAt > time.GetUtcNow().AddDays(-MangaDexLinkStore.MissDays).ToUnixTimeSeconds())
        {
            return known;
        }
        if (await mangaDex.GetAsync<MangaResponse>($"/manga/{uuid}", ct).ConfigureAwait(false) is not { Data.Attributes: { } attributes })
        {
            return null;
        }
        await links.StoreAsync(uuid, attributes.ContentRating, attributes.Links, time.GetUtcNow()).ConfigureAwait(false);
        return await links.GetAsync(uuid).ConfigureAwait(false);
    }

    /// <summary>Trackers that are signed in and can look a title up by its id, in the order they are linked in. One whose sign-in ended is left out until somebody signs in again.</summary>
    private List<(ITracker Tracker, ITrackerByIdLookup Lookup)> ActiveLookups()
    {
        lock (waitingForSignIn)
        {
            return trackers
                .Where(t => t.SignedIn && t is ITrackerByIdLookup && !waitingForSignIn.Contains(t.Id))
                .Select(t => (Tracker: t, Lookup: (ITrackerByIdLookup)t))
                .OrderBy(x => Array.FindIndex(Services, s => s.Id == x.Tracker.Id))
                .ToList();
        }
    }

    private async Task<double> HighestReadAsync(long mangaId, CancellationToken ct) =>
        (await library.GetChaptersAsync(mangaId, ct).ConfigureAwait(false))
            .Where(c => c.Read && c.ChapterNumber > 0)
            .Select(c => c.ChapterNumber)
            .DefaultIfEmpty(0)
            .Max();

    private async Task<long?> CursorAsync()
    {
        var raw = await links.ReadMetaAsync(MangaDexLinkStore.CursorKey).ConfigureAwait(false);
        return raw is null ? null : long.Parse(raw, CultureInfo.InvariantCulture);
    }

    private static (int Linked, int NoLink, int NotChecked) Parse(string? counts)
    {
        var parts = (counts ?? string.Empty).Split(':');
        return (Part(0), Part(1), Part(2));

        int Part(int index) => parts.Length > index ? int.Parse(parts[index], CultureInfo.InvariantCulture) : 0;
    }

    private async Task FinishRunAsync(List<(ITracker Tracker, ITrackerByIdLookup Lookup)> lookups)
    {
        var names = string.Join(" and ", lookups.Select(x => x.Tracker.Name).Distinct());
        Summary = $"Linked {linked} titles to {names}. {noLink} have no link." + (notChecked > 0 ? $" {notChecked} could not be checked." : string.Empty);
        await links.WriteMetaAsync(MangaDexLinkStore.SummaryKey, Summary).ConfigureAwait(false);
        await links.RemoveMetaAsync(MangaDexLinkStore.CursorKey).ConfigureAwait(false);
        await links.RemoveMetaAsync(MangaDexLinkStore.CountsKey).ConfigureAwait(false);
        await links.RemoveMetaAsync(MangaDexLinkStore.RunKey).ConfigureAwait(false);
        linked = 0;
        noLink = 0;
        notChecked = 0;
        countsLoaded = false;
        run = null;
        runLibrary = null;
        LetGo();
    }

    public async Task LoadSummaryAsync() => Summary = await links.ReadMetaAsync(MangaDexLinkStore.SummaryKey).ConfigureAwait(false);

    public async Task<bool> HasPendingBackfillAsync() => await links.ReadMetaAsync(MangaDexLinkStore.CursorKey).ConfigureAwait(false) is not null;

    /// <summary>The Undo on the toast of an automatic link: a removal by hand, which TrackService remembers for good.</summary>
    public Task UndoAsync(long mangaId, int trackerId, CancellationToken ct = default) => tracking.UnbindAsync(mangaId, trackerId, ct);

    public async Task<IReadOnlyList<TrackerWebLink>> OpenLinksAsync(long mangaId, CancellationToken ct = default)
    {
        if (await links.ResolveUuidAsync(mangaId).ConfigureAwait(false) is not { } uuid
            || await links.GetAsync(uuid).ConfigureAwait(false) is not { Links.Count: > 0 } snapshot)
        {
            return [];
        }
        var rows = new List<TrackerWebLink>();
        foreach (var (id, service) in Services)
        {
            if (snapshot.Links.FirstOrDefault(x => x.Service == service) is not { } link
                || TrackerLinks.Resolve(service, link.ExternalId) is not { } target)
            {
                continue;
            }
            rows.Add(new TrackerWebLink(id, TrackerIds.Name(id), target.Url));
        }
        return rows;
    }
}
