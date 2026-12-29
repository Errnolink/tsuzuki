using Google.Protobuf;
using Microsoft.Data.Sqlite;
using Tsuzuki.Core.Library;
using Tsuzuki.Core.Proto;
using Tsuzuki.Core.Storage;
using BackupMessage = Tsuzuki.Core.Proto.Backup;
using static Tsuzuki.Core.Storage.SyncRows;

namespace Tsuzuki.Core.Sync;

internal sealed record EngineResult(
    BackupMessage Backup,
    long Cursor,
    bool Changed,
    bool FullRequested,
    int ItemsReceived,
    IReadOnlyList<long> MangaIds,
    IReadOnlyList<ProgressHandoff> Handoffs,
    int Sent,
    byte[]? Wire = null,
    byte[]? WireGzip = null,
    bool Replayed = false,
    bool Categories = false);

/// <summary>Renders kept per form, dropped with the write epoch: a legacy and a native answer of one seq never mix.</summary>
internal sealed class FormCache
{
    private static readonly System.Runtime.CompilerServices.ConditionalWeakTable<LibraryDatabase, FormCache> Tables = new();
    private readonly object _gate = new();
    private readonly Dictionary<string, (long Seq, long Epoch, byte[] Raw, byte[] Gzip, int Sent)> _entries = new(StringComparer.Ordinal);

    public static FormCache Of(LibraryDatabase db)
    {
        lock (Tables)
        {
            if (!Tables.TryGetValue(db, out var cache)) Tables.Add(db, cache = new FormCache());
            return cache;
        }
    }

    public bool TryGet(string form, long seq, long epoch, out byte[] raw, out byte[] gzip, out int sent)
    {
        lock (_gate)
        {
            if (_entries.TryGetValue(form, out var e) && e.Seq == seq && e.Epoch == epoch)
            {
                (raw, gzip, sent) = (e.Raw, e.Gzip, e.Sent);
                return true;
            }
        }
        (raw, gzip, sent) = (Array.Empty<byte>(), Array.Empty<byte>(), 0);
        return false;
    }

    public void Fill(string form, long seq, long epoch, byte[] raw, byte[] gzip, int sent)
    {
        lock (_gate) _entries[form] = (seq, epoch, raw, gzip, sent);
    }
}

/// <summary>
/// Runs the server-side sync flow against the library database: split, merge, apply under
/// one seq bump, then render a full or delta response. Shared by the HTTP hub and backup
/// restore so both take exactly the same merge path.
/// </summary>
internal sealed class SyncEngine
{
    private static readonly object LatencyGate = new();
    private static int _lowLatencyUsers;
    private static System.Runtime.GCLatencyMode _savedLatency;

    private readonly LibraryDatabase _db;
    private readonly SqliteLibraryStore? _store;
    private readonly bool _merge;

    public SyncEngine(LibraryDatabase db, SqliteLibraryStore? store = null, bool mergeExchange = false)
    {
        _db = db;
        _store = store;
        _merge = mergeExchange;
    }

    private static void EnterLowLatency()
    {
        lock (LatencyGate)
        {
            if (_lowLatencyUsers++ == 0)
            {
                _savedLatency = System.Runtime.GCSettings.LatencyMode;
                System.Runtime.GCSettings.LatencyMode = System.Runtime.GCLatencyMode.SustainedLowLatency;
            }
        }
    }

    private static void ExitLowLatency()
    {
        lock (LatencyGate)
        {
            if (--_lowLatencyUsers == 0)
            {
                System.Runtime.GCSettings.LatencyMode = _savedLatency;
            }
        }
    }

    public async Task<EngineResult> Merge(string deviceId, string deviceName, BackupMessage incoming, long clientCursor,
        bool forceFull, IReadOnlyList<long> deletedCategoryUids, ReadOnlyMemory<byte>? rawIncoming = null, bool chapterDelta = false,
        long? changedSince = null, SyncExchange? exchange = null)
    {
        EnterLowLatency();
        try
        {
            return await MergeCore(deviceId, deviceName, incoming, clientCursor, forceFull, deletedCategoryUids, rawIncoming, chapterDelta, changedSince, exchange).ConfigureAwait(false);
        }
        finally
        {
            ExitLowLatency();
        }
    }

