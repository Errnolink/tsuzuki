using Tsuzuki.Core.Proto;
using Tsuzuki.Core.Sources;
using Tsuzuki.Core.Storage;

namespace Tsuzuki.Core.Tracking;

public sealed class TrackService
{
    private const string Schema = """
        CREATE TABLE IF NOT EXISTS track_queue(
            manga_id INTEGER NOT NULL,
            sync_id INTEGER NOT NULL,
            attempts INTEGER NOT NULL DEFAULT 0,
            next_at INTEGER NOT NULL DEFAULT 0,
            by_hand INTEGER NOT NULL DEFAULT 0,
            revision INTEGER NOT NULL DEFAULT 0,
            account TEXT,
            PRIMARY KEY(manga_id, sync_id));
        """;

    [Flags]
    private enum ByHand
    {
        Nothing = 0,
        LowerProgress = 1,
        Status = 2,
        Score = 4,
    }

    private sealed record Row(long MangaId, int SyncId, long Attempts, ByHand ByHand, long Revision, string? Account);

    private readonly LibraryDatabase db;
    private readonly SqliteLibraryStore store;
    private readonly TimeProvider time;
    private readonly SemaphoreSlim drainGate = new(1, 1);
    private readonly HashSet<int> askedToSignIn = [];
    private long revision;
    private bool ready;
    private volatile bool drainAgain;

    public TrackService(LibraryDatabase db, SqliteLibraryStore store, IReadOnlyList<ITracker> trackers, TimeProvider? clock = null)
    {
        this.db = db;
        this.store = store;
        Trackers = trackers;
        time = clock ?? TimeProvider.System;
    }

    public IReadOnlyList<ITracker> Trackers { get; }

    public bool UpdateAfterReading { get; set; } = true;

    public event EventHandler<ITracker>? SignInNeeded;

    public ITracker? Tracker(int syncId) => Trackers.FirstOrDefault(t => t.Id == syncId);

    public Task<IReadOnlyList<BackupTracking>> GetAsync(long mangaId, CancellationToken ct = default) => store.GetTrackingAsync(mangaId, ct);

    public async Task ChapterReadAsync(long mangaId, double chapterNumber, int totalChapters = 0, CancellationToken ct = default)
    {
        if (!UpdateAfterReading || chapterNumber <= 0)
        {
            return;
        }
        var touched = new List<int>();
        var now = time.GetUtcNow().ToUnixTimeMilliseconds();
        await store.EditTrackingAsync(mangaId, tracks =>
        {
            foreach (var track in tracks)
            {
                if (!TrackerIds.FollowsReading(track.SyncId) || chapterNumber <= track.LastChapterRead)
                {
                    continue;
                }
                track.LastChapterRead = (float)chapterNumber;
                if (track.StartedReadingDate == 0)
                {
                    track.StartedReadingDate = now;
                }
                if (Tracker(track.SyncId) is { } tracker)
                {
                    if (track.TotalChapters == 0 && totalChapters > 0)
                    {
                        track.TotalChapters = totalChapters;
                    }
                    Advance(track, tracker, now);
                }
                touched.Add(track.SyncId);
            }
            return touched.Count > 0;
        }, ct).ConfigureAwait(false);
        foreach (var syncId in touched)
        {
            await EnqueueAsync(mangaId, syncId, ByHand.Nothing).ConfigureAwait(false);
        }
        await DrainAsync(ct).ConfigureAwait(false);
    }

