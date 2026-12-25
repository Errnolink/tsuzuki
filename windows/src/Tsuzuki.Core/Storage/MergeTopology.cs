using Microsoft.Data.Sqlite;
using Tsuzuki.Core.Merging.Graph;

namespace Tsuzuki.Core.Storage;

internal static class MergeTopology
{
    private static readonly string[] Tables = ["merge_title", "merge_origin", "merge_tracker_parked", "merge_conflict", "merge_recovery"];

    public static LibraryTitle Read(SqliteConnection db, MergedRow title, IReadOnlyDictionary<long, long> orderOfUid)
    {
        LegacyMessage Numbered(LegacyMessage record)
        {
            var orders = record.Items<long>("categories").Where(orderOfUid.ContainsKey).Select(uid => orderOfUid[uid]).Order().ToList();
            return record.Set("categories", orders.Count > 0 ? orders : null);
        }

        var shown = MergeTitles.Record(db, title.MangaId)!;
        var row = db.Query("SELECT info_source, info_url, sort_mode FROM merge_title WHERE manga_id = $id", ("$id", title.MangaId)).First();
        var origins = db.Query("SELECT * FROM merge_origin WHERE manga_id = $id ORDER BY role <> 'primary', priority, source, url", ("$id", title.MangaId));
        var shownNumbered = Numbered(shown.Copy());
        var state = MergeTitles.Pick(shownNumbered, OldShape.StateFields).Set("favorite", shown.Flag("favorite"));
        var parent = Numbered(MergeTitles.LegacyParent(title, shown));
        var self = title.Wrapper.Messages("mergedMangaReferences").FirstOrDefault(edge => edge.Whole("mangaSourceId") == OriginKey.MergedSource);
        var conflicts = db.Query("SELECT * FROM merge_conflict WHERE manga_id = $id ORDER BY id", ("$id", title.MangaId)).Select(conflict => new MergeConflict(
            conflict.Text("field"), new(conflict.Long("source"), conflict.Text("url")),
            conflict.TextOrNull("kept") is { } kept ? JsonTree.Parse(kept) : null, JsonTree.Parse(conflict.Text("lost")))).ToList();
        return new LibraryTitle
        {
            Owner = KeyOf(origins[0]),
            State = state,
            InfoOrigin = new(row.Long("info_source"), row.Text("info_url")),
            SortMode = (int)row.Long("sort_mode"),
            Trackers = shown.Messages("tracking"),
            TrackerRecords = [.. db.Query("SELECT * FROM merge_tracker_parked WHERE manga_id = $id ORDER BY id", ("$id", title.MangaId))
                .Select(tracker => new TrackerRecord(KeyOf(tracker), LegacyMessage.Read(MessageShape.Tracking, tracker.Blob("record"))))],
            Origins = [.. origins.Select(origin => new TitleOrigin
            {
                Key = KeyOf(origin),
                Role = Enum.Parse<OriginRole>(origin.Text("role"), ignoreCase: true),
                Update = origin.Bool("follow"),
                Download = origin.Bool("download"),
                Priority = (int)origin.Long("priority"),
                EdgeExtra = LegacyMessage.Read(MessageShape.Edge, origin.Blob("edge")),
                Header = origin.LongOrNull("listing_id") is { } id ? Header(Numbered(Listing(db, id, id == title.MangaId))) : null,
            })],
            Wrapper = new(title.ParentKey, parent.Without("chapters", "history", "tracking", "mergedMangaReferences"),
                self?.Text("mergeUrl") == title.ParentUrl ? self.Without("chapterSortMode", "mergeUrl") : self?.Without("chapterSortMode")),
            Conflicts = conflicts,
            Review = conflicts.Any(conflict => conflict.Field.StartsWith("peer:", StringComparison.Ordinal)) ? ["peer"] : [],
        };
    }