    private async Task<EngineResult> MergeCore(string deviceId, string deviceName, BackupMessage incoming, long clientCursor,
        bool forceFull, IReadOnlyList<long> deletedCategoryUids, ReadOnlyMemory<byte>? rawIncoming, bool chapterDelta, long? changedSince,
        SyncExchange? exchange)
    {
        var on = _merge && exchange is not null;
        var requestId = exchange?.RequestId is { Length: > 0 and <= 256 } id && id.StartsWith(deviceId + ":", StringComparison.Ordinal) ? id : null;
        var deviceKey = DeviceKey(deviceId, deviceName);
        var bodyHash = string.Empty;
        if (on && requestId is not null)
        {
            bodyHash = Convert.ToHexStringLower(System.Security.Cryptography.SHA256.HashData(
                rawIncoming is { } bytes ? bytes.Span : incoming.ToByteArray()));
            if (deletedCategoryUids.Count > 0) bodyHash += ":" + string.Join(',', deletedCategoryUids);
            var kept = await _db.ReadAsync(db =>
            {
                try { return MergeState.FindAnswer(db, requestId, deviceKey, bodyHash); }
                catch (SqliteException) { return null; }
            }).ConfigureAwait(false);
            // The same request again is answered from the kept answer: nothing is committed a second time.
            if (kept is { } answer)
                return new EngineResult(new BackupMessage(), answer.Cursor, answer.Changed, answer.FullRequested, 0, Array.Empty<long>(), Array.Empty<ProgressHandoff>(), 0, Wire: answer.Body, Replayed: true, Categories: answer.Categories);
        }

        var deletedCategories = deletedCategoryUids.Select(uid => "uid:" + uid).ToList();

        var expectFull = forceFull || clientCursor == 0;
        if (expectFull)
        {
            var warm = _db.WarmTask;
            if (warm is { IsCompleted: false })
            {
                try
                {
                    await warm.ConfigureAwait(false);
                }
                catch
                {
                }
            }
        }

        var (appliedNewSeq, full, cursor, fullRequested, outcome, mangaIds, handoffs, categories, received) = await _db.WriteAsync(db =>
        {
            var items = Split(incoming, rawIncoming, db);
            var store = new ItemStore(_db);
            store.EnsureState(db);
            var startSeq = _db.GetSeq(db);
            var c = clientCursor;
            var reqFull = false;
            if (c > startSeq)
            {
                c = 0;
                reqFull = true;
            }
            var isFull = forceFull || c == 0;

            var held = HeldTitles.None;
            var extra = Array.Empty<SyncItem>();
            IReadOnlyList<string> returned = [];
            var fullRequestedByAdmission = false;
            if (on)
            {
                MergeState.Ensure(db);
                held = MergeState.LoadHeld(db, store);
                var admission = MergeAdmission.Run(db, store, items, deviceKey, exchange!.Native, forceFull, held);
                items = admission.Items;
                extra = [.. admission.Writes];
                returned = admission.Returns;
                fullRequestedByAdmission = admission.FullRequested;
            }

            var view = store.LoadView(db, items);
            // A delta holds only what the device changed. A full upload holds everything, so there
            // the device has to say since when it counts something as its own change. It sends what
            // carries exactly that second again, so only a later stamp proves a new change.
            var mergeOutcome = SyncMerge.Merge(view, new MergeRequest(items, deletedCategories, (item, current) =>
                current.Seq > c && current.Origin != deviceKey
                && (c == 0 || (changedSince is { } since ? item.ModifiedAt > since : !forceFull)), store.LoadRemovedLinks(db)));

            mergeOutcome.Writes.AddRange(extra);
            foreach (var key in returned) mergeOutcome.ReturnItem(new SyncItem { Kind = SyncKind.Manga, Key = key, Payload = [] });
            var seq = startSeq;
            IReadOnlyList<long> touchedManga = Array.Empty<long>();
            IReadOnlyList<ProgressHandoff> touchedHandoffs = Array.Empty<ProgressHandoff>();
            if (mergeOutcome.Writes.Count > 0 || mergeOutcome.Tombstones.Count > 0)
            {
                seq = startSeq + 1;
                var applied = store.Apply(db, mergeOutcome, seq, deviceKey, deviceName);
                _db.SetSeq(db, seq);
                _db.RenderCache.Invalidate();
                touchedManga = applied.MangaIds;
                touchedHandoffs = applied.Handoffs;
            }

            store.UpsertDevice(db, deviceKey, deviceName, seq, 2, SqliteLibraryStore.NowMs());
            if (reqFull || incoming.BackupCategories.Count > 0)
            {
                db.ExecuteNonQuery("""
                    INSERT OR IGNORE INTO device_categories(device)
                    SELECT $d WHERE EXISTS(SELECT 1 FROM device WHERE id = $d)
                    AND EXISTS(SELECT 1 FROM category WHERE deleted = 0)
                    """, ("$d", deviceKey));
            }
            var authoritative = !reqFull && !fullRequestedByAdmission && store.CategoryActivitySince(db, isFull ? 0 : c)
                && db.Scalar<long>("SELECT EXISTS(SELECT 1 FROM device_categories WHERE device = $d)", ("$d", deviceKey)) != 0;
            if (on) MergeState.Meet(db, deviceKey, exchange!.Native);
            return (seq, isFull, c, reqFull || fullRequestedByAdmission, mergeOutcome, touchedManga, touchedHandoffs, authoritative, items.Count);
        });
        var form = on ? (exchange!.Native ? MergeSync.NativeForm : MergeSync.LegacyForm) : null;

        BackupMessage backup;
        bool changed;
        byte[]? wire = null;
        byte[]? wireGzip = null;
        var sent = 0;

        if (full)
        {
            var cache = form is null ? null : FormCache.Of(_db);
            var hit = form is null
                ? _db.RenderCache.TryGet(appliedNewSeq, out var raw0, out var gz0, out var sent0)
                : cache!.TryGet(form, appliedNewSeq, _db.WriteEpoch, out raw0, out gz0, out sent0);
            if (hit)
            {
                var (raw, gz, cachedSent) = (raw0, gz0, sent0);
                backup = new BackupMessage();
                wire = raw;
                wireGzip = gz;
                sent = cachedSent;
            }
            else
            {
                var epoch = _db.WriteEpoch;
                using var readDb = _db.Open();
                var readStore = new ItemStore(_db);
                backup = readStore.RenderStore(readDb);
                if (form is not null)
                {
                    var held = MergeState.LoadHeld(readDb, readStore);
                    backup = MergeForms.RenderFull(backup, form, held);
                }
                (wire, wireGzip, sent) = Encode(backup);
                if (_db.WriteEpoch == epoch)
                {
                    if (form is null) _db.RenderCache.Fill(appliedNewSeq, wire, wireGzip, sent);
                    else cache!.Fill(form, appliedNewSeq, epoch, wire, wireGzip, sent);
                }
            }
            changed = true;
        }
        else
        {
            using var readDb = _db.Open();
            var readStore = new ItemStore(_db);
            (backup, changed) = BuildDelta(readStore, readDb, cursor, deviceKey, outcome, chapterDelta,
                form is null ? null : MergeState.LoadHeld(readDb, readStore), form);
            sent = SentCount(backup);
        }

        if (on && requestId is not null)
        {
            wire ??= backup.ToByteArray();
            var (keptCursor, keptChanged, keptFull, keptBody) = (appliedNewSeq, changed, fullRequested, wire);
            await _db.WriteAsync(db =>
            {
                MergeState.Ensure(db);
                MergeState.KeepAnswer(db, requestId!, deviceKey, keptCursor, keptChanged, keptFull, categories, keptBody, bodyHash);
                return 0;
            }).ConfigureAwait(false);
        }
        return new EngineResult(backup, appliedNewSeq, changed, fullRequested, received, mangaIds, handoffs, sent, wire, wireGzip, Categories: categories);
    }