    public async Task<BackupTracking> BindAsync(long mangaId, ITracker tracker, TrackSearchResult result, double highestRead, CancellationToken ct = default)
    {
        var found = await tracker.BindAsync(result, ct).ConfigureAwait(false);
        var now = time.GetUtcNow().ToUnixTimeMilliseconds();
        var track = found;
        await RememberRemovedAsync(mangaId, tracker.Id, TrackerIds.RemoteId(found), ct).ConfigureAwait(false);
        await store.EditTrackingAsync(mangaId, tracks =>
        {
            track = tracks.FirstOrDefault(t => t.SyncId == tracker.Id) is { } earlier && TrackerIds.RemoteId(earlier) == TrackerIds.RemoteId(found)
                ? Combine(earlier, found, ByHand.Nothing, tracker, now)
                : found.Clone();
            if (highestRead > track.LastChapterRead)
            {
                track.LastChapterRead = (float)highestRead;
                if (track.StartedReadingDate == 0)
                {
                    track.StartedReadingDate = now;
                }
                Advance(track, tracker, now);
            }
            for (var i = tracks.Count - 1; i >= 0; i--)
            {
                if (tracks[i].SyncId == tracker.Id)
                {
                    tracks.RemoveAt(i);
                }
            }
            tracks.Add(track);
            return true;
        }, ct).ConfigureAwait(false);
        await RemoveAsync(mangaId, tracker.Id).ConfigureAwait(false);
        await db.WriteAsync(conn =>
        {
            conn.ExecuteNonQuery("DELETE FROM track_unlinked WHERE manga_id = $m AND sync_id = $s", ("$m", mangaId), ("$s", tracker.Id));
            return conn.ExecuteNonQuery("DELETE FROM track_removed WHERE manga_id = $m AND sync_id = $s AND remote_id = $r",
                ("$m", mangaId), ("$s", tracker.Id), ("$r", TrackerIds.RemoteId(found)));
        }).ConfigureAwait(false);
        if (Ahead(track, found))
        {
            await EnqueueAsync(mangaId, tracker.Id, ByHand.Nothing).ConfigureAwait(false);
            await DrainAsync(ct).ConfigureAwait(false);
        }
        return track.Clone();
    }

    /// <summary>True when the reader took this tracker off this title by hand. Nothing links the two again until the reader does.</summary>
    public async Task<bool> UnlinkedByHandAsync(long mangaId, int syncId)
    {
        return await db.ReadAsync(conn => conn.Scalar<long>("SELECT EXISTS(SELECT 1 FROM track_unlinked WHERE manga_id = $m AND sync_id = $s)", ("$m", mangaId), ("$s", syncId)) > 0).ConfigureAwait(false);
    }

    public async Task UnbindAsync(long mangaId, int syncId, CancellationToken ct = default)
    {
        // Always a removal by hand. It is written down first, so the library change the removal raises already knows.
        await RememberRemovedAsync(mangaId, syncId, null, ct).ConfigureAwait(false);
        await db.WriteAsync(conn => conn.ExecuteNonQuery("INSERT OR IGNORE INTO track_unlinked(manga_id, sync_id) VALUES ($m, $s)", ("$m", mangaId), ("$s", syncId))).ConfigureAwait(false);
        await store.EditTrackingAsync(mangaId, tracks =>
        {
            var removed = false;
            for (var i = tracks.Count - 1; i >= 0; i--)
            {
                if (tracks[i].SyncId == syncId)
                {
                    tracks.RemoveAt(i);
                    removed = true;
                }
            }
            return removed;
        }, ct).ConfigureAwait(false);
        await RemoveAsync(mangaId, syncId).ConfigureAwait(false);
    }

    private async Task RememberRemovedAsync(long mangaId, int syncId, long? replacement, CancellationToken ct)
    {
        foreach (var link in await store.GetTrackingAsync(mangaId, ct).ConfigureAwait(false))
        {
            var remote = TrackerIds.RemoteId(link);
            if (link.SyncId != syncId || remote == replacement)
            {
                continue;
            }
            await db.WriteAsync(conn => conn.ExecuteNonQuery("INSERT OR IGNORE INTO track_removed(manga_id, sync_id, remote_id) VALUES ($m, $s, $r)",
                ("$m", mangaId), ("$s", syncId), ("$r", remote))).ConfigureAwait(false);
        }
    }

    public async Task SaveAsync(long mangaId, BackupTracking before, BackupTracking edited, CancellationToken ct = default)
    {
        var changed = false;
        var byHand = ByHand.Nothing;
        await store.EditTrackingAsync(mangaId, tracks =>
        {
            if (tracks.FirstOrDefault(t => t.SyncId == edited.SyncId) is not { } track)
            {
                return false;
            }
            if (edited.LastChapterRead != before.LastChapterRead && edited.LastChapterRead != track.LastChapterRead)
            {
                byHand |= edited.LastChapterRead < track.LastChapterRead ? ByHand.LowerProgress : ByHand.Nothing;
                track.LastChapterRead = edited.LastChapterRead;
                changed = true;
            }
            if (edited.Status != before.Status && edited.Status != track.Status)
            {
                byHand |= ByHand.Status;
                track.Status = edited.Status;
                changed = true;
            }
            if (edited.Score != before.Score && edited.Score != track.Score)
            {
                byHand |= ByHand.Score;
                track.Score = edited.Score;
                changed = true;
            }
            return changed;
        }, ct).ConfigureAwait(false);
        if (!changed)
        {
            return;
        }
        await EnqueueAsync(mangaId, edited.SyncId, byHand).ConfigureAwait(false);
        await DrainAsync(ct).ConfigureAwait(false);
    }

