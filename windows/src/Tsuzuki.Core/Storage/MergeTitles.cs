using Microsoft.Data.Sqlite;
using Tsuzuki.Core.Merging.Graph;
using Tsuzuki.Core.Sources;

namespace Tsuzuki.Core.Storage;

internal sealed record MergedRow(long MangaId, long ParentId, string ParentUrl, LegacyMessage Wrapper, LegacyMessage Baseline,
    long Version, long ModifiedAt, long Seq, string? Origin, long Generation)
{
    public OriginKey ParentKey => new(OriginKey.MergedSource, ParentUrl);
    public string ParentText => SyncRows.MangaKey(OriginKey.MergedSource, ParentUrl);
}

internal static class MergeTitles
{
    public static readonly string[] OwnerFields = [.. OldShape.StateFields, "tracking"];
    private static readonly string[] ListingFields = ["favorite"];

    public static IReadOnlyList<MergedRow> All(SqliteConnection db) =>
        db.Query("SELECT * FROM merge_title ORDER BY manga_id").Select(Read).ToList();

    public static MergedRow? OfOwner(SqliteConnection db, long mangaId) =>
        db.Query("SELECT * FROM merge_title WHERE manga_id = $id", ("$id", mangaId)).Select(Read).FirstOrDefault();

    public static MergedRow? OfParent(SqliteConnection db, OriginKey key) => key.Source != OriginKey.MergedSource ? null :
        db.Query("SELECT * FROM merge_title WHERE parent_url = $u", ("$u", key.Url)).Select(Read).FirstOrDefault();

    private static MergedRow Read(SqliteRow row) => new(row.Long("manga_id"), row.Long("parent_id"), row.Text("parent_url"),
        Manga(row.Blob("wrapper")), Manga(row.Blob("baseline")), row.Long("version"), row.Long("last_modified_at"), row.Long("seq"), row.TextOrNull("origin"), row.Long("generation"));

    public static LegacyMessage Manga(byte[] bytes) => LegacyMessage.Read(MessageShape.Manga, bytes);

    public static LegacyMessage Record(SqliteConnection db, SqliteRow manga) =>
        Manga(manga.Blob("payload")).Set("categories", Categories(db, manga.Long("id")));

    public static LegacyMessage? Record(SqliteConnection db, long mangaId) =>
        db.Query("SELECT id, payload FROM manga WHERE id = $id", ("$id", mangaId)).Select(row => Record(db, row)).FirstOrDefault();

    public static List<long> Categories(SqliteConnection db, long mangaId) =>
        db.Query("SELECT category_uid FROM manga_category WHERE manga_id = $id ORDER BY category_uid", ("$id", mangaId))
            .Select(row => row.Long("category_uid")).ToList();

    public static LegacyMessage Pick(LegacyMessage record, IEnumerable<string> names)
    {
        var part = new LegacyMessage(MessageShape.Manga);
        foreach (var name in names) part.CopyField(name, record);
        return part;
    }

    public static LegacyMessage OriginalOf(LegacyMessage record, bool owner) => Pick(record, owner ? OwnerFields : ListingFields);

    public static LegacyMessage LegacyListing(LegacyMessage record, LegacyMessage original, bool owner) =>
        OldShape.Overwrite(record, original, owner ? OwnerFields : ListingFields);

    public static LegacyMessage LegacyParent(MergedRow title, LegacyMessage owner)
    {
        var parent = title.Wrapper.Copy();
        foreach (var field in OldShape.StateFields)
            if (!owner.SameField(field, title.Baseline)) parent.CopyField(field, owner);
        var trackers = parent.Messages("tracking").ToList();
        foreach (var service in Services(owner, title.Baseline))
        {
            var now = OfService(owner, service);
            if (Same(now, OfService(title.Baseline, service))) continue;
            Replace(trackers, service, now);
        }
        return parent.Set("tracking", trackers).Set("version", title.Version).Set("lastModifiedAt", title.ModifiedAt);
    }

