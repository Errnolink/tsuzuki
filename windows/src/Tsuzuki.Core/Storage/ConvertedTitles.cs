using Microsoft.Data.Sqlite;
using Tsuzuki.Core.Merging.Graph;
using Tsuzuki.Core.Sync;

namespace Tsuzuki.Core.Storage;

public sealed class OldMergedTitleException() : InvalidOperationException("That title belongs to an old merged title. Update merged titles first.");

internal sealed class ConvertedTitles(LibraryDatabase db, SqliteLibraryStore store)
{
    public sealed record Edited(long MangaId, List<long> Touched);

    public MergedRow? Find(SqliteConnection conn, long mangaId) => db.MergeStore ? MergeTitles.OfOwner(conn, MergeTitles.Resolve(conn, mangaId)) : null;

    public Edited Merge(SqliteConnection conn, long mangaId, long candidateId)
    {
        var record = MergeTitles.Record(conn, mangaId)!;
        var owner = OriginKey.Of(record);
        var parent = new OriginKey(OriginKey.MergedSource, owner.Url);
        LeaveOldTitles(conn, owner);
        var former = conn.Query("SELECT id, version, last_modified_at, favorite FROM manga WHERE source = $s AND url = $u", ("$s", parent.Source), ("$u", parent.Url)).FirstOrDefault();
        if (former?.Bool("favorite") == true || MergeTitles.OfParent(conn, parent) is not null)
            throw new InvalidOperationException("Another merged title already has this title's address. Open the other title and merge this one into it.");
        MergeStore.JournalMerged(conn, parent, [mangaId, candidateId]);
        var original = MergeTitles.OriginalOf(record, owner: true);
        if (!record.Flag("favorite"))
        {
            record.Set("favorite", true).Set("favoriteModifiedAt", SqliteLibraryStore.NowSec()).Set("dateAdded", SqliteLibraryStore.NowMs());
            MergeTitles.WriteRow(conn, mangaId, record);
        }
        var wrapper = OldShape.ParentRecord(new LibraryTitle
        {
            Owner = owner,
            State = MergeTitles.Pick(record, OldShape.StateFields),
            InfoOrigin = owner,
            Trackers = record.Messages("tracking"),
            Origins = [new TitleOrigin { Key = owner, Role = OriginRole.Primary, Update = true, Download = true, Header = record }],
        });
        conn.ExecuteNonQuery("""
            INSERT INTO merge_title(manga_id, parent_id, parent_url, wrapper, baseline, info_source, info_url, generation, version, last_modified_at)
            VALUES ($m, $p, $u, $w, $b, $is, $iu, $g, $v, $lm)
            """, ("$m", mangaId), ("$p", former?.Long("id") ?? mangaId), ("$u", parent.Url), ("$w", wrapper.Write()), ("$b", MergeTitles.Pick(record, MergeTitles.OwnerFields).Write()),
            ("$is", owner.Source), ("$iu", owner.Url), ("$g", MergeState.HeldGroup(conn, MergeForms.Key(parent), MergeForms.Key(owner))?.Generation ?? 0),
            ("$v", former?.Long("version") ?? 0), ("$lm", former?.Long("last_modified_at") ?? 0));
        conn.ExecuteNonQuery("DELETE FROM merge_origin WHERE source = $s AND url = $u AND role = 'detached'", ("$s", owner.Source), ("$u", owner.Url));
        conn.ExecuteNonQuery("""
            INSERT INTO merge_origin(manga_id, source, url, listing_id, role, title, follow, download, edge, original) VALUES ($m, $s, $u, $m, 'primary', $t, 1, 1, $e, $o)
            """, ("$m", mangaId), ("$s", owner.Source), ("$u", owner.Url), ("$t", record.Text("title")), ("$e", new LegacyMessage(MessageShape.Edge).Write()), ("$o", original.Write()));
        Park(conn, mangaId, owner, record);
        if (former is not null)
        {
            conn.ExecuteNonQuery("""
                INSERT OR IGNORE INTO merge_recovery(manga_id, url, payload, version, last_modified_at, seq, origin)
                SELECT $m, url, payload, version, last_modified_at, seq, origin FROM chapter WHERE manga_id = $p
                """, ("$m", mangaId), ("$p", former.Long("id")));
            conn.ExecuteNonQuery("DELETE FROM manga WHERE id = $id", ("$id", former.Long("id")));
        }
        return Attach(conn, MergeTitles.OfOwner(conn, mangaId)!, candidateId);
    }

