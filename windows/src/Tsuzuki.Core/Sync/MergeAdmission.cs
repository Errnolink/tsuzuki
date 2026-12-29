using Google.Protobuf;
using Microsoft.Data.Sqlite;
using Tsuzuki.Core.Merging.Graph;
using Tsuzuki.Core.Proto;
using Tsuzuki.Core.Storage;
using Tsuzuki.Core.Tracking;
using static Tsuzuki.Core.Storage.SyncRows;

namespace Tsuzuki.Core.Sync;

/// <param name="Items">What goes through the ordinary merge: chapters, plain listings, categories, sections.</param>
/// <param name="Writes">Manga items the hub writes itself, after the ordinary merge.</param>
internal sealed record Admission(List<SyncItem> Items, List<SyncItem> Writes, bool FullRequested, IReadOnlyList<string> Returns);

/// <summary>
/// What an upload may change, decided before the merge (EXCHANGE.md 4). An old client
/// gives progress on a title a new phone claimed and nothing else; the rest is staged. A
/// new client's title is fenced by generation against the one the hub holds, and what it
/// writes is put into the hub's legacy rows. Reading progress is never fenced.
/// </summary>
internal static class MergeAdmission
{
    public static Admission Run(SqliteConnection db, ItemStore store, List<SyncItem> items, string device, bool native, bool full, HeldTitles held)
    {
        var orders = MergeForms.CategoryOrders(db, store);
        var writes = new List<SyncItem>();
        var manga = items.Where(i => i.Kind == SyncKind.Manga).ToList();
        var kept = items.Where(i => i.Kind != SyncKind.Manga).ToList();
        var fullRequested = false;
        var storedCache = new Dictionary<string, SyncItem?>(StringComparer.Ordinal);
        SyncItem? Stored(string key)
        {
            if (!storedCache.TryGetValue(key, out var item))
            {
                item = store.LoadMangaItems(db, [key]).FirstOrDefault();
                storedCache[key] = item;
            }
            return item;
        }

        HeldTitle? Claimed(SyncItem parent) => MergeForms.Read(parent).Messages("mergedMangaReferences")
            .Where(edge => edge.Whole("mangaSourceId") != OriginKey.MergedSource)
            .Select(edge => held.ByKey(MergeForms.Key(OriginKey.OfEdge(edge)))).FirstOrDefault(title => title is { Title.NeedsParent: true });

        if (!native)
        {
            foreach (var item in manga)
            {
                var title = held.ByKey(item.Key);
                if (title is null && MangaKeyParts(item.Key) is { Source: OriginKey.MergedSource } && Claimed(item) is { } claimed)
                {
                    MergeState.Stage(db, device, claimed.OwnerKey, "Manga", item.Key, item.Payload, "topology");
                    if (Stored(item.Key) is { } other && ProgressOnly(other, item) is { } read) writes.Add(read);
                    continue;
                }
                if (title is null || (!title.Title.NeedsParent && item.Key != title.ParentKey))
                {
                    kept.Add(item);
                    continue;
                }
                var stored = Stored(item.Key);
                var reason = item.Key == title.ParentKey ? "topology" : "review";
                if (stored is null || DiffersBeyondProgress(stored, item))
                    MergeState.Stage(db, device, title.OwnerKey, "Manga", item.Key, item.Payload, reason);
                var progress = stored is null ? null : ProgressOnly(stored, item);
                if (progress is not null) writes.Add(progress);
            }
            return new(kept, writes, false, []);
        }

        var returns = new List<string>();
        var removedLinks = store.LoadRemovedLinks(db);
        var named = items.Any(i => i.Kind == SyncKind.Category);
        var renamed = Renamed(store.LoadAllCategories(db), items);
        IReadOnlyList<string> RefsOf(SyncItem item) => named
            ? [.. item.Refs.Select(reference => renamed.GetValueOrDefault(reference, reference))]
            : [.. MergeForms.Read(item).Items<long>("categories").Where(orders.ContainsKey).Select(order => orders[order])];
        HeldTitle? Known(LibraryTitle title)
        {
            var keys = title.Origins.Select(origin => MergeForms.Key(origin.Key)).ToList();
            if (keys.Append(MergeForms.Key(title.ParentKey)).Select(held.ByKey).FirstOrDefault(found => found is not null) is { } found) return found;
            var parentKey = Stored(MergeForms.Key(title.ParentKey)) is not null ? MergeForms.Key(title.ParentKey) : MergeForms.ParentOfPart(db, store, keys[0]);
            return parentKey is not null && MergeForms.ResolveLegacyGroup(db, store, parentKey) is { } legacy
                ? new HeldTitle(MergeForms.Key(legacy.Owner), parentKey, 0, "", legacy)
                : null;
        }
        bool Decide(LibraryTitle title, long generation, HeldTitle? known, IReadOnlyList<string> refs, List<(LegacyMessage Record, SyncItem Item)> records) =>
            new MergeDecision(db, store, device, storedCache.Clear, Stored, orders, removedLinks, kept, writes, returns).Decide(title, generation, known, refs, records);

        var handled = new HashSet<string>(StringComparer.Ordinal);
        foreach (var item in manga)
        {
            if (handled.Contains(item.Key) || MangaKeyParts(item.Key) is not { } keyParts) continue;
            var arrived = MergeForms.ArrivedTitle(MergeForms.Read(item));
            if (arrived is null) continue;
            var ownerKey = MangaKey(keyParts.Source, keyParts.Url);
            var known = Known(arrived.Title);
            var group = manga.Where(m => !handled.Contains(m.Key) && Belongs(m, arrived.Title, ownerKey)).ToList();
            if (arrived.Native ? known is null && !arrived.Title.NeedsParent : known is null or { Json: "" })
            {
                kept.Add(item);
                kept.AddRange(group);
                continue;
            }
            handled.Add(item.Key);
            foreach (var member in group) handled.Add(member.Key);
            var shown = arrived.Native ? MergeForms.WithRecord(arrived.Title, MergeForms.Read(item)) : arrived.Title;
            fullRequested |= Decide(shown, arrived.Generation, known, RefsOf(item), [(MergeForms.Read(item), item), .. group.Select(m => (MergeForms.Read(m), m))]);
        }

        foreach (var item in manga.Where(m => !handled.Contains(m.Key) && MangaKeyParts(m.Key) is { Source: OriginKey.MergedSource }))
        {
            // A 6969 record from a new client (W4): converted when its group is whole, staged otherwise.
            var parent = MergeForms.Read(item);
            var partKeys = parent.Messages("mergedMangaReferences")
                .Where(edge => edge.Whole("mangaSourceId") != OriginKey.MergedSource && edge.Text("mangaUrl").Length > 0)
                .Select(edge => MangaKey(edge.Whole("mangaSourceId"), edge.Text("mangaUrl"))).ToList();
            var group = manga.Where(m => partKeys.Contains(m.Key) && !handled.Contains(m.Key)).ToList();
            var records = new List<LegacyMessage> { parent };
            records.AddRange(group.Select(MergeForms.Read));
            records.AddRange(partKeys.Where(key => group.All(g => g.Key != key)).Select(key => Stored(key)).Where(s => s is not null).Select(s => MergeForms.Read(s!)));
            handled.Add(item.Key);
            foreach (var member in group) handled.Add(member.Key);
            var members = group.Select(m => (MergeForms.Read(m), m)).ToList();
            LibraryTitle? title = null;
            try
            {
                var graph = MergeConverter.Convert(new LegacyMessage(MessageShape.Backup).Set("backupManga", records));
                title = graph.Quarantine.Count == 0 ? graph.Titles.SingleOrDefault() is { Wrapper: not null } found ? found : null : null;
            }
            catch (FormatException)
            {
            }
            if (title is null)
            {
                // Not whole here: held until a full names the group. A full that does not name it has no more to give.
                MergeState.Stage(db, device, MergeForms.Key(OriginKey.Of(parent)), "Manga", item.Key, item.Payload, "legacy");
                foreach (var (_, member) in members) MergeState.Stage(db, device, MergeForms.Key(OriginKey.Of(parent)), "Manga", member.Key, member.Payload, "legacy");
                fullRequested |= !full;
                continue;
            }
            fullRequested |= Decide(title, 0, Known(title), RefsOf(item), members);
        }

        foreach (var item in manga.Where(m => !handled.Contains(m.Key)))
        {
            var title = held.ByKey(item.Key);
            if (title is null || !title.Title.NeedsParent)
            {
                if (title?.ParentKey != item.Key) kept.Add(item);
                continue;
            }
            // An origin record of a held title whose owner did not ride: progress only, as for an old client.
            var progress = Stored(item.Key) is { } stored ? ProgressOnly(stored, item) : null;
            if (progress is not null) writes.Add(progress);
        }
        return new(kept, writes, fullRequested, returns);
    }