    public async Task RefreshAsync(long mangaId, CancellationToken ct = default)
    {
        var tracks = await store.GetTrackingAsync(mangaId, ct).ConfigureAwait(false);
        var remote = new Dictionary<int, BackupTracking>();
        foreach (var track in tracks)
        {
            if (Tracker(track.SyncId) is not { SignedIn: true } tracker)
            {
                continue;
            }
            try
            {
                if (await tracker.RefreshAsync(track, ct).ConfigureAwait(false) is { } fresh)
                {
                    remote[track.SyncId] = fresh;
                }
            }
            catch (TrackerSignInException)
            {
                AskToSignIn(tracker);
            }
            catch (Exception e) when (Passing(e, ct))
            {
            }
        }
        if (remote.Count == 0)
        {
            return;
        }
        await EnsureSchemaAsync().ConfigureAwait(false);
        var pending = (await RowsAsync("manga_id = $m", ("$m", mangaId)).ConfigureAwait(false)).ToDictionary(r => r.SyncId, r => r.ByHand);
        var now = time.GetUtcNow().ToUnixTimeMilliseconds();
        var behind = new List<int>();
        await store.EditTrackingAsync(mangaId, list =>
        {
            var changed = false;
            foreach (var track in list)
            {
                if (!remote.TryGetValue(track.SyncId, out var fresh) || TrackerIds.RemoteId(fresh) != TrackerIds.RemoteId(track))
                {
                    continue;
                }
                var next = Combine(track, fresh, pending.GetValueOrDefault(track.SyncId), Tracker(track.SyncId)!, now);
                if (Ahead(next, fresh) && !pending.ContainsKey(track.SyncId))
                {
                    behind.Add(track.SyncId);
                }
                changed |= Adopt(track, next);
            }
            return changed;
        }, ct).ConfigureAwait(false);
        foreach (var syncId in behind)
        {
            await EnqueueAsync(mangaId, syncId, ByHand.Nothing).ConfigureAwait(false);
        }
        if (behind.Count > 0)
        {
            await DrainAsync(ct).ConfigureAwait(false);
        }
    }

    public async Task DrainAsync(CancellationToken ct = default)
    {
        using var order = RequestOrder.Background();
        await EnsureSchemaAsync().ConfigureAwait(false);
        drainAgain = true;
        while (drainAgain && await drainGate.WaitAsync(0, ct).ConfigureAwait(false))
        {
            try
            {
                drainAgain = false;
                var seen = new HashSet<(long, int, long)>();
                while ((await RowsAsync("next_at <= $now", ("$now", time.GetUtcNow().ToUnixTimeMilliseconds())).ConfigureAwait(false))
                    .FirstOrDefault(r => seen.Add((r.MangaId, r.SyncId, r.Revision))) is { } row)
                {
                    await SendAsync(row, ct).ConfigureAwait(false);
                }
            }
            finally
            {
                drainGate.Release();
            }
        }
    }

    public async Task<int> PendingAsync()
    {
        await EnsureSchemaAsync().ConfigureAwait(false);
        return (int)await db.ReadAsync(conn => conn.Scalar<long>("SELECT COUNT(*) FROM track_queue")).ConfigureAwait(false);
    }