    public long? OldTitleOf(SqliteConnection conn, long mangaId) => conn.Scalar<long?>("""
        SELECT p.id FROM manga m JOIN merged_ref r ON r.child_source = m.source AND r.child_url = m.url JOIN manga p ON p.id = r.parent_id
        WHERE m.id = $id AND p.source = $s AND p.favorite = 1 ORDER BY p.url = m.url DESC, p.id LIMIT 1
        """, ("$id", mangaId), ("$s", OriginKey.MergedSource));

    private void LeaveOldTitles(SqliteConnection conn, OriginKey key)
    {
        foreach (var old in conn.Query("""
            SELECT p.id, p.url, p.favorite FROM merged_ref r JOIN manga p ON p.id = r.parent_id WHERE r.child_source = $s AND r.child_url = $u AND p.source = $m
            """, ("$s", key.Source), ("$u", key.Url), ("$m", OriginKey.MergedSource)))
        {
            if (old.Bool("favorite")) throw new OldMergedTitleException();
            var id = old.Long("id");
            conn.ExecuteNonQuery("UPDATE manga SET payload = $p WHERE id = $id",
                ("$p", MergeTitles.Payload(MergeTitles.Record(conn, id)!.Set("mergedMangaReferences", null))), ("$id", id));
            conn.ExecuteNonQuery("DELETE FROM merged_ref WHERE parent_id = $id", ("$id", id));
            store.BumpManga(conn, id);
            Rehold(conn, new(OriginKey.MergedSource, old.Text("url")));
        }
    }

    private static void Park(SqliteConnection conn, long mangaId, OriginKey from, LegacyMessage record)
    {
        conn.ExecuteNonQuery("DELETE FROM merge_tracker_parked WHERE manga_id = $m AND source = $s AND url = $u", ("$m", mangaId), ("$s", from.Source), ("$u", from.Url));
        foreach (var tracker in record.Messages("tracking"))
            conn.ExecuteNonQuery("INSERT INTO merge_tracker_parked(manga_id, source, url, sync_id, record) VALUES ($m, $s, $u, $y, $r)",
                ("$m", mangaId), ("$s", from.Source), ("$u", from.Url), ("$y", tracker.Whole("syncId")), ("$r", tracker.Write()));
    }

    private static LegacyMessage Together(LegacyMessage owner, IEnumerable<LegacyMessage> parts)
    {
        LegacyMessage[] all = [owner, .. parts];
        var categories = all.SelectMany(record => record.Items<long>("categories")).Distinct().Order().ToList();
        return owner.Copy().Set("categories", categories)
            .Set("tracking", MergeConverter.Trackers([.. all.SelectMany(record => record.Messages("tracking").Select(tracker => new TrackerRecord(OriginKey.Of(record), tracker)))]).Active);
    }

