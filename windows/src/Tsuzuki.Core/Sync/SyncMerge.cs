using Google.Protobuf;
using Tsuzuki.Core.Proto;
using Tsuzuki.Core.Storage;
using Tsuzuki.Core.Tracking;

namespace Tsuzuki.Core.Sync;

/// <param name="BothChanged">Whether the stored item and the incoming one were both changed
/// since the device last synced, so neither was written with the other in view.</param>
/// <param name="RemovedHere">The tracker links taken off or replaced on the PC, by title. Without a
/// remote ID it is not known which entry was taken off, and every link to that tracker counts.</param>
internal sealed record MergeRequest(IReadOnlyList<SyncItem> Items, IReadOnlyList<string> DeletedCategories,
    Func<SyncItem, SyncItem, bool>? BothChanged = null, ILookup<string, (long SyncId, long? RemoteId)>? RemovedHere = null,
    bool FileRestore = false);

internal sealed class MergeOutcome
{
    public List<SyncItem> Writes { get; } = new();
    public List<string> Tombstones { get; } = new();
    public Dictionary<string, List<string>> ReturnKeys { get; } = new();
    public bool ChangedForClient;

    public void ReturnItem(SyncItem current)
    {
        var key = current.Kind is SyncKind.Manga or SyncKind.Chapter or SyncKind.Category
            ? current.Kind.ToString()
            : ItemStore.SectionRowKind(current);
        if (!ReturnKeys.TryGetValue(key, out var keys))
        {
            keys = new List<string>();
            ReturnKeys[key] = keys;
        }
        keys.Add(current.Key);
        ChangedForClient = true;
    }
}

/// <summary>
/// Applies sync items to a stored-state view. Versioned kinds (manga, chapter, category)
/// resolve by version, then modification time, then keep the stored copy; section kinds
/// are won by the incoming payload. Absence never deletes: only category tombstones do.
/// A version counts edits, not pages, so a chapter read on both sides while apart is not
/// left to it: the further place wins, finished before unfinished, then the higher page.
/// Tracker entries changed on both sides keep the further chapter and what the phone wrote,
/// and a tracker only one side has is kept: nothing tells a new link from one taken off on the
/// phone. What was taken off on the PC is known there, so the phone does not bring it back.
/// </summary>
internal static class SyncMerge
{
    public static MergeOutcome Merge(ItemView view, MergeRequest request)
    {
        var outcome = new MergeOutcome();
        var remappedKeys = new Dictionary<string, string>();

        foreach (var key in request.DeletedCategories)
        {
            var current = view.Get(SyncKind.Category, key);
            if (current is { Deleted: false }) outcome.Tombstones.Add(key);
        }

        foreach (var incoming in request.Items.Where(i => i.Kind == SyncKind.Category))
        {
            var item = incoming;
            var current = view.Get(SyncKind.Category, item.Key);
            if (current == null && item.Name.Length > 0)
            {
                var byName = view.CategoryByName(item.Name);
                if (byName != null)
                {
                    remappedKeys[item.Key] = byName.Key;
                    item = item with { Key = byName.Key };
                    current = byName;
                }
            }

            switch (current)
            {
                case null:
                    outcome.Writes.Add(item);
                    break;
                case { Deleted: true }:
                    if (item.Version > current.Version) outcome.Writes.Add(item);
                    else outcome.ChangedForClient = true;
                    break;
                default:
                    ResolveVersioned(view, outcome, item, current);
                    break;
            }
        }

        foreach (var incoming in request.Items.Where(i => i.Kind != SyncKind.Category))
        {
            var item = incoming;
            if (item.Kind == SyncKind.Manga && remappedKeys.Count > 0 && item.Refs.Count > 0)
            {
                var refs = item.Refs.Select(r => remappedKeys.GetValueOrDefault(r, r)).ToList();
                item = item with { Refs = refs };
            }

            if (item.IsVersioned)
            {
                var current = view.Get(item.Kind, item.Key);
                if (item.Kind == SyncKind.Manga && request.RemovedHere is { } removed && removed.Contains(item.Key)) item = WithoutRemovedLinks(item, current, removed[item.Key]);
                if (current != null && request.BothChanged?.Invoke(item, current) == true && Combine(item, current, request.FileRestore) is { } combined)
                {
                    outcome.Writes.Add(combined);
                    outcome.ReturnItem(combined);
                }
                else
                {
                    ResolveVersioned(view, outcome, item, current);
                }
            }
            else
            {
                var current = view.Get(item.Kind, item.Key);
                if (current == null || !item.Payload.AsSpan().SequenceEqual(current.Payload))
                {
                    outcome.Writes.Add(item);
                }
            }
        }

        return outcome;
    }

    private static SyncItem WithoutRemovedLinks(SyncItem item, SyncItem? current, IEnumerable<(long SyncId, long? RemoteId)> removed)
    {
        if (current == null) return item;
        var manga = BackupManga.Parser.ParseFrom(item.Payload);
        var stored = BackupManga.Parser.ParseFrom(current.Payload).Tracking;
        var gone = manga.Tracking.Where(link => !stored.Any(t => SameLink(t, link))
            && removed.Any(r => r.SyncId == link.SyncId && (r.RemoteId is not { } remote || remote == TrackerIds.RemoteId(link)))).ToList();
        if (gone.Count == 0) return item;
        foreach (var link in gone) manga.Tracking.Remove(link);
        return item with { Payload = manga.ToByteArray() };
    }