    internal static (byte[] Raw, byte[] Gzip, int Sent) Encode(BackupMessage backup)
    {
        var raw = backup.ToByteArray();
        using var compressed = new MemoryStream();
        using (var gzip = new System.IO.Compression.GZipStream(compressed, System.IO.Compression.CompressionLevel.Fastest, true))
        {
            gzip.Write(raw, 0, raw.Length);
        }
        return (raw, compressed.ToArray(), SentCount(backup));
    }

    internal static int SentCount(BackupMessage backup) =>
        backup.BackupManga.Count
        + backup.BackupManga.Sum(m => m.Chapters.Count)
        + backup.BackupCategories.Count
        + backup.BackupSources.Count
        + backup.BackupPreferences.Count
        + backup.BackupSourcePreferences.Count
        + backup.BackupExtensionStores.Count
        + backup.BackupSavedSearches.Count;

    /// <summary>Renders the whole store. Null when nothing was ever stored for the key.</summary>
    public (BackupMessage? Backup, byte[]? Wire, byte[]? WireGzip, long Seq) Snapshot() => Snapshot(null);

    /// <summary>Snapshot in a form of the exchange; null form is the store as it is.</summary>
    public (BackupMessage? Backup, byte[]? Wire, byte[]? WireGzip, long Seq) Snapshot(string? form)
    {
        var db = _db.Open();
        try
        {
            var store = new ItemStore(_db);
            if (!store.StoreExists(db)) return (null, null, null, 0);
            var seq = _db.GetSeq(db);
            var cache = form is null ? null : FormCache.Of(_db);
            var hit = form is null
                ? _db.RenderCache.TryGet(seq, out var raw0, out var gz0, out _)
                : cache!.TryGet(form, seq, _db.WriteEpoch, out raw0, out gz0, out _);
            if (hit) return (null, raw0, gz0, seq);
            var stored = store.RenderStore(db);
            if (form is null) return (stored, null, null, seq);
            var held = MergeState.LoadHeld(db, store);
            var (wire, gzip, sent) = Encode(MergeForms.RenderFull(stored, form, held));
            cache!.Fill(form, seq, _db.WriteEpoch, wire, gzip, sent);
            return (null, wire, gzip, seq);
        }
        finally
        {
            db.Dispose();
        }
    }