    public Edited Attach(SqliteConnection conn, MergedRow row, long candidateId)
    {
        var record = MergeTitles.Record(conn, candidateId) ?? throw new InvalidOperationException("manga not found: " + candidateId);
        var key = OriginKey.Of(record);
        if (key.Source == OriginKey.MergedSource) throw new OldMergedTitleException();
        if (candidateId == row.MangaId) throw new InvalidOperationException("A title can't be merged with itself.");
        var title = Read(conn, row);
        if (Attached(title).Any(origin => origin.Key == key)) return new(row.MangaId, []);
        if (MergeTitles.IsHeld(conn, candidateId)) throw new InvalidOperationException("This title already belongs to another merged title.");
        LeaveOldTitles(conn, key);
        var shown = Together(MergeTitles.Record(conn, row.MangaId)!, [record]);
        MergeTitles.WriteRow(conn, row.MangaId, shown, conn.Scalar<long>("SELECT date_added FROM manga WHERE id = $id", ("$id", row.MangaId)));
        MergeTitles.WriteCategories(conn, row.MangaId, shown);
        Park(conn, row.MangaId, key, record);
        return Write(conn, row, title with
        {
            Origins = [.. title.Origins.Where(origin => origin.Key != key), new TitleOrigin { Key = key, Role = OriginRole.Attached, Update = true, Download = true }],
        }, seq =>
        {
            var local = db.GetMeta(conn, "local_device_id");
            foreach (var id in new[] { row.MangaId, candidateId })
            {
                conn.ExecuteNonQuery("UPDATE manga SET seq = $q, origin = $o WHERE id = $id AND seq = 0", ("$q", seq), ("$o", local), ("$id", id));
                conn.ExecuteNonQuery("UPDATE chapter SET seq = $q, origin = $o WHERE manga_id = $id AND seq = 0", ("$q", seq), ("$o", local), ("$id", id));
            }
            MergeState.Release(conn, MergeForms.Key(key));
        });
    }

    public Edited Detach(SqliteConnection conn, MergedRow row, OriginKey key)
    {
        var title = Read(conn, row);
        var rest = Attached(title).Where(origin => origin.Key != key).ToList();
        if (rest.Count == Attached(title).Count) throw new InvalidOperationException("That title is not part of this merge.");
        if (rest.Count < 2) throw new InvalidOperationException("A merge needs at least two titles. Unmerge it instead.");
        var owner = key != title.Owner ? title.Owner
            : (rest.FirstOrDefault(origin => origin.Role == OriginRole.Attached) ?? throw new InvalidOperationException("None of the other sources is here yet. Refresh this title first.")).Key;
        var info = key == title.InfoOrigin ? rest[0].Key : title.InfoOrigin;
        if (info != title.InfoOrigin) CopyInfo(conn, row.MangaId, info);
        return Write(conn, row, title with
        {
            Owner = owner,
            InfoOrigin = info,
            Origins = [.. title.Origins.Select(origin => origin.Key == key ? origin with { Role = OriginRole.Detached }
                : origin.Key == owner ? origin with { Role = OriginRole.Primary } : origin)],
        }, _ =>
        {
            if (ListingId(conn, key) is { } id) store.BumpManga(conn, id);
        });
    }

    public Edited SetInfo(SqliteConnection conn, MergedRow row, OriginKey key)
    {
        var title = Read(conn, row);
        if (Attached(title).All(origin => origin.Key != key)) throw new InvalidOperationException("That title is not part of this merge.");
        CopyInfo(conn, row.MangaId, key);
        return Write(conn, row, title with { InfoOrigin = key });
    }

    public Edited Reorder(SqliteConnection conn, MergedRow row, IReadOnlyList<OriginKey> order)
    {
        var title = Read(conn, row);
        var current = Attached(title).Select(origin => origin.Key).ToList();
        var ordered = order.Where(current.Contains).Distinct().ToList();
        ordered.AddRange(current.Where(key => !ordered.Contains(key)));
        return Write(conn, row, title with
        {
            Origins = [.. title.Origins.Select(origin => ordered.IndexOf(origin.Key) is var place and >= 0 ? origin with { Priority = place } : origin)],
        });
    }

    public Edited SetFollowing(SqliteConnection conn, MergedRow row, OriginKey key, bool? updates, bool? downloads)
    {
        var title = Read(conn, row);
        if (Attached(title).All(origin => origin.Key != key)) throw new InvalidOperationException("That title is not part of this merge.");
        return Write(conn, row, title with
        {
            Origins = [.. title.Origins.Select(origin => origin.Key == key
                ? origin with { Update = updates ?? origin.Update, Download = downloads ?? origin.Download } : origin)],
        });
    }