    private static IEnumerable<long> Services(params LegacyMessage[] records) =>
        records.SelectMany(record => record.Messages("tracking")).Select(tracker => tracker.Whole("syncId")).Distinct().Order().ToList();

    private static List<LegacyMessage> OfService(LegacyMessage record, long service) =>
        record.Messages("tracking").Where(tracker => tracker.Whole("syncId") == service).ToList();

    private static bool Same(IReadOnlyList<LegacyMessage> left, IReadOnlyList<LegacyMessage> right) =>
        left.Count == right.Count && left.Zip(right).All(pair => pair.First.SameAs(pair.Second));

    private static void Replace(List<LegacyMessage> trackers, long service, IReadOnlyList<LegacyMessage> values)
    {
        var at = trackers.FindIndex(tracker => tracker.Whole("syncId") == service);
        trackers.RemoveAll(tracker => tracker.Whole("syncId") == service);
        trackers.InsertRange(at < 0 ? trackers.Count : at, values);
    }

    public static void WriteParent(SqliteConnection db, MergedRow title, LegacyMessage incoming, long version, long modified, long seq, string? origin)
    {
        var owner = Record(db, title.MangaId)!;
        var before = LegacyParent(title, owner);
        if (before.Whole("dateAdded") != 0) incoming.CopyField("dateAdded", before);
        foreach (var field in OldShape.StateFields)
            if (!incoming.SameField(field, before)) owner.CopyField(field, incoming);
        var trackers = owner.Messages("tracking").ToList();
        foreach (var service in Services(incoming, before))
        {
            var arrived = OfService(incoming, service);
            if (Same(arrived, OfService(before, service))) continue;
            var own = OfService(owner, service);
            Replace(trackers, service, [.. arrived.Take(1).Select(tracker => own.Aggregate(tracker, Raise))]);
        }
        owner.Set("tracking", trackers);
        if (!Same(incoming.Messages("mergedMangaReferences"), title.Wrapper.Messages("mergedMangaReferences")))
        {
            AddConflict(db, title.MangaId, new("peer:edges", title.ParentKey, title.Wrapper.FieldTree("mergedMangaReferences"), incoming.FieldTree("mergedMangaReferences")));
        }
        WriteRow(db, title.MangaId, owner);
        WriteCategories(db, title.MangaId, owner);
        db.ExecuteNonQuery("""
            UPDATE merge_title SET wrapper = $w, baseline = $b, version = $v, last_modified_at = $lm, seq = $seq, origin = $o WHERE manga_id = $id
            """, ("$w", incoming.Write()), ("$b", Pick(owner, OwnerFields).Write()), ("$v", version), ("$lm", modified), ("$seq", seq), ("$o", origin), ("$id", title.MangaId));
    }

    private static LegacyMessage Raise(LegacyMessage tracker, LegacyMessage stored)
    {
        var target = RemoteId(tracker);
        var same = target != 0 ? target == RemoteId(stored) : tracker.Text("trackingUrl").Length > 0 && tracker.Text("trackingUrl") == stored.Text("trackingUrl");
        return same && stored.Decimal("lastChapterRead") > tracker.Decimal("lastChapterRead") ? tracker.Copy().CopyField("lastChapterRead", stored) : tracker;
    }

    private static long RemoteId(LegacyMessage tracker) => tracker.Whole("mediaId") is not 0 and var id ? id : tracker.Whole("mediaIdInt");

    public static void AddConflict(SqliteConnection db, long mangaId, MergeConflict conflict) =>
        db.ExecuteNonQuery("""
            INSERT INTO merge_conflict(manga_id, field, source, url, kept, lost)
            SELECT $m, $f, $s, $u, $k, $l WHERE NOT EXISTS(
                SELECT 1 FROM merge_conflict WHERE manga_id = $m AND field = $f AND source = $s AND url = $u AND lost = $l)
            """, ("$m", mangaId), ("$f", conflict.Field), ("$s", conflict.From.Source), ("$u", conflict.From.Url),
            ("$k", conflict.Kept?.ToString()), ("$l", conflict.Lost.ToString()));

