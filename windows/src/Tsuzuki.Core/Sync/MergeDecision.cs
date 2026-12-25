using Google.Protobuf;
using Microsoft.Data.Sqlite;
using Tsuzuki.Core.Merging.Graph;
using Tsuzuki.Core.Proto;
using Tsuzuki.Core.Storage;
using static Tsuzuki.Core.Storage.SyncRows;

namespace Tsuzuki.Core.Sync;

internal sealed class MergeDecision(SqliteConnection db, ItemStore store, string device, Action changed, Func<string, SyncItem?> stored, IReadOnlyDictionary<long, string> orders,
    ILookup<string, (long SyncId, long? RemoteId)> removedLinks, List<SyncItem> kept, List<SyncItem> writes, List<string> returns)
{
    private const string PeerTitle = "peer:title";

    public bool Decide(LibraryTitle arrived, long generation, HeldTitle? known, IReadOnlyList<string> arrivedRefs,
        List<(LegacyMessage Record, SyncItem Item)> records)
    {
        var from = records.Count > 0 ? records[0].Item : null;
        if (known is null)
        {
            Write(arrived, Math.Max(generation, 1), null, arrivedRefs, records, from);
            return true;
        }

        var homeKey = known.Title.NeedsParent ? known.ParentKey : known.OwnerKey;
        var home = stored(homeKey);
        var converted = known.ConvertedId is not null;
        var current = home is null || converted ? known.Title : MergeForms.WithRecord(known.Title, MergeForms.WithCategories(home, orders));
        IReadOnlyList<string> currentRefs = converted
            ? [.. known.Title.State.Items<long>("categories").Where(orders.ContainsKey).Select(order => orders[order])]
            : home?.Refs ?? [];

        var older = generation < known.Generation;
        var tie = generation == known.Generation;
        var sameTopology = MergeForms.Topology(arrived) == MergeForms.Topology(current);
        var partnerDecided = Lost(arrived, current);
        var lostBefore = Lost(current, arrived);
        var arrivedTopology = !older && (!tie || sameTopology || partnerDecided
            || (!lostBefore && string.CompareOrdinal(MergeForms.Topology(arrived), MergeForms.Topology(current)) > 0));
        var currentState = older || CurrentIsNewer(arrived, known, records);

        var result = Joined(arrivedTopology ? arrived : current, currentState ? current : arrived, currentState ? arrived : current, homeKey, addTrackers: !older);
        if (older) result = result with { Conflicts = current.Conflicts, Review = current.Review };
        else
        {
            result = United(result, current, arrived);
            if (tie && !sameTopology && !partnerDecided && !lostBefore) result = WithPeer(result, arrivedTopology ? current : arrived);
        }
        var refs = currentState ? currentRefs : arrivedRefs;

        var told = SameState(result, arrived) && refs.ToHashSet().SetEquals(arrivedRefs)
            && (lostBefore || MergeForms.Topology(result) == MergeForms.Topology(arrived));
        if (!told) returns.AddRange([MergeForms.Key(result.Owner), .. result.NeedsParent ? [MergeForms.Key(result.ParentKey)] : Array.Empty<string>()]);

        Write(result, Math.Max(generation, known.Generation), known, refs, records, from, older);
        return known.Json.Length == 0 || (arrivedTopology && !sameTopology);
    }

    private void Write(LibraryTitle title, long generation, HeldTitle? known, IReadOnlyList<string> refs,
        List<(LegacyMessage Record, SyncItem Item)> records, SyncItem? from, bool older = false)
    {
        title = title with { Origins = [.. title.Origins.Select(origin => origin.Role == OriginRole.Pending && Exists(origin.Key, records) ? origin with { Role = OriginRole.Attached } : origin)] };
        var ownerKey = MergeForms.Key(title.Owner);
        var parentKey = known is not null && !title.NeedsParent ? known.ParentKey : MergeForms.Key(title.ParentKey);
        if (MergeForms.Project(title).Blocked.Count > 0)
        {
            foreach (var (_, item) in records) MergeState.Stage(db, device, ownerKey, "Manga", item.Key, item.Payload, "blocked");
            return;
        }

        var converted = known?.ConvertedId is { } id && MergeTopology.Follow(db, MergeTitles.OfOwner(db, id)!, title, generation);
        var edited = false;
        if (known?.ConvertedId is not null)
        {
            changed();
            edited = generation != known.Generation || MergeForms.Topology(title) != MergeForms.Topology(known.Title) || title.Conflicts.Count != known.Title.Conflicts.Count;
            if (!converted) Put(MergeForms.ParentRecord(known.Title).Set("favorite", false).Set("mergedMangaReferences", null)
                .Set("version", known.Title.Wrapper!.Header.Whole("version") + 1), [], null);
        }
        if (converted) title = title with { Origins = [.. title.Origins.OrderBy(origin => origin.Role != OriginRole.Primary).ThenBy(origin => origin.Priority).ThenBy(origin => origin.Key)] };

        if (title.NeedsParent)
        {
            var parent = Put(MergeForms.ParentRecord(title), refs, from, edited);
            title = MergeForms.WithRecord(title, MergeForms.WithCategories(parent, orders)) with { Recovery = title.Recovery };
            foreach (var entry in title.Recovery)
            {
                kept.AddRange(entry.Chapters.Select(chapter => new SyncItem
                {
                    Kind = SyncKind.Chapter, Key = ChapterKey(parentKey, entry.Url), ParentKey = parentKey,
                    Version = chapter.Whole("version"), ModifiedAt = chapter.Whole("lastModifiedAt"), Payload = chapter.Write(),
                }));
            }
        }
        if (known is not null && (!title.NeedsParent || known.ParentKey != parentKey)) Retire(known.ParentKey);
        if (!converted && known is not null && known.OwnerKey != ownerKey && !records.Any(r => r.Item.Key == known.OwnerKey) && stored(known.OwnerKey) is { } former)
            Put(Part(MergeForms.Read(former)), [], former);

        foreach (var (record, item) in records)
        {
            var member = title.Origins.Any(origin => origin.Key == OriginKey.Of(record) && origin.Role != OriginRole.Detached);
            if (!older && !member && title.Origins.Any(origin => origin.Key == OriginKey.Of(record)))
            {
                kept.Add(item);
                continue;
            }
            if (stored(item.Key) is { } present && (older || !member))
            {
                if (MergeAdmission.ProgressOnly(present, item) is { } progress) writes.Add(progress);
                continue;
            }
            var newest = stored(item.Key) is { } newer && newer.Version > item.Version ? MergeForms.Read(newer) : record;
            if (converted && stored(item.Key) is { } listing)
                Put(OldShape.Overwrite(newest, MergeForms.Read(listing), [.. OldShape.PartFields, "tracking"]).Set("memo", Rest(newest)), listing.Refs, item);
            else if (item.Key != ownerKey) Put(Part(newest), [], item);
            else if (title.NeedsParent) Put(Part(newest).Set("memo", MergeForms.NativeMemo(title with { Recovery = [] }, generation, Rest(newest))), [], item);
            else Put(OldShape.Overwrite(newest, title.State, OldShape.StateFields).Set("tracking", title.Trackers)
                .Set("memo", MergeForms.NativeMemo(title, generation, Rest(newest))), refs, item, edited);
        }

        if (converted) return;
        var json = (title with { Recovery = [] }).ToTree().ToString();
        MergeState.Hold(db, new HeldTitle(ownerKey, parentKey, generation, json, title), known);
    }

    private bool Exists(OriginKey key, List<(LegacyMessage Record, SyncItem Item)> records) =>
        records.Any(r => OriginKey.Of(r.Record) == key) || stored(MergeForms.Key(key)) is not null;

    private static byte[] Rest(LegacyMessage record) => MergeManifest.Detach(record.Bytes("memo")).Memo;

    private static LegacyMessage Part(LegacyMessage record) =>
        record.Copy().Set("favorite", false).Set("categories", null).Set("tracking", null).Set("memo", Rest(record));

    private void Retire(string parentKey)
    {
        if (stored(parentKey) is not { } parent) return;
        Put(MergeForms.Read(parent).Set("favorite", false).Set("mergedMangaReferences", null), [], parent);
    }

    private SyncItem Put(LegacyMessage record, IReadOnlyList<string> refs, SyncItem? from, bool edited = false)
    {
        var proto = BackupManga.Parser.ParseFrom(record.Without("chapters", "categories").Write());
        var key = MangaKey(record.Whole("source"), record.Text("url"));
        var version = proto.Version;
        var modified = Math.Max(proto.LastModifiedAt, from?.ModifiedAt ?? 0);
        if (stored(key) is { } before)
        {
            var held = BackupManga.Parser.ParseFrom(before.Payload);
            var withHistory = held.Clone();
            MergeAdmission.MergeHistory(withHistory, proto);
            var sameHistory = withHistory.Equals(held);
            proto.History.Clear();
            proto.History.AddRange(withHistory.History);
            proto.Version = held.Version;
            withHistory.Version = held.Version;
            var same = PayloadEquals(SyncKind.Manga, proto.ToByteArray(), withHistory.ToByteArray()) && refs.ToHashSet().SetEquals(before.Refs);
            if (!edited && same && sameHistory && version <= before.Version) return before;
            version = version > before.Version ? version : same && !edited ? before.Version : before.Version + 1;
            modified = Math.Max(modified, before.ModifiedAt);
        }
        proto.Version = version;
        proto.LastModifiedAt = modified;
        var written = new SyncItem { Kind = SyncKind.Manga, Key = key, Version = version, ModifiedAt = modified, Refs = refs, Payload = proto.ToByteArray() };
        writes.Add(written);
        return written;
    }

    private bool CurrentIsNewer(LibraryTitle arrived, HeldTitle known, List<(LegacyMessage Record, SyncItem Item)> records)
    {
        var pairs = new List<(long Current, long Arrived)>();
        if (records.FirstOrDefault(r => r.Item.Key == known.OwnerKey).Item is { } owner && stored(known.OwnerKey) is { } ownerRow) pairs.Add((ownerRow.Version, owner.Version));
        if (arrived.Wrapper?.Header is { } header && header.Has("version") && stored(known.ParentKey) is { } parentRow) pairs.Add((parentRow.Version, header.Whole("version")));
        return pairs.Any(pair => pair.Current > pair.Arrived) && pairs.All(pair => pair.Current >= pair.Arrived);
    }

    private LibraryTitle Joined(LibraryTitle topology, LibraryTitle state, LibraryTitle other, string homeKey, bool addTrackers)
    {
        var origins = topology.Origins.Select(origin =>
        {
            var settings = state.Origins.FirstOrDefault(o => o.Key == origin.Key) ?? origin;
            return origin with
            {
                Update = settings.Update, Download = settings.Download, Priority = settings.Priority, EdgeExtra = settings.EdgeExtra,
                Header = origin.Header ?? other.Origins.FirstOrDefault(o => o.Key == origin.Key)?.Header,
            };
        }).ToList();
        return topology with
        {
            State = state.State,
            InfoOrigin = origins.Any(origin => origin.Key == state.InfoOrigin) ? state.InfoOrigin : topology.InfoOrigin,
            SortMode = state.SortMode,
            Trackers = Trackers(state.Trackers, other.Trackers, homeKey, addTrackers),
            Origins = origins,
            Wrapper = topology.Wrapper is { } wrapper ? wrapper with { Header = (state.Wrapper ?? wrapper).Header } : null,
        };
    }

    private List<LegacyMessage> Trackers(IReadOnlyList<LegacyMessage> own, IReadOnlyList<LegacyMessage> others, string homeKey, bool add)
    {
        var result = new List<LegacyMessage>();
        foreach (var tracker in own)
        {
            var raised = tracker.Copy();
            foreach (var other in others.Where(other => other.Whole("syncId") == tracker.Whole("syncId") && MergeConverter.SameTarget(other, tracker)))
            {
                if (other.Decimal("lastChapterRead") > raised.Decimal("lastChapterRead")) raised.CopyField("lastChapterRead", other).CopyField("status", other);
                if (other.Whole("totalChapters") > raised.Whole("totalChapters")) raised.CopyField("totalChapters", other);
            }
            result.Add(raised);
        }
        if (!add) return result;
        var removed = removedLinks[homeKey];
        result.AddRange(others.Where(other => own.All(tracker => tracker.Whole("syncId") != other.Whole("syncId"))
            && !removed.Any(link => link.SyncId == other.Whole("syncId") && (link.RemoteId is not { } remote || remote == MergeConverter.RemoteId(other)))));
        return result;
    }

    private static bool SameState(LibraryTitle left, LibraryTitle right) =>
        OldShape.StateFields.Where(field => field != "categories").All(field => left.State.FieldTree(field).SameAs(right.State.FieldTree(field)))
        && left.Trackers.Count == right.Trackers.Count && left.Trackers.All(tracker => right.Trackers.Any(tracker.SameAs));

    private static bool Lost(LibraryTitle winner, LibraryTitle loser) => winner.Conflicts.Any(conflict =>
    {
        if (conflict.Field != PeerTitle) return false;
        try
        {
            return MergeForms.Topology(LibraryTitle.FromTree(conflict.Lost)) == MergeForms.Topology(loser);
        }
        catch (FormatException)
        {
            return false;
        }
    });

    private static LibraryTitle United(LibraryTitle title, LibraryTitle current, LibraryTitle arrived) => title with
    {
        Conflicts = [.. current.Conflicts.Concat(arrived.Conflicts).DistinctBy(conflict => conflict.ToTree().Canonical())],
        Review = [.. current.Review.Union(arrived.Review)],
    };

    private static LibraryTitle WithPeer(LibraryTitle title, LibraryTitle lost)
    {
        var peer = lost with { Recovery = [], Conflicts = [.. lost.Conflicts.Where(conflict => conflict.Field != PeerTitle)] };
        return title with
        {
            Conflicts = [.. title.Conflicts, new MergeConflict(PeerTitle, title.Owner, null, peer.ToTree())],
            Review = [.. title.Review.Union(["peer"])],
        };
    }
}