    private async Task SendAsync(Row row, CancellationToken ct)
    {
        var tracker = Tracker(row.SyncId);
        var track = (await store.GetTrackingAsync(row.MangaId, ct).ConfigureAwait(false)).FirstOrDefault(t => t.SyncId == row.SyncId);
        if (tracker is null || track is null)
        {
            await RemoveAsync(row.MangaId, row.SyncId).ConfigureAwait(false);
            return;
        }
        if (row.Account is not null && row.Account != tracker.Account)
        {
            return;
        }
        if (!tracker.SignedIn)
        {
            if (tracker is IBrowserTracker { NeedsNewSignIn: true })
            {
                AskToSignIn(tracker);
            }
            return;
        }
        try
        {
            var remote = await tracker.RefreshAsync(track, ct).ConfigureAwait(false);
            var next = remote is null ? track : Combine(track, remote, row.ByHand, tracker, time.GetUtcNow().ToUnixTimeMilliseconds());
            if (remote is null)
            {
                await tracker.UpdateAsync(next, null, ct).ConfigureAwait(false);
            }
            else if (Differs(next, remote, row.ByHand))
            {
                var message = next.Clone();
                message.Score = row.ByHand.HasFlag(ByHand.Score) ? next.Score : remote.Score;
                await tracker.UpdateAsync(message, remote, ct).ConfigureAwait(false);
            }
            lock (askedToSignIn)
            {
                askedToSignIn.Remove(tracker.Id);
            }
            await SentAsync(row, tracker, next, ct).ConfigureAwait(false);
        }
        catch (TrackerSignInException)
        {
            AskToSignIn(tracker);
        }
        catch (Exception e) when (Passing(e, ct))
        {
            var again = time.GetUtcNow() + TimeSpan.FromMinutes(Math.Min(360, Math.Pow(2, row.Attempts)));
            if (e is SiteBusyException busy && busy.Until > again)
            {
                again = busy.Until;
            }
            await db.WriteAsync(conn => conn.ExecuteNonQuery("UPDATE track_queue SET attempts = attempts + 1, next_at = $next WHERE manga_id = $m AND sync_id = $s AND revision = $r",
                ("$next", again.ToUnixTimeMilliseconds()), ("$m", row.MangaId), ("$s", row.SyncId), ("$r", row.Revision))).ConfigureAwait(false);
        }
    }

    private async Task SentAsync(Row row, ITracker tracker, BackupTracking sent, CancellationToken ct)
    {
        await db.WriteAsync(conn => conn.ExecuteNonQuery("DELETE FROM track_queue WHERE manga_id = $m AND sync_id = $s AND revision = $r",
            ("$m", row.MangaId), ("$s", row.SyncId), ("$r", row.Revision))).ConfigureAwait(false);
        var later = (await RowsAsync("manga_id = $m AND sync_id = $s", ("$m", row.MangaId), ("$s", row.SyncId)).ConfigureAwait(false)).FirstOrDefault();
        await store.EditTrackingAsync(row.MangaId, list =>
        {
            var current = list.FirstOrDefault(t => t.SyncId == row.SyncId);
            return current is not null && TrackerIds.RemoteId(current) == TrackerIds.RemoteId(sent)
                && Adopt(current, Combine(current, sent, later?.ByHand ?? ByHand.Nothing, tracker, time.GetUtcNow().ToUnixTimeMilliseconds()));
        }, ct).ConfigureAwait(false);
    }

    private static BackupTracking Combine(BackupTracking local, BackupTracking remote, ByHand byHand, ITracker tracker, long now)
    {
        var next = local.Clone();
        next.LibraryId = remote.LibraryId != 0 ? remote.LibraryId : local.LibraryId;
        next.TotalChapters = remote.TotalChapters > 0 ? remote.TotalChapters : local.TotalChapters;
        next.Private |= remote.Private;
        next.LastChapterRead = byHand.HasFlag(ByHand.LowerProgress) || (int)local.LastChapterRead == (int)remote.LastChapterRead
            ? local.LastChapterRead
            : Math.Max(local.LastChapterRead, remote.LastChapterRead);
        next.Score = byHand.HasFlag(ByHand.Score) || remote.Score <= 0 ? local.Score : remote.Score;
        next.StartedReadingDate = Date(local.StartedReadingDate, remote.StartedReadingDate);
        next.FinishedReadingDate = Date(local.FinishedReadingDate, remote.FinishedReadingDate);
        if (!byHand.HasFlag(ByHand.Status))
        {
            next.Status = remote.Status;
            if (Ahead(next, remote))
            {
                Advance(next, tracker, now);
            }
        }
        return next;
    }

    private static void Advance(BackupTracking track, ITracker tracker, long now)
    {
        if (track.TotalChapters > 0 && track.LastChapterRead >= track.TotalChapters)
        {
            track.Status = tracker.CompletedStatus;
            if (track.FinishedReadingDate == 0)
            {
                track.FinishedReadingDate = now;
            }
        }
        else if (track.Status == tracker.PlanStatus)
        {
            track.Status = tracker.ReadingStatus;
        }
    }