    public static void WriteRow(SqliteConnection db, long mangaId, LegacyMessage record, long? dateAdded = null) =>
        db.ExecuteNonQuery("""
            UPDATE manga SET title = $title, author = $author, artist = $artist, description = $description, genres = $genres,
                status = $status, thumbnail_url = $thumb, favorite = $favorite, date_added = $added, payload = $payload
            WHERE id = $id
            """, [.. Columns(record), ("$added", dateAdded ?? record.Whole("dateAdded")), ("$id", mangaId)]);

    public static (string, object?)[] Columns(LegacyMessage record) =>
    [
        ("$title", record.Text("title")), ("$author", Optional(record, "author")), ("$artist", Optional(record, "artist")),
        ("$description", Optional(record, "description")), ("$genres", string.Join('\u001f', record.Items<string>("genre"))),
        ("$status", record.Whole("status")), ("$thumb", Optional(record, "thumbnailUrl")), ("$favorite", record.Flag("favorite")),
        ("$payload", Payload(record)),
    ];

    private static string? Optional(LegacyMessage record, string name) => record.Has(name) ? record.Text(name) : null;

    public static byte[] Payload(LegacyMessage record) => record.Without("categories").Write();

    public static void WriteCategories(SqliteConnection db, long mangaId, LegacyMessage record)
    {
        db.ExecuteNonQuery("DELETE FROM manga_category WHERE manga_id = $id", ("$id", mangaId));
        foreach (var uid in record.Items<long>("categories"))
            db.ExecuteNonQuery("INSERT INTO manga_category(manga_id, category_uid) VALUES ($m, $c)", ("$m", mangaId), ("$c", uid));
    }

    public static LegacyMessage? Original(SqliteConnection db, long listingId) =>
        db.Query("SELECT original FROM merge_origin WHERE listing_id = $id", ("$id", listingId)).Select(row => Manga(row.Blob("original"))).FirstOrDefault();

    public static void SetOriginal(SqliteConnection db, long listingId, LegacyMessage original) =>
        db.ExecuteNonQuery("UPDATE merge_origin SET original = $o WHERE listing_id = $id", ("$o", original.Write()), ("$id", listingId));

    public static bool IsAttached(SqliteConnection db, long mangaId) =>
        db.Scalar<long>("SELECT EXISTS(SELECT 1 FROM merge_origin WHERE listing_id = $id AND role <> 'primary')", ("$id", mangaId)) != 0;

    public static bool IsHeld(SqliteConnection db, long mangaId) =>
        db.Scalar<long>("SELECT EXISTS(SELECT 1 FROM merge_origin WHERE listing_id = $id)", ("$id", mangaId)) != 0;

    public static void WriteOwnerListing(SqliteConnection db, long mangaId, LegacyMessage incoming)
    {
        var title = Pick(Record(db, mangaId)!, OwnerFields);
        SetOriginal(db, mangaId, OriginalOf(incoming, owner: true));
        db.ExecuteNonQuery("UPDATE merge_origin SET title = $t WHERE listing_id = $id", ("$t", incoming.Text("title")), ("$id", mangaId));
        db.ExecuteNonQuery("UPDATE manga SET payload = $p WHERE id = $id",
            ("$p", Payload(OldShape.Overwrite(incoming, title, OwnerFields))), ("$id", mangaId));
    }

    public static void Attach(SqliteConnection db, long source, string url)
    {
        var row = db.Query("SELECT id, listing_id, role FROM merge_origin WHERE source = $s AND url = $u", ("$s", source), ("$u", url)).FirstOrDefault();
        if (row is null || row.Text("role") is "primary" or "detached") return;
        var manga = db.Query("SELECT id, title, payload FROM manga WHERE source = $s AND url = $u", ("$s", source), ("$u", url)).First();
        var record = Manga(manga.Blob("payload"));
        db.ExecuteNonQuery("UPDATE merge_origin SET listing_id = $l, role = 'attached', title = $t, original = $o WHERE id = $id",
            ("$l", manga.Long("id")), ("$t", manga.Text("title")), ("$o", OriginalOf(record, owner: false).Write()), ("$id", row.Long("id")));
        db.ExecuteNonQuery("UPDATE manga SET favorite = 0, payload = $p WHERE id = $id",
            ("$p", record.Set("favorite", false).Write()), ("$id", manga.Long("id")));
    }