    public Edited Unmerge(SqliteConnection conn, MergedRow row)
    {
        RefuseForOldPartner(conn);
        var title = Read(conn, row);
        var categories = MergeTitles.Categories(conn, row.MangaId);
        var listings = Attached(title).Select(origin => ListingId(conn, origin.Key)).OfType<long>().ToList();
        var own = MergeTopology.Listing(conn, row.MangaId, owner: true);
        var shown = MergeTitles.Record(conn, row.MangaId)!;
        MergeTopology.Dissolve(conn, row);
        GiveBack(conn, own, shown, row.MangaId, listings.Where(id => id != row.MangaId).ToList());
        if (!MergeState.AllNew(conn)) LeaveMark(conn, row, shown);
        foreach (var id in listings)
        {
            var record = MergeTitles.Record(conn, id)!;
            if (!record.Flag("favorite"))
            {
                record.Set("favorite", true).Set("favoriteModifiedAt", SqliteLibraryStore.NowSec()).Set("dateAdded", SqliteLibraryStore.NowMs());
                MergeTitles.WriteRow(conn, id, record);
                MergeTitles.WriteCategories(conn, id, record.Set("categories", record.Items<long>("categories").Union(categories).Order().ToList()));
            }
            store.BumpManga(conn, id);
        }
        var apart = Alone(title);
        MergeState.Ensure(conn);
        MergeState.Hold(conn, new HeldTitle(MergeForms.Key(title.Owner), row.ParentText, row.Generation + 1, apart.ToTree().ToString(), apart), MergeState.HeldGroup(conn, row.ParentText, ""));
        return new(row.MangaId, listings);
    }

    private static void GiveBack(SqliteConnection conn, LegacyMessage own, LegacyMessage shown, long ownerId, IReadOnlyList<long> parts)
    {
        var records = parts.ToDictionary(id => id, id => MergeTitles.Record(conn, id)!);
        var made = Together(own, records.Values);
        var kept = OldShape.Overwrite(shown, own, OldShape.Described);
        if (own.Flag("favorite") && shown.SameField("categories", made)) kept.CopyField("categories", own);
        var trackers = new List<LegacyMessage>();
        foreach (var service in new[] { shown, made }.SelectMany(record => record.Messages("tracking")).Select(tracker => tracker.Whole("syncId")).Distinct())
        {
            List<LegacyMessage> Of(LegacyMessage record) => [.. record.Messages("tracking").Where(tracker => tracker.Whole("syncId") == service)];
            var now = Of(shown);
            var before = Of(made);
            var unchanged = now.Count == before.Count && now.Zip(before).All(pair => pair.First.SameAs(pair.Second));
            if (Of(own).Count > 0 || !records.Any(part => Of(part.Value).Count > 0))
            {
                trackers.AddRange(unchanged ? Of(own) : now);
                continue;
            }
            var (partId, part) = records.First(part => Of(part.Value).Count > 0);
            MergeStore.MoveTrackerWork(conn, ownerId, partId, service);
            if (unchanged) continue;
            part.Set("tracking", part.Messages("tracking").Where(tracker => tracker.Whole("syncId") != service).Concat(now).ToList());
            MergeTitles.WriteRow(conn, partId, part, conn.Scalar<long>("SELECT date_added FROM manga WHERE id = $id", ("$id", partId)));
        }
        kept.Set("tracking", trackers);
        var moved = own.Flag("favorite") && !own.SameField("dateAdded", kept);
        if (moved) kept.CopyField("dateAdded", own);
        MergeTitles.WriteRow(conn, ownerId, kept, moved ? null : conn.Scalar<long>("SELECT date_added FROM manga WHERE id = $id", ("$id", ownerId)));
        MergeTitles.WriteCategories(conn, ownerId, kept);
    }

    private void LeaveMark(SqliteConnection conn, MergedRow row, LegacyMessage shown)
    {
        var (version, modified, seq, origin) = store.BumpVersion(conn, row.Version, row.ModifiedAt);
        var mark = MergeTitles.LegacyParent(row, shown).Set("favorite", false).Set("favoriteModifiedAt", SqliteLibraryStore.NowSec())
            .Set("categories", null).Set("tracking", null).Set("mergedMangaReferences", null).Set("version", version).Set("lastModifiedAt", modified);
        conn.ExecuteNonQuery("""
            INSERT INTO manga(source, url, title, author, artist, description, genres, status, thumbnail_url, favorite, date_added, version, last_modified_at, seq, origin, payload, last_chapter_refresh)
            VALUES ($source, $url, $title, $author, $artist, $description, $genres, $status, $thumb, $favorite, $added, $v, $lm, $seq, $o, $payload, 0)
            """, [.. MergeTitles.Columns(mark), ("$source", OriginKey.MergedSource), ("$url", row.ParentUrl), ("$added", mark.Whole("dateAdded")),
                ("$v", version), ("$lm", modified), ("$seq", seq), ("$o", origin)]);
    }