    private static bool Ahead(BackupTracking track, BackupTracking remote) => (int)track.LastChapterRead > (int)remote.LastChapterRead;

    private static bool Differs(BackupTracking next, BackupTracking remote, ByHand byHand) =>
        (int)next.LastChapterRead != (int)remote.LastChapterRead || next.Status != remote.Status || byHand.HasFlag(ByHand.Score) && next.Score != remote.Score;

    private static long Date(long local, long remote) => remote == 0 || TrackDates.SameDay(local, remote) ? local : remote;

    private static bool Adopt(BackupTracking track, BackupTracking next)
    {
        if (track.Equals(next))
        {
            return false;
        }
        track.LibraryId = next.LibraryId;
        track.TotalChapters = next.TotalChapters;
        track.Private = next.Private;
        track.LastChapterRead = next.LastChapterRead;
        track.Score = next.Score;
        track.Status = next.Status;
        track.StartedReadingDate = next.StartedReadingDate;
        track.FinishedReadingDate = next.FinishedReadingDate;
        return true;
    }

    private static bool Passing(Exception e, CancellationToken ct) =>
        e is HttpRequestException or System.Text.Json.JsonException || e is OperationCanceledException && !ct.IsCancellationRequested;

    internal void AskToSignIn(ITracker tracker)
    {
        lock (askedToSignIn)
        {
            if (!askedToSignIn.Add(tracker.Id))
            {
                return;
            }
        }
        SignInNeeded?.Invoke(this, tracker);
    }

    private Task<List<Row>> RowsAsync(string where, params (string, object?)[] values) =>
        db.ReadAsync(conn => conn.Query("SELECT manga_id, sync_id, attempts, by_hand, revision, account FROM track_queue WHERE " + where + " ORDER BY rowid", values)
            .Select(r => new Row(r.Long("manga_id"), (int)r.Long("sync_id"), r.Long("attempts"), (ByHand)r.Long("by_hand"), r.Long("revision"), r.TextOrNull("account"))).ToList());

    private async Task EnqueueAsync(long mangaId, int syncId, ByHand byHand)
    {
        await EnsureSchemaAsync().ConfigureAwait(false);
        await db.WriteAsync(conn => conn.ExecuteNonQuery($"""
            INSERT INTO track_queue(manga_id, sync_id, attempts, next_at, by_hand, revision, account) VALUES ($m, $s, 0, 0, $h, $r, $a)
            ON CONFLICT(manga_id, sync_id) DO UPDATE SET next_at = 0, by_hand = (by_hand & ~{(int)ByHand.LowerProgress}) | $h, revision = $r, account = $a
            """, ("$m", mangaId), ("$s", syncId), ("$h", (long)byHand), ("$r", Interlocked.Increment(ref revision)), ("$a", Tracker(syncId)?.Account))).ConfigureAwait(false);
    }

    private async Task RemoveAsync(long mangaId, int syncId)
    {
        await EnsureSchemaAsync().ConfigureAwait(false);
        await db.WriteAsync(conn => conn.ExecuteNonQuery("DELETE FROM track_queue WHERE manga_id = $m AND sync_id = $s", ("$m", mangaId), ("$s", syncId))).ConfigureAwait(false);
    }

    private async Task EnsureSchemaAsync()
    {
        if (ready)
        {
            return;
        }
        await db.WriteAsync(conn =>
        {
            conn.ExecuteNonQuery(Schema);
            if (conn.Scalar<long>("SELECT COUNT(*) FROM pragma_table_info('track_queue') WHERE name = 'revision'") == 0)
            {
                conn.ExecuteNonQuery("ALTER TABLE track_queue ADD COLUMN by_hand INTEGER NOT NULL DEFAULT 0");
                conn.ExecuteNonQuery("ALTER TABLE track_queue ADD COLUMN revision INTEGER NOT NULL DEFAULT 0");
                conn.ExecuteNonQuery("ALTER TABLE track_queue ADD COLUMN account TEXT");
            }
            return Interlocked.Exchange(ref revision, conn.Scalar<long>("SELECT COALESCE(MAX(revision), 0) FROM track_queue"));
        }).ConfigureAwait(false);
        ready = true;
    }
}
