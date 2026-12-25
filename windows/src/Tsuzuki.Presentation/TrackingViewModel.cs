using Tsuzuki.Core.Proto;
using Tsuzuki.Core.Tracking;

namespace Tsuzuki.Presentation;

public interface ITrackService
{
    IReadOnlyList<ITracker> Trackers { get; }
    ITracker? Tracker(int syncId);
    Task<IReadOnlyList<BackupTracking>> GetAsync(long mangaId, CancellationToken ct = default);
    Task<BackupTracking> BindAsync(long mangaId, ITracker tracker, TrackSearchResult result, double highestRead, CancellationToken ct = default);
    Task UnbindAsync(long mangaId, int syncId, CancellationToken ct = default);
    Task SaveAsync(long mangaId, BackupTracking before, BackupTracking edited, CancellationToken ct = default);
    Task RefreshAsync(long mangaId, CancellationToken ct = default);
}

public sealed record TrackStatusOption(int Value, string Label);

public sealed record TrackerLinkRow(int TrackerId, string TrackerName, bool SignedIn, string State, string? Url = null);

public static class TrackerAccount
{
    private const string SignedOut = "Not signed in";

    /// <summary>What a row with a Link or Sign in button still has to say. The button says the rest.</summary>
    public static string Trouble(ITracker tracker) => tracker.SignedIn || State(tracker) == SignedOut ? string.Empty : State(tracker);

    public static string State(ITracker tracker) => tracker switch
    {
        { SignedIn: true } => "Signed in",
        IBrowserTracker { Unavailable: not null } => "This build can't sign in",
        IBrowserTracker { NeedsNewSignIn: true } => "Needs a new sign-in",
        _ => SignedOut,
    };
}

public interface ITrackerLinkSource
{
    Task<IReadOnlyList<TrackerWebLink>> GetLinksAsync(long mangaId, CancellationToken ct = default);
}

public sealed record OpenLinkRow(int TrackerId, string TrackerName, string Url);

public sealed class TrackRow
{
    public required int SyncId { get; init; }
    /// <summary>The site behind the row, for its logo and its words. Differs from SyncId only for lists that came from Neko.</summary>
    public required int Service { get; init; }
    public required string TrackerName { get; init; }
    public required string TrackTitle { get; init; }
    public required BackupTracking Track { get; init; }
    public required bool Native { get; init; }
    public required bool SignedIn { get; init; }
    public string? Url => Uri.TryCreate(Track.TrackingUrl, UriKind.Absolute, out var url) ? url.ToString() : null;
    public bool CanEditStatus { get; init; }
    public bool CanEditProgress { get; init; }
    public bool CanEditScore { get; init; }
    public int StatusValue => Track.Status;
    public string StatusLabel => StatusOptions.FirstOrDefault(o => o.Value == Track.Status)?.Label ?? string.Empty;
    public IReadOnlyList<TrackStatusOption> StatusOptions { get; init; } = [];
    public double Progress => Track.LastChapterRead;
    public int Total => Track.TotalChapters;
    public double Score => Track.Score;
    public double MaxScore { get; init; }
    public IReadOnlyList<TrackScore> ScoreOptions { get; init; } = [];
    public required string ScoreText { get; init; }
    public bool NeedsNewSignIn { get; init; }
    public bool PhoneOnly => !Native;
    public string Subtitle => NeedsNewSignIn ? "needs a new sign-in" : Native && !SignedIn ? "signed out" : "synced from phone";
}

public sealed class TrackingViewModel(long mangaId, ITrackService service, ITrackerLinkSource? linkSource, IUiThread ui)
{
    private static readonly TrackScore[] MdListScores = [.. Enumerable.Range(0, 11).Select(n => new TrackScore(n, n == 0 ? "-" : n.ToString()))];