    private static bool Belongs(SyncItem item, LibraryTitle title, string ownerKey) =>
        item.Key != ownerKey && MangaKeyParts(item.Key) is { } key && title.Origins.Any(o => o.Key.Source == key.Source && o.Key.Url == key.Url);

    private static Dictionary<string, string> Renamed(IReadOnlyList<SyncItem> stored, IReadOnlyList<SyncItem> items)
    {
        var keys = stored.Select(category => category.Key).ToHashSet(StringComparer.Ordinal);
        var byName = stored.GroupBy(category => category.Name).ToDictionary(group => group.Key, group => group.First().Key);
        return items.Where(item => item.Kind == SyncKind.Category && !keys.Contains(item.Key) && item.Name.Length > 0 && byName.ContainsKey(item.Name))
            .GroupBy(item => item.Key).ToDictionary(group => group.Key, group => byName[group.First().Name]);
    }

    /// <summary>
    /// The stored record with what never is fenced: history (latest read, longest duration apart)
    /// and a tracker's rising chapter. Null when the incoming record adds nothing.
    /// </summary>
    public static SyncItem? ProgressOnly(SyncItem stored, SyncItem incoming)
    {
        var kept = BackupManga.Parser.ParseFrom(stored.Payload);
        var arrived = BackupManga.Parser.ParseFrom(incoming.Payload);
        // Both always run: new history must not hide a tracker that rose.
        if (!(MergeHistory(kept, arrived) | RaiseTrackers(kept, arrived))) return null;
        return stored with
        {
            Version = stored.Version + 1,
            ModifiedAt = Math.Max(stored.ModifiedAt, incoming.ModifiedAt),
            Payload = kept.ToByteArray(),
        };
    }