    public static bool RefreshOwner(SqliteConnection db, long mangaId, SManga manga, long now)
    {
        var row = db.Query("SELECT id, payload, date_added FROM manga WHERE id = $id", ("$id", mangaId)).First();
        var shown = Record(db, row);
        var listing = Original(db, mangaId)!;
        var before = listing.Copy();
        var shownBefore = shown.Copy();
        if (manga.Title.Length > 0) listing.Set("title", manga.Title);
        if (manga.ThumbnailUrl is not null) listing.Set("thumbnailUrl", manga.ThumbnailUrl);
        if (manga.Initialized)
        {
            if (manga.Author is not null) listing.Set("author", manga.Author);
            if (manga.Artist is not null) listing.Set("artist", manga.Artist);
            if (manga.Description is not null) listing.Set("description", manga.Description);
            if (manga.Genres.Count > 0) listing.Set("genre", manga.Genres.ToList());
            if (manga.Status != MangaStatus.Unknown) listing.Set("status", (int)manga.Status);
            shown.Set("initialized", true);
        }
        var absent = OldShape.Described.Where(field => shown.FieldTree(field).IsEmpty && !listing.FieldTree(field).IsEmpty).ToList();
        foreach (var field in absent) shown.CopyField(field, listing);
        if (absent.Count > 0)
        {
            var baseline = OldShape.Overwrite(OfOwner(db, mangaId)!.Baseline, listing, absent);
            db.ExecuteNonQuery("UPDATE merge_title SET baseline = $b WHERE manga_id = $id", ("$b", baseline.Write()), ("$id", mangaId));
        }
        if (!listing.SameAs(before))
        {
            SetOriginal(db, mangaId, listing);
            db.ExecuteNonQuery("UPDATE merge_origin SET title = $t WHERE listing_id = $id", ("$t", listing.Text("title")), ("$id", mangaId));
        }
        if (!shown.SameAs(shownBefore)) WriteRow(db, mangaId, shown, row.Long("date_added"));
        db.ExecuteNonQuery("UPDATE manga SET last_chapter_refresh = $now WHERE id = $id", ("$now", now), ("$id", mangaId));
        return !listing.SameAs(before) || !shown.SameAs(shownBefore);
    }

    public static bool Bump(SqliteConnection db, long mangaId, Func<long, long, (long Version, long ModifiedAt, long Seq, string Origin)> next, long? favouriteChangedAt = null)
    {
        if (OfOwner(db, mangaId) is not { } title) return false;
        var (version, modified, seq, origin) = next(title.Version, title.ModifiedAt);
        var wrapper = favouriteChangedAt is { } at ? title.Wrapper.Copy().Set("favoriteModifiedAt", at) : title.Wrapper;
        db.ExecuteNonQuery("UPDATE merge_title SET wrapper = $w, version = $v, last_modified_at = $lm, seq = $seq, origin = $o WHERE manga_id = $id",
            ("$w", wrapper.Write()), ("$v", version), ("$lm", modified), ("$seq", seq), ("$o", origin), ("$id", mangaId));
        return true;
    }

    public static long Resolve(SqliteConnection db, long mangaId) =>
        db.Scalar<long?>("""
            SELECT a.manga_id FROM merge_alias a WHERE a.old_id = $id AND a.state = 'merged' AND NOT EXISTS(SELECT 1 FROM manga WHERE id = $id)
            """, ("$id", mangaId)) ?? mangaId;

    public static bool HasTable(SqliteConnection db, string name) =>
        db.Scalar<long>("SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name = $n", ("$n", name)) > 0;
}