    // The numbers of the Android app: every site has its own order.
    private static TrackStatusOption[] PhoneStatuses(int service) => service switch
    {
        TrackerIds.MdList => [new(0, "Not followed"), new(1, "Reading"), new(2, "Completed"), new(3, "On hold"), new(4, "Plan to read"), new(5, "Dropped"), new(6, "Rereading")],
        TrackerIds.Bangumi => [new(3, "Reading"), new(2, "Completed"), new(4, "On hold"), new(5, "Dropped"), new(1, "Plan to read")],
        TrackerIds.Shikimori => [new(1, "Reading"), new(2, "Completed"), new(3, "On hold"), new(4, "Dropped"), new(5, "Plan to read"), new(6, "Rereading")],
        TrackerIds.MangaBaka => [new(1, "Reading"), new(2, "Completed"), new(3, "Paused"), new(4, "Dropped"), new(5, "Plan to read"), new(6, "Rereading"), new(7, "Considering")],
        _ when TrackerIds.FollowsReading(service) => [new(1, "Reading"), new(2, "Completed"), new(3, "On hold"), new(4, "Dropped"), new(5, "Plan to read")],
        _ => [],
    };

    private IReadOnlyList<TrackerWebLink> webLinks = [];
    private int version;
    private int saves;

    public event EventHandler? Changed;

    public event EventHandler<string>? Failed;

    public string Title { get; private set; } = string.Empty;

    public IReadOnlyList<TrackRow> Rows { get; private set; } = [];

    public IReadOnlyList<TrackerLinkRow> Links { get; private set; } = [];

    public IReadOnlyList<OpenLinkRow> OpenLinks { get; private set; } = [];


    public double HighestRead { get; set; }

    public async Task LoadAsync(string title)
    {
        Title = title;
        var my = ++version;
        Apply(await service.GetAsync(mangaId), my);
        await RefreshInBackgroundAsync(my);
        await LoadOpenLinksAsync(my);
    }

    public async Task SetStatusAsync(int syncId, int value)
    {
        var row = Row(syncId);
        if (row is null || row.StatusValue == value)
        {
            return;
        }
        await SaveWithRollbackAsync(row, value, null, null);
    }

    public async Task SetProgressAsync(int syncId, double value)
    {
        var row = Row(syncId);
        if (row is null || double.IsNaN(value))
        {
            return;
        }
        var clamped = Math.Max(0, row.Total > 0 ? Math.Min(value, row.Total) : value);
        if (row.Progress == clamped)
        {
            return;
        }
        await SaveWithRollbackAsync(row, null, clamped, null);
    }

    public async Task SetScoreAsync(int syncId, double value)
    {
        var row = Row(syncId);
        if (row is null || double.IsNaN(value) || row.Score == value)
        {
            return;
        }
        var clamped = row.MaxScore > 0 ? Math.Max(0, Math.Min(value, row.MaxScore)) : Math.Max(0, value);
        if (row.Score == clamped)
        {
            return;
        }
        await SaveWithRollbackAsync(row, null, null, clamped);
    }

    public async Task RemoveAsync(int syncId)
    {
        var my = ++version;
        try
        {
            await service.UnbindAsync(mangaId, syncId);
        }
        catch (Exception e) when (e is not OperationCanceledException)
        {
            Failed?.Invoke(this, Row(syncId)?.TrackerName ?? "the tracker");
            return;
        }
        if (my == version)
        {
            await ReloadAsync();
        }
    }

    public async Task<IReadOnlyList<TrackSearchResult>> SearchAsync(int trackerId, string query)
    {
        var tracker = service.Tracker(trackerId) ?? throw new InvalidOperationException("Tracker " + trackerId + " is not available.");
        return await tracker.SearchAsync(query);
    }

    public async Task BindAsync(int trackerId, TrackSearchResult result)
    {
        var tracker = service.Tracker(trackerId) ?? throw new InvalidOperationException("Tracker " + trackerId + " is not available.");
        var my = ++version;
        try
        {
            await service.BindAsync(mangaId, tracker, result, HighestRead);
        }
        catch (Exception e) when (e is not OperationCanceledException)
        {
            Failed?.Invoke(this, tracker.Name);
            return;
        }
        if (my == version)
        {
            await ReloadAsync();
        }
    }

    private async Task SaveWithRollbackAsync(TrackRow row, int? status, double? progress, double? score)
    {
        var edited = row.Track.Clone();
        if (status is { } statusValue)
        {
            edited.Status = statusValue;
        }
        if (progress is { } progressValue)
        {
            edited.LastChapterRead = (float)progressValue;
        }
        if (score is { } scoreValue)
        {
            edited.Score = (float)scoreValue;
        }
        version++;
        saves++;
        Replace(row.SyncId, edited);
        Changed?.Invoke(this, EventArgs.Empty);
        try
        {
            await service.SaveAsync(mangaId, row.Track, edited);
        }
        catch (Exception e) when (e is not OperationCanceledException)
        {
            Replace(row.SyncId, row.Track.Clone());
            ui.Post(() =>
            {
                Changed?.Invoke(this, EventArgs.Empty);
                Failed?.Invoke(this, row.TrackerName);
            });
        }
        finally
        {
            saves--;
        }
    }