    public static bool MergeHistory(BackupManga kept, BackupManga arrived)
    {
        var changed = false;
        foreach (var entry in arrived.History)
        {
            var mine = kept.History.FirstOrDefault(h => h.Url == entry.Url);
            if (mine is null)
            {
                kept.History.Add(entry.Clone());
                changed = true;
            }
            else if (entry.LastRead > mine.LastRead || entry.ReadDuration > mine.ReadDuration)
            {
                mine.LastRead = Math.Max(mine.LastRead, entry.LastRead);
                mine.ReadDuration = Math.Max(mine.ReadDuration, entry.ReadDuration);
                changed = true;
            }
        }
        return changed;
    }

    private static bool RaiseTrackers(BackupManga kept, BackupManga arrived)
    {
        var changed = false;
        foreach (var track in kept.Tracking)
        {
            var other = arrived.Tracking.FirstOrDefault(t => t.SyncId == track.SyncId && TrackerIds.RemoteId(t) == TrackerIds.RemoteId(track));
            if (other is null) continue;
            if (other.LastChapterRead > track.LastChapterRead)
            {
                (track.LastChapterRead, track.Status) = (other.LastChapterRead, other.Status);
                changed = true;
            }
            if (other.TotalChapters > track.TotalChapters)
            {
                track.TotalChapters = other.TotalChapters;
                changed = true;
            }
        }
        return changed;
    }

    /// <summary>Whether an old client's record says more than progress: that part is held for review, not written.</summary>
    private static bool DiffersBeyondProgress(SyncItem stored, SyncItem incoming)
    {
        static byte[] Shape(SyncItem item)
        {
            var manga = BackupManga.Parser.ParseFrom(item.Payload);
            manga.History.Clear();
            manga.LastModifiedAt = 0;
            manga.ClearFavoriteModifiedAt();
            manga.Version = 0;
            foreach (var track in manga.Tracking)
            {
                track.LastChapterRead = 0;
                track.TotalChapters = 0;
                track.Status = 0;
            }
            return manga.ToByteArray();
        }
        return !Shape(stored).AsSpan().SequenceEqual(Shape(incoming));
    }
}