    public static bool Follow(SqliteConnection db, MergedRow row, LibraryTitle title, long generation)
    {
        if (!title.NeedsParent)
        {
            Dissolve(db, row);
            return false;
        }
        if (MangaId(db, title.Owner) is not { } ownerId)
        {
            db.ExecuteNonQuery("""
                INSERT INTO manga(source, url, title, genres, favorite, payload) VALUES ($s, $u, $t, '', 0, $p)
                """, ("$s", title.Owner.Source), ("$u", title.Owner.Url), ("$t", title.State.Text("title")),
                ("$p", (title.Origins[0].Header ?? new(MessageShape.Manga)).Copy().Set("source", title.Owner.Source).Set("url", title.Owner.Url)
                    .Set("favorite", false).Set("categories", null).Write()));
            ownerId = MangaId(db, title.Owner)!.Value;
        }
        var held = db.Query("SELECT source, url, role FROM merge_origin WHERE manga_id = $id", ("$id", row.MangaId)).ToDictionary(KeyOf, origin => origin.Text("role"));
        var wanted = title.Origins.Where(origin => origin.Role != OriginRole.Detached).ToList();
        foreach (var origin in wanted.Where(origin => held.GetValueOrDefault(origin.Key, "detached") == "detached")) Attach(db, row.MangaId, origin);
        if (ownerId != row.MangaId) Rehome(db, row, ownerId);
        var kept = wanted.Select(origin => origin.Key).ToHashSet();
        foreach (var key in held.Where(origin => origin.Value != "detached" && !kept.Contains(origin.Key)).Select(origin => origin.Key)) Detach(db, ownerId, key);
        foreach (var origin in wanted)
        {
            db.ExecuteNonQuery("UPDATE merge_origin SET priority = $p, follow = $f, download = $d, edge = $e WHERE manga_id = $m AND source = $s AND url = $u",
                ("$p", origin.Priority), ("$f", origin.Update), ("$d", origin.Download), ("$e", origin.EdgeExtra.Write()),
                ("$m", ownerId), ("$s", origin.Key.Source), ("$u", origin.Key.Url));
        }
        db.ExecuteNonQuery("UPDATE merge_title SET info_source = $s, info_url = $u, sort_mode = $sm, generation = $g WHERE manga_id = $id",
            ("$s", title.InfoOrigin.Source), ("$u", title.InfoOrigin.Url), ("$sm", title.SortMode), ("$g", generation), ("$id", ownerId));
        WriteEdges(db, ownerId);
        db.ExecuteNonQuery("DELETE FROM merge_conflict WHERE manga_id = $id", ("$id", ownerId));
        foreach (var conflict in title.Conflicts) MergeTitles.AddConflict(db, ownerId, conflict);
        return true;
    }

    public static void Attach(SqliteConnection db, long ownerId, TitleOrigin origin)
    {
        db.ExecuteNonQuery("DELETE FROM merge_origin WHERE source = $s AND url = $u AND role = 'detached'", ("$s", origin.Key.Source), ("$u", origin.Key.Url));
        db.ExecuteNonQuery("""
            INSERT INTO merge_origin(manga_id, source, url, role, priority, follow, download, edge) VALUES ($m, $s, $u, 'pending', $p, $f, $d, $e)
            """, ("$m", ownerId), ("$s", origin.Key.Source), ("$u", origin.Key.Url), ("$p", origin.Priority), ("$f", origin.Update), ("$d", origin.Download),
            ("$e", origin.EdgeExtra.Write()));
        WriteReferences(db, ownerId);
        if (MangaId(db, origin.Key) is not null) MergeTitles.Attach(db, origin.Key.Source, origin.Key.Url);
    }

    public static void Detach(SqliteConnection db, long ownerId, OriginKey key)
    {
        if (db.Query("SELECT listing_id FROM merge_origin WHERE manga_id = $m AND source = $s AND url = $u", ("$m", ownerId), ("$s", key.Source), ("$u", key.Url))
            .First().LongOrNull("listing_id") is { } listingId)
            WriteListing(db, listingId, Listing(db, listingId, owner: false), db.Scalar<long>("SELECT date_added FROM manga WHERE id = $id", ("$id", listingId)));
        db.ExecuteNonQuery("UPDATE merge_origin SET role = 'detached', listing_id = NULL, original = NULL WHERE manga_id = $m AND source = $s AND url = $u",
            ("$m", ownerId), ("$s", key.Source), ("$u", key.Url));
        WriteReferences(db, ownerId);
    }