    private async Task ReloadAsync()
    {
        var my = ++version;
        Apply(await service.GetAsync(mangaId), my);
        await LoadOpenLinksAsync(my);
    }

    private async Task LoadOpenLinksAsync(int my)
    {
        if (linkSource is null)
        {
            return;
        }
        IReadOnlyList<TrackerWebLink> links;
        try
        {
            links = await linkSource.GetLinksAsync(mangaId);
        }
        catch (Exception e) when (e is not OperationCanceledException)
        {
            return;
        }
        if (my != version)
        {
            return;
        }
        webLinks = links;
        ListUntracked();
        Changed?.Invoke(this, EventArgs.Empty);
    }

    private void ListUntracked()
    {
        var untracked = webLinks.Where(l => Rows.All(r => r.SyncId != l.TrackerId)).DistinctBy(l => l.TrackerId).ToList();
        Links = service.Trackers
            .Where(t => Rows.All(r => r.SyncId != t.Id))
            .Select(t => new TrackerLinkRow(t.Id, t.Name, t.SignedIn, TrackerAccount.Trouble(t), untracked.Find(l => l.TrackerId == t.Id)?.Url))
            .ToList();
        OpenLinks = untracked
            .Where(l => service.Tracker(l.TrackerId) is null)
            .Select(l => new OpenLinkRow(l.TrackerId, l.TrackerName, l.Url))
            .ToList();
    }

    private async Task RefreshInBackgroundAsync(int my)
    {
        try
        {
            await service.RefreshAsync(mangaId);
        }
        catch (Exception e) when (e is not OperationCanceledException)
        {
            return;
        }
        if (my != version || saves > 0)
        {
            return;
        }
        var tracks = await service.GetAsync(mangaId);
        if (my == version && saves == 0)
        {
            Apply(tracks, my);
        }
    }

    private void Apply(IReadOnlyList<BackupTracking> tracks, int my)
    {
        if (my != version)
        {
            return;
        }
        Rows = tracks.Select(Build).ToList();
        ListUntracked();
        Changed?.Invoke(this, EventArgs.Empty);
    }

    private void Replace(int syncId, BackupTracking track)
    {
        var rows = Rows.ToList();
        var index = rows.FindIndex(r => r.SyncId == syncId);
        if (index < 0)
        {
            return;
        }
        rows[index] = Build(track);
        Rows = rows;
    }

    private TrackRow Build(BackupTracking track)
    {
        var tracker = service.Tracker(track.SyncId);
        var site = TrackerIds.Service(track);
        var mdList = tracker is null && site == TrackerIds.MdList;
        var editable = tracker is null or IBrowserTracker || tracker.SignedIn;
        return new TrackRow
        {
            SyncId = track.SyncId,
            Service = site,
            TrackerName = TrackerIds.Label(track),
            TrackTitle = string.IsNullOrWhiteSpace(track.Title) ? Title : track.Title,
            Track = track.Clone(),
            Native = tracker is not null,
            SignedIn = tracker is { SignedIn: true },
            CanEditStatus = editable,
            CanEditProgress = editable,
            CanEditScore = editable,
            StatusOptions = tracker is not null
                ? tracker.Statuses.Select(s => new TrackStatusOption(s.Value, s.Label)).ToList()
                : PhoneStatuses(site),
            MaxScore = mdList ? 10 : tracker?.MaxScore ?? 0,
            ScoreOptions = mdList ? MdListScores : tracker?.Scores ?? [],
            ScoreText = tracker?.ScoreText(track.Score) ?? (track.Score > 0 ? track.Score.ToString("0.#") : "-"),
            NeedsNewSignIn = tracker is IBrowserTracker { NeedsNewSignIn: true },
        };
    }

    private TrackRow? Row(int syncId) => Rows.FirstOrDefault(r => r.SyncId == syncId);
}