    public Task BeginWarmSnapshot()
    {
        lock (_db.SyncGate)
        {
            if (_db.WarmTask is { IsCompleted: false }) return _db.WarmTask;
            _db.WarmTask = Task.Run(() =>
            {
                try
                {
                    WarmSnapshot();
                }
                catch
                {
                }
            });
            return _db.WarmTask;
        }
    }

    public void WarmSnapshot()
    {
        var db = _db.Open();
        try
        {
            var store = new ItemStore(_db);
            if (!store.StoreExists(db)) return;
            var seq = _db.GetSeq(db);
            var epoch = _db.WriteEpoch;
            if (_db.RenderCache.TryGet(seq, out _, out _, out _)) return;
            var backup = store.RenderStore(db);
            if (_db.WriteEpoch != epoch) return;
            var (raw, gz, sent) = Encode(backup);
            if (_db.WriteEpoch != epoch) return;
            _db.RenderCache.Fill(seq, raw, gz, sent);
            if (!_merge) return;
            var cache = FormCache.Of(_db);
            var held = MergeState.LoadHeld(db, store);
            foreach (var form in new[] { MergeSync.LegacyForm, MergeSync.NativeForm })
            {
                var (wire, gzip, count) = Encode(MergeForms.RenderFull(backup, form, held));
                if (_db.WriteEpoch != epoch) return;
                cache.Fill(form, seq, epoch, wire, gzip, count);
            }
        }
        finally
        {
            db.Dispose();
        }
    }

    /// <summary>
    /// Applies a backup file through the same merge path the hub uses, attributed to the
    /// origin device "backup". Counts what the merge added or updated.
    /// </summary>
    public async Task<Backup.RestoreResult> Restore(BackupMessage incoming, ReadOnlyMemory<byte>? rawIncoming = null)
    {
        EnterLowLatency();
        try
        {
            return await RestoreCore(incoming, rawIncoming).ConfigureAwait(false);
        }
        finally
        {
            ExitLowLatency();
        }
    }