    public static void Rehome(SqliteConnection db, MergedRow row, long newOwnerId)
    {
        var shown = MergeTitles.Record(db, row.MangaId)!;
        var added = db.Scalar<long>("SELECT date_added FROM manga WHERE id = $id", ("$id", row.MangaId));
        var former = Listing(db, row.MangaId, owner: true);
        var next = Listing(db, newOwnerId, owner: false);
        db.ExecuteNonQuery("UPDATE merge_origin SET role = 'attached', original = $o, title = $t WHERE listing_id = $id",
            ("$o", MergeTitles.OriginalOf(former, owner: false).Write()), ("$t", former.Text("title")), ("$id", row.MangaId));
        db.ExecuteNonQuery("UPDATE merge_origin SET role = 'primary', original = $o, title = $t WHERE listing_id = $id",
            ("$o", MergeTitles.OriginalOf(next, owner: true).Write()), ("$t", next.Text("title")), ("$id", newOwnerId));
        WriteListing(db, row.MangaId, former.Copy().Set("favorite", false));
        MergeTitles.WriteRow(db, newOwnerId, OldShape.Overwrite(next, shown, MergeTitles.OwnerFields), added);
        MergeTitles.WriteCategories(db, newOwnerId, shown);
        db.ExecuteNonQuery("DELETE FROM merged_ref WHERE parent_id = $id", ("$id", row.MangaId));
        foreach (var table in Tables) db.ExecuteNonQuery($"UPDATE {table} SET manga_id = $n WHERE manga_id = $id", ("$n", newOwnerId), ("$id", row.MangaId));
        db.ExecuteNonQuery("UPDATE merge_alias SET manga_id = $n WHERE manga_id = $id AND state = 'merged'", ("$n", newOwnerId), ("$id", row.MangaId));
        MergeStore.MoveTrackerWork(db, row.MangaId, newOwnerId);
        db.ExecuteNonQuery("INSERT INTO merge_outbox(kind, from_id, to_id) VALUES ('id', $f, $t)", ("$f", row.MangaId), ("$t", newOwnerId));
        WriteReferences(db, newOwnerId);
    }

    public static void Dissolve(SqliteConnection db, MergedRow row)
    {
        MergeStore.JournalDissolved(db, row, Tables);
        foreach (var origin in db.Query("SELECT source, url FROM merge_origin WHERE manga_id = $id AND role IN ('attached', 'pending')", ("$id", row.MangaId)))
            Detach(db, row.MangaId, KeyOf(origin));
        db.ExecuteNonQuery("DELETE FROM merged_ref WHERE parent_id = $id", ("$id", row.MangaId));
        foreach (var table in Tables) db.ExecuteNonQuery($"DELETE FROM {table} WHERE manga_id = $id", ("$id", row.MangaId));
    }

    public static void WriteEdges(SqliteConnection db, long ownerId)
    {
        WriteReferences(db, ownerId);
        var row = MergeTitles.OfOwner(db, ownerId)!;
        var edges = OldShape.ParentRecord(Read(db, row, new Dictionary<long, long>())).Messages("mergedMangaReferences");
        db.ExecuteNonQuery("UPDATE merge_title SET wrapper = $w WHERE manga_id = $id",
            ("$w", row.Wrapper.Copy().Set("mergedMangaReferences", edges).Write()), ("$id", ownerId));
    }

    private static void WriteReferences(SqliteConnection db, long ownerId)
    {
        db.ExecuteNonQuery("DELETE FROM merged_ref WHERE parent_id = $id", ("$id", ownerId));
        db.ExecuteNonQuery("""
            INSERT INTO merged_ref(parent_id, child_source, child_url, is_info, priority)
            SELECT o.manga_id, o.source, o.url, o.source = t.info_source AND o.url = t.info_url, o.priority
            FROM merge_origin o JOIN merge_title t ON t.manga_id = o.manga_id WHERE o.manga_id = $id AND o.role IN ('attached', 'pending')
            """, ("$id", ownerId));
    }

    public static LegacyMessage Listing(SqliteConnection db, long listingId, bool owner)
    {
        var record = MergeTitles.Record(db, listingId)!;
        return MergeTitles.Original(db, listingId) is { } original ? MergeTitles.LegacyListing(record, original, owner) : record;
    }

    private static void WriteListing(SqliteConnection db, long listingId, LegacyMessage record, long? added = null)
    {
        MergeTitles.WriteRow(db, listingId, record, added);
        MergeTitles.WriteCategories(db, listingId, record);
    }

    private static LegacyMessage Header(LegacyMessage record) =>
        record.Without("chapters", "history", "tracking").Set("memo", MergeManifest.Detach(record.Bytes("memo")).Memo);

    private static long? MangaId(SqliteConnection db, OriginKey key) =>
        db.Scalar<long?>("SELECT id FROM manga WHERE source = $s AND url = $u", ("$s", key.Source), ("$u", key.Url));

    private static OriginKey KeyOf(SqliteRow row) => new(row.Long("source"), row.Text("url"));
}