    private static bool SameLink(BackupTracking a, BackupTracking b) =>
        a.SyncId == b.SyncId && TrackerIds.RemoteId(a) == TrackerIds.RemoteId(b);

    private static SyncItem? Combine(SyncItem item, SyncItem current, bool fileRestore)
    {
        var itemWins = item.Version > current.Version
            || (item.Version == current.Version && item.ModifiedAt > current.ModifiedAt);
        var (winner, other) = itemWins ? (item, current) : (current, item);
        var version = winner.Version + 1;
        var modified = Math.Max(item.ModifiedAt, current.ModifiedAt);
        var refs = winner.Refs;
        if (fileRestore && item.Kind == SyncKind.Manga && other.Refs.Count > 0)
        {
            refs = winner.Refs.Union(other.Refs).ToList();
        }
        var payload = item.Kind == SyncKind.Chapter
            ? CombineChapter(winner, other, version, modified)
            : CombineManga(winner, other, item, version, modified, fileRestore, refs.Count != winner.Refs.Count);
        return payload == null ? null : winner with { Version = version, ModifiedAt = modified, Payload = payload, Refs = refs };
    }

    private static byte[]? CombineChapter(SyncItem winner, SyncItem other, long version, long modified)
    {
        var chapter = BackupChapter.Parser.ParseFrom(winner.Payload);
        var behind = BackupChapter.Parser.ParseFrom(other.Payload);
        var further = (behind.Read, behind.LastPageRead).CompareTo((chapter.Read, chapter.LastPageRead)) > 0;
        if (!further && (chapter.Bookmark || !behind.Bookmark)) return null;
        if (further) (chapter.Read, chapter.LastPageRead) = (behind.Read, behind.LastPageRead);
        chapter.Bookmark |= behind.Bookmark;
        chapter.Version = version;
        chapter.LastModifiedAt = modified;
        return chapter.ToByteArray();
    }

    private static byte[]? CombineManga(SyncItem winner, SyncItem other, SyncItem incoming, long version, long modified, bool fileRestore, bool refsChanged)
    {
        var manga = BackupManga.Parser.ParseFrom(winner.Payload);
        var known = new Dictionary<string, BackupHistory>();
        foreach (var entry in manga.History) known[entry.Url] = entry;
        var behind = BackupManga.Parser.ParseFrom(other.Payload);
        var changed = CombineTracking(manga, behind, ReferenceEquals(incoming, other)) || refsChanged;
        if (fileRestore && manga.HasFavorite && !manga.Favorite && (!behind.HasFavorite || behind.Favorite))
        {
            manga.Favorite = true;
            if (behind.HasFavoriteModifiedAt) manga.FavoriteModifiedAt = behind.FavoriteModifiedAt;
            else manga.ClearFavoriteModifiedAt();
            changed = true;
        }
        foreach (var entry in behind.History)
        {
            if (!known.TryGetValue(entry.Url, out var kept))
            {
                manga.History.Add(entry);
            }
            else if (entry.LastRead > kept.LastRead)
            {
                kept.LastRead = entry.LastRead;
            }
            else
            {
                continue;
            }
            changed = true;
        }
        if (!changed) return null;
        manga.Version = version;
        manga.LastModifiedAt = modified;
        return manga.ToByteArray();
    }

    private static bool CombineTracking(BackupManga manga, BackupManga behind, bool behindIsIncoming)
    {
        var changed = false;
        foreach (var track in manga.Tracking)
        {
            var other = behind.Tracking.FirstOrDefault(t => SameLink(t, track));
            if (other is null) continue;
            var before = track.Clone();
            if (other.LastChapterRead > track.LastChapterRead) (track.LastChapterRead, track.Status) = (other.LastChapterRead, other.Status);
            if (other.Score > 0 && (behindIsIncoming || track.Score == 0)) track.Score = other.Score;
            if (other.StartedReadingDate > 0 && (track.StartedReadingDate == 0 || other.StartedReadingDate < track.StartedReadingDate)) track.StartedReadingDate = other.StartedReadingDate;
            track.FinishedReadingDate = Math.Max(track.FinishedReadingDate, other.FinishedReadingDate);
            track.Private |= other.Private;
            changed |= !track.Equals(before);
        }
        foreach (var link in behind.Tracking.Where(link => manga.Tracking.All(t => t.SyncId != link.SyncId)).ToList())
        {
            manga.Tracking.Add(link);
            changed = true;
        }
        return changed;
    }

    private static void ResolveVersioned(ItemView view, MergeOutcome outcome, SyncItem item, SyncItem? current)
    {
        switch (current)
        {
            case null:
            case { } existing when item.Version > existing.Version:
                outcome.Writes.Add(item);
                break;
            case { } existing when item.Version < existing.Version:
                outcome.ReturnItem(existing);
                break;
            case { } existing:
                ResolveTie(view, outcome, item, existing);
                break;
        }
    }

    private static void ResolveTie(ItemView view, MergeOutcome outcome, SyncItem item, SyncItem current)
    {
        if (view.SameContent(item, current)) return;
        if (item.ModifiedAt > current.ModifiedAt) outcome.Writes.Add(item);
        else if (item.ModifiedAt < current.ModifiedAt) outcome.ReturnItem(current);
        else
        {
            var cmp = string.CompareOrdinal(item.Origin ?? "", current.Origin ?? "");
            if (cmp > 0) outcome.Writes.Add(item);
            else outcome.ReturnItem(current);
        }
    }
}