    private async Task<Backup.RestoreResult> RestoreCore(BackupMessage incoming, ReadOnlyMemory<byte>? rawIncoming)
    {
        var changed = false;
        var result = await _db.WriteAsync(db =>
        {
            var items = Split(incoming, rawIncoming, db);
            var store = new ItemStore(_db);
            store.EnsureState(db);
            var startSeq = _db.GetSeq(db);
            var view = store.LoadView(db, items);
            // A backup says how often something was edited, not when it was read: what is further here stays.
            var outcome = SyncMerge.Merge(view, new MergeRequest(items, Array.Empty<string>(), (_, _) => true, FileRestore: true));
            if (outcome.Writes.Count > 0 || outcome.Tombstones.Count > 0)
            {
                var newSeq = startSeq + 1;
                store.Apply(db, outcome, newSeq, "backup", "backup");
                _db.SetSeq(db, newSeq);
                _db.RenderCache.Invalidate();
                changed = true;
            }
            var mangaAdded = outcome.Writes.Count(w => w.Kind == SyncKind.Manga && view.Get(SyncKind.Manga, w.Key) == null);
            var mangaUpdated = outcome.Writes.Count(w => w.Kind == SyncKind.Manga) - mangaAdded;
            var chapters = outcome.Writes.Count(w => w.Kind == SyncKind.Chapter);
            var categories = outcome.Writes.Count(w => w.Kind == SyncKind.Category) + outcome.Tombstones.Count;
            return new Backup.RestoreResult(mangaAdded, mangaUpdated, chapters, categories);
        });
        if (changed && _store is not null)
        {
            var touched = await _db.ReadAsync(db =>
                (IReadOnlyList<long>)db.Query("SELECT id FROM manga").Select(r => r.Long("id")).ToList());
            _store.RaiseChanged(touched, ChangeOrigin.Local, null, Array.Empty<ProgressHandoff>());
        }
        return result;
    }

    public bool StoreExists()
    {
        using var db = _db.Open();
        return new ItemStore(_db).StoreExists(db);
    }

    internal static (BackupMessage Backup, bool Changed) BuildDelta(ItemStore store, SqliteConnection db,
        long cursor, string deviceKey, MergeOutcome outcome, bool chapterDelta = false, HeldTitles? held = null, string? form = null)
    {
        var changed = outcome.ChangedForClient;
        var want = new Dictionary<(SyncKind, string), SyncItem>();

        void Add(SyncItem item) => want[(item.Kind, item.Key)] = item;

        foreach (var item in store.ItemsSince(db, cursor))
        {
            if (item.Kind == SyncKind.Category)
            {
                Add(item);
                if (item.Seq > cursor && item.Origin != deviceKey) changed = true;
            }
            else if (item.Origin == deviceKey)
            {
                continue;
            }
            else
            {
                Add(item);
                changed = true;
            }
        }

        foreach (var group in outcome.ReturnKeys)
        {
            switch (group.Key)
            {
                case "Manga":
                    foreach (var item in store.LoadMangaItems(db, group.Value)) Add(item);
                    break;
                case "Chapter":
                    foreach (var item in store.LoadChapterItemsByKeys(db, group.Value)) Add(item);
                    break;
                case "Category":
                    foreach (var item in store.LoadAllCategories(db))
                    {
                        if (group.Value.Contains(item.Key)) Add(item);
                    }
                    break;
                default:
                    foreach (var item in store.LoadSections(db, group.Key, group.Value)) Add(item);
                    break;
            }
        }

        var parents = want.Values
            .Where(i => i.Kind == SyncKind.Chapter && !want.ContainsKey((SyncKind.Manga, i.ParentKey)))
            .Select(i => i.ParentKey)
            .Distinct()
            .ToList();
        foreach (var item in store.LoadMangaItems(db, parents)) Add(item);

        var mangaKeys = want.Values.Where(i => i.Kind == SyncKind.Manga).Select(i => i.Key).ToList();
        if (chapterDelta)
        {
            // Capped devices merge chapters by URL, so only chapters that moved since
            // the cursor travel; unchanged ones stay as the device has them. Category
            // rows ride when anything category-shaped moved past the cursor (the echoed
            // list drives the client delete path) and with every title, which names its
            // categories by their place in that list. Only an idle answer drops them.
            if (mangaKeys.Count == 0 && !store.CategoryActivitySince(db, cursor))
            {
                foreach (var key in want.Keys.Where(k => k.Item1 == SyncKind.Category).ToList())
                {
                    want.Remove(key);
                }
            }
        }
        else
        {
            foreach (var chapter in store.LoadChapterItems(db, mangaKeys)) Add(chapter);
        }

        if (form is not null) MergeForms.Rewrite(want, db, store, form, held ?? HeldTitles.None);
        return (Render(want.Values), changed);
    }

    internal static string DeviceKey(string deviceId, string deviceName) =>
        deviceId.Length > 0 ? deviceId : deviceName;
}