    public void Rehold(SqliteConnection conn, OriginKey parent, OriginKey? original = null)
    {
        if (!db.MergeStore) return;
        var parentKey = MergeForms.Key(parent);
        if (MergeState.HeldGroup(conn, parentKey, original is { } key ? MergeForms.Key(key) : "") is not { } known) return;
        var title = MergeForms.ResolveLegacyGroup(conn, store.Items, parentKey) ?? Alone(known.Title);
        foreach (var origin in title.Origins.Where(origin => MergeForms.Key(origin.Key) != known.OwnerKey)) MergeState.Release(conn, MergeForms.Key(origin.Key));
        MergeState.Hold(conn, new HeldTitle(MergeForms.Key(title.Owner), parentKey, known.Generation + 1, (title with { Recovery = [] }).ToTree().ToString(), title), known);
    }

    private static LibraryTitle Alone(LibraryTitle title) => title with
    {
        InfoOrigin = title.Owner, Origins = [title.Origins.First(origin => origin.Key == title.Owner)], Wrapper = null, Recovery = [], Conflicts = [], Review = [],
    };

    private static LibraryTitle Read(SqliteConnection conn, MergedRow row) =>
        MergeTopology.Read(conn, row, conn.Query("SELECT uid FROM category").ToDictionary(category => category.Long("uid"), category => category.Long("uid")));

    private static List<TitleOrigin> Attached(LibraryTitle title) =>
        [.. title.Origins.Where(origin => origin.Role != OriginRole.Detached).OrderBy(origin => origin.Priority).ThenBy(origin => origin.Key)];

    private static long? ListingId(SqliteConnection conn, OriginKey key) =>
        conn.Scalar<long?>("SELECT id FROM manga WHERE source = $s AND url = $u", ("$s", key.Source), ("$u", key.Url));

    private static void RefuseForOldPartner(SqliteConnection conn)
    {
        if (MergeState.OldPartner(conn) is { } name)
            throw new InvalidOperationException($"{name} still has an older Tsuzuki that can't follow this change. Update it and sync once, or remove it under Devices.");
    }

    private Edited Write(SqliteConnection conn, MergedRow row, LibraryTitle title, Action<long>? then = null)
    {
        RefuseForOldPartner(conn);
        var before = Attached(title).Select(origin => ListingId(conn, origin.Key)).Append(row.MangaId);
        MergeTopology.Follow(conn, row, title, row.Generation + 1);
        var ownerId = ListingId(conn, title.Owner)!.Value;
        long written = 0;
        MergeTitles.Bump(conn, ownerId, (version, modified) =>
        {
            var next = store.BumpVersion(conn, version, modified);
            written = next.Seq;
            return next;
        });
        then?.Invoke(written);
        return new(ownerId, [.. before.OfType<long>().Append(ownerId).Distinct()]);
    }

    private static void CopyInfo(SqliteConnection conn, long ownerId, OriginKey info)
    {
        if (ListingId(conn, info) is not { } id) return;
        var from = MergeTopology.Listing(conn, id, id == ownerId);
        var shown = MergeTitles.Record(conn, ownerId)!;
        foreach (var field in OldShape.Described.Where(field => !from.IsAbsent(field))) shown.CopyField(field, from);
        if (!from.IsAbsent("customTitle")) shown.Set("title", from.Text("customTitle"));
        if (!from.IsAbsent("customThumbnailUrl")) shown.Set("thumbnailUrl", from.Text("customThumbnailUrl"));
        MergeTitles.WriteRow(conn, ownerId, shown, conn.Scalar<long>("SELECT date_added FROM manga WHERE id = $id", ("$id", ownerId)));
    }
}
