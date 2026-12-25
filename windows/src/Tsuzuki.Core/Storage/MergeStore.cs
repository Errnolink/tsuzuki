using System.Security.Cryptography;
using System.Text;
using Google.Protobuf;
using Microsoft.Data.Sqlite;
using Tsuzuki.Core.Library;
using Tsuzuki.Core.Merging.Graph;
using Tsuzuki.Core.Sync;
using LibraryTitle = Tsuzuki.Core.Merging.Graph.LibraryTitle;

namespace Tsuzuki.Core.Storage;

public enum ConversionOutcome { Done, Refused }

public sealed record MergeResult(ConversionOutcome Outcome, long MangaId, string Reason = "")
{
    internal static MergeResult Refused(string reason, long mangaId = 0) => new(ConversionOutcome.Refused, mangaId, reason);
}

public sealed class MergeCheckFailedException(string what) : InvalidOperationException("The stored title differs from its plan: " + what + ".");

internal enum MergeStage { Claim, Owner, Listings, Origins, Trackers, References, Retire, Verify }

public sealed class MergeStore(LibraryDatabase db, SqliteLibraryStore store)
{
    private readonly SemaphoreSlim draining = new(1, 1);

    internal Action<MergeStage>? AfterStage { get; init; }

    private sealed record Group(OriginKey Parent, long ParentId, LibraryTitle Title, IReadOnlyDictionary<OriginKey, SqliteRow> Rows, long Generation);

    private sealed class RefusedException(string reason) : Exception(reason);

    public Task<IReadOnlyList<long>> CandidatesAsync(CancellationToken ct = default) =>
        !db.MergeStore ? Task.FromResult<IReadOnlyList<long>>([]) :
        db.ReadAsync(conn => (IReadOnlyList<long>)conn.Query("SELECT id FROM manga WHERE source = $s ORDER BY url", ("$s", OriginKey.MergedSource))
            .Select(row => row.Long("id")).ToList(), ct);

    internal IDisposable BeginBatch() => store.BeginBatch();

    public Task<IReadOnlyList<long>> OldTitlesAsync(CancellationToken ct = default) =>
        !db.MergeStore ? Task.FromResult<IReadOnlyList<long>>([]) :
        db.ReadAsync(conn => (IReadOnlyList<long>)conn.Query("""
            SELECT p.id FROM manga p WHERE p.source = $s AND EXISTS(
                SELECT 1 FROM merged_ref r LEFT JOIN manga c ON c.source = r.child_source AND c.url = r.child_url
                WHERE r.parent_id = p.id AND r.child_source <> $s AND (p.favorite = 1 OR c.favorite = 1))
            ORDER BY p.url
            """, ("$s", OriginKey.MergedSource)).Select(row => row.Long("id")).ToList(), ct);

    public Task<long> TitleLeftByAsync(long mangaId, CancellationToken ct = default) => !db.MergeStore ? Task.FromResult(mangaId) :
        db.ReadAsync(conn => MergeTitles.OfOwner(conn, mangaId) is not null ? mangaId : conn.Scalar<long?>("""
            SELECT o.manga_id FROM merge_origin o JOIN manga m ON m.source = o.source AND m.url = o.url WHERE m.id = $id AND o.role = 'detached'
            """, ("$id", mangaId)) ?? mangaId, ct);

    public Task<Tsuzuki.Core.Library.LibraryTitle?> OwnListingAsync(long mangaId, CancellationToken ct = default) =>
        !db.MergeStore ? Task.FromResult<Tsuzuki.Core.Library.LibraryTitle?>(null) : db.ReadAsync(conn =>
        {
            if (MergeTitles.OfOwner(conn, mangaId) is null) return null;
            var listing = MergeTopology.Listing(conn, mangaId, owner: true);
            var cover = listing.Text("thumbnailUrl");
            return new Tsuzuki.Core.Library.LibraryTitle(mangaId, listing.Whole("source"), listing.Text("title"), cover.Length > 0 ? cover : null);
        }, ct);

    public Task<MergeResult> ConvertAsync(long parentId, VerifiedBackup? backup) => RunAsync(parentId, backup, conn =>
    {
        var group = Plan(conn, parentId, backup!);
        return Convert(conn, group, backup!);
    });

    public Task<MergeResult> RevertAsync(long mangaId, VerifiedBackup? backup) => RunAsync(mangaId, backup, conn =>
    {
        var title = MergeTitles.OfOwner(conn, mangaId) ?? throw new RefusedException("notMerged");
        return Revert(conn, title, backup!);
    });

    private async Task<MergeResult> RunAsync(long before, VerifiedBackup? backup, Func<SqliteConnection, long> work)
    {
        if (!db.MergeStore) return MergeResult.Refused("off");
        if (backup is null) return MergeResult.Refused("backup");
        try
        {
            var mangaId = await db.WriteAsync(conn =>
            {
                var id = work(conn);
                db.RenderCache.Invalidate();
                return id;
            }, after => store.RaiseSourceChanged(before, after)).ConfigureAwait(false);
            return new MergeResult(ConversionOutcome.Done, mangaId);
        }
        catch (RefusedException refused)
        {
            return MergeResult.Refused(refused.Message);
        }
    }

    public async Task<int> DrainAsync(Func<long, long, Task> move, Func<long, Task>? forget = null)
    {
        if (!db.MergeStore) return 0;
        await draining.WaitAsync().ConfigureAwait(false);
        try
        {
            return await DrainOpenAsync(move, forget).ConfigureAwait(false);
        }
        finally
        {
            draining.Release();
        }
    }

    private async Task<int> DrainOpenAsync(Func<long, long, Task> move, Func<long, Task>? forget)
    {
        var jobs = await db.ReadAsync(conn => conn.Query("SELECT id, from_id, to_id, done FROM merge_outbox WHERE done < 2 ORDER BY id")).ConfigureAwait(false);
        foreach (var job in jobs)
        {
            if (job.Long("done") == 0)
            {
                await move(job.Long("from_id"), job.Long("to_id")).ConfigureAwait(false);
                await MarkAsync(job.Long("id"), 1).ConfigureAwait(false);
            }
            if (forget is not null) await forget(job.Long("from_id")).ConfigureAwait(false);
            await MarkAsync(job.Long("id"), 2).ConfigureAwait(false);
        }
        return jobs.Count;
    }

    private Task MarkAsync(long job, int done) =>
        db.WriteAsync(conn => conn.ExecuteNonQuery("UPDATE merge_outbox SET done = $d WHERE id = $id", ("$d", done), ("$id", job)));

    private Group Plan(SqliteConnection conn, long parentId, VerifiedBackup backup)
    {
        var parentRow = conn.Query("SELECT source, url FROM manga WHERE id = $id", ("$id", parentId)).FirstOrDefault() ?? throw new RefusedException("noParent");
        var parent = new OriginKey(parentRow.Long("source"), parentRow.Text("url"));
        if (parent.Source != OriginKey.MergedSource) throw new RefusedException("noParent");
        try
        {
            var rows = Component(conn, parent);
            var records = rows.ToDictionary(row => MergeForms.Key(row.Key), row => WithChapters(conn, row.Value));
            if (MergeState.HeldGroup(conn, MergeForms.Key(parent), "") is { Title.NeedsParent: true } claimed) MergeForms.Carry(records, claimed with { Title = ByUid(conn, claimed.Title) });
            var chosen = conn.Query("SELECT m.source, m.url FROM merge_alias a JOIN manga m ON m.id = a.manga_id WHERE a.source = $s AND a.url = $u AND a.state = 'owner'",
                ("$s", parent.Source), ("$u", parent.Url)).ToDictionary(_ => parent, row => new OriginKey(row.Long("source"), row.Text("url")));
            var graph = MergeConverter.Convert(new LegacyMessage(MessageShape.Backup).Set("backupManga", records.Values.ToList()), chosen);
            if (graph.Quarantine.Count > 0) throw new RefusedException("quarantine:" + graph.Quarantine[0].Reason);
            if (graph.Titles.SingleOrDefault(title => title.Wrapper?.Key == parent) is not { } title) throw new RefusedException(graph.Retired.Count > 0 ? "retired" : "notOneTitle");
            if (title.Review.Count > 0) throw new RefusedException("review:" + string.Join(',', title.Review));
            if (title.Origins[0].Header is null) throw new RefusedException("ownerMissing");
            var held = title.Origins.Where(origin => rows.ContainsKey(origin.Key)).ToDictionary(origin => origin.Key, origin => rows[origin.Key]);
            if (held.Values.Any(row => MergeTitles.IsHeld(conn, row.Long("id")))
                || title.Origins.Any(origin => conn.Scalar<long>("SELECT EXISTS(SELECT 1 FROM merge_origin WHERE source = $s AND url = $u AND role <> 'detached')", ("$s", origin.Key.Source), ("$u", origin.Key.Url)) != 0))
                throw new RefusedException("quarantine:sharedPart");
            held[parent] = rows[parent];
            CheckBackup(conn, held.Keys, backup);
            var known = MergeState.HeldGroup(conn, MergeForms.Key(parent), MergeForms.Key(title.Owner));
            return new Group(parent, parentId, title, held, known is null ? 1 : known.Title.NeedsParent ? Math.Max(1, known.Generation) : known.Generation + 1);
        }
        catch (InvalidDataException)
        {
            throw new RefusedException("unreadable");
        }
    }

    private static LibraryTitle ByUid(SqliteConnection conn, LibraryTitle title)
    {
        var uids = conn.Query("SELECT uid, sort FROM category WHERE deleted = 0").GroupBy(row => row.Long("sort")).ToDictionary(same => same.Key, same => same.First().Long("uid"));
        return title with
        {
            Origins = [.. title.Origins.Select(origin => origin.Header is { } header ? origin with
            {
                Header = header.Copy().Set("categories", header.Items<long>("categories").Where(uids.ContainsKey).Select(order => uids[order]).Order().ToList()),
            } : origin)],
        };
    }

    private static Dictionary<OriginKey, SqliteRow> Component(SqliteConnection conn, OriginKey start)
    {
        var rows = new Dictionary<OriginKey, SqliteRow>();
        var open = new Queue<OriginKey>([start]);
        while (open.TryDequeue(out var key))
        {
            if (rows.ContainsKey(key) || Row(conn, key) is not { } row) continue;
            rows[key] = row;
            if (key.Source == OriginKey.MergedSource)
            {
                foreach (var edge in MergeTitles.Manga(row.Blob("payload")).Messages("mergedMangaReferences")) open.Enqueue(OriginKey.OfEdge(edge));
            }
            foreach (var parent in conn.Query("SELECT m.source, m.url FROM merged_ref r JOIN manga m ON m.id = r.parent_id WHERE r.child_source = $s AND r.child_url = $u AND m.source = $merged",
                ("$s", key.Source), ("$u", key.Url), ("$merged", OriginKey.MergedSource)))
                open.Enqueue(new(parent.Long("source"), parent.Text("url")));
        }
        return rows;
    }

    private static SqliteRow? Row(SqliteConnection conn, OriginKey key) =>
        conn.Query("SELECT * FROM manga WHERE source = $s AND url = $u", ("$s", key.Source), ("$u", key.Url)).FirstOrDefault();

    private static LegacyMessage WithChapters(SqliteConnection conn, SqliteRow row) => MergeTitles.Record(conn, row)
        .Set("chapters", conn.Query("SELECT payload FROM chapter WHERE manga_id = $id ORDER BY url", ("$id", row.Long("id")))
            .Select(chapter => LegacyMessage.Read(MessageShape.Chapter, chapter.Blob("payload"))).ToList());

    private void CheckBackup(SqliteConnection conn, IEnumerable<OriginKey> keys, VerifiedBackup backup)
    {
        if (!backup.Holds(Rendered(conn, keys))) throw new RefusedException("backup");
    }

    private IReadOnlyList<LegacyMessage> Rendered(SqliteConnection conn, IEnumerable<OriginKey> keys)
    {
        var names = keys.Select(key => SyncRows.MangaKey(key.Source, key.Url)).ToList();
        var items = store.Items.LoadMangaItems(conn, names);
        items.AddRange(store.Items.LoadChapterItems(conn, names));
        items.AddRange(store.Items.LoadAllCategories(conn));
        return LegacyMessage.Read(MessageShape.Backup, SyncRows.Render(items).ToByteArray()).Messages("backupManga");
    }

    private long Convert(SqliteConnection conn, Group group, VerifiedBackup backup)
    {
        var title = group.Title;
        var parentRow = group.Rows[group.Parent];
        var ownerRow = group.Rows[title.Owner];
        var ownerId = ownerRow.Long("id");
        var ids = group.Rows.Values.Select(row => row.Long("id")).ToList();
        var before = Rendered(conn, group.Rows.Keys);
        var chaptersBefore = Chapters(conn, ids);
        var journal = Journal(conn, group.Parent, ownerId, "converted", backup, Snapshot(conn, group.Rows.Values), title.ToTree().ToString(), Digest(before, chaptersBefore));
        Reached(conn, journal, MergeStage.Claim);

        var ownerRecord = MergeTitles.Record(conn, ownerRow);
        var shown = OldShape.Overwrite(ownerRecord, title.State, OldShape.StateFields).Set("tracking", title.Trackers);
        var wrapper = MergeTitles.Record(conn, parentRow);
        var added = wrapper.Whole("dateAdded") == shown.Whole("dateAdded") && parentRow.Long("date_added") != 0 ? parentRow.Long("date_added") : shown.Whole("dateAdded");
        MergeTitles.WriteRow(conn, ownerId, shown, added);
        MergeTitles.WriteCategories(conn, ownerId, shown);
        Reached(conn, journal, MergeStage.Owner);

        foreach (var origin in title.Origins.Skip(1))
        {
            if (!group.Rows.TryGetValue(origin.Key, out var row)) continue;
            conn.ExecuteNonQuery("UPDATE manga SET favorite = 0, payload = $p WHERE id = $id",
                ("$p", MergeTitles.Payload(MergeTitles.Record(conn, row).Set("favorite", false))), ("$id", row.Long("id")));
        }
        Reached(conn, journal, MergeStage.Listings);

        conn.ExecuteNonQuery("""
            INSERT INTO merge_title(manga_id, parent_id, parent_url, wrapper, baseline, info_source, info_url, sort_mode, generation, version, last_modified_at, seq, origin)
            VALUES ($m, $p, $u, $w, $b, $is, $iu, $sm, $g, $v, $lm, $seq, $o)
            """, ("$m", ownerId), ("$p", group.ParentId), ("$u", group.Parent.Url), ("$w", wrapper.Write()),
            ("$b", MergeTitles.Pick(shown, MergeTitles.OwnerFields).Write()), ("$is", title.InfoOrigin.Source), ("$iu", title.InfoOrigin.Url), ("$sm", title.SortMode), ("$g", group.Generation),
            ("$v", parentRow.Long("version")), ("$lm", parentRow.Long("last_modified_at")), ("$seq", parentRow.Long("seq")), ("$o", parentRow.TextOrNull("origin")));
        foreach (var origin in title.Origins) WriteOrigin(conn, ownerId, origin, title, group.Rows.GetValueOrDefault(origin.Key));
        foreach (var conflict in title.Conflicts) MergeTitles.AddConflict(conn, ownerId, conflict);
        Reached(conn, journal, MergeStage.Origins);

        foreach (var tracker in title.TrackerRecords)
        {
            conn.ExecuteNonQuery("INSERT INTO merge_tracker_parked(manga_id, source, url, sync_id, record) VALUES ($m, $s, $u, $y, $r)",
                ("$m", ownerId), ("$s", tracker.From.Source), ("$u", tracker.From.Url), ("$y", tracker.Record.Whole("syncId")), ("$r", tracker.Record.Write()));
        }
        Reached(conn, journal, MergeStage.Trackers);

        MoveTrackerWork(conn, group.ParentId, ownerId);
        Reached(conn, journal, MergeStage.References);

        conn.ExecuteNonQuery("DELETE FROM manga WHERE id = $id", ("$id", group.ParentId));
        Alias(conn, group.Parent, ownerId, group.ParentId, "merged");
        conn.ExecuteNonQuery("INSERT INTO merge_outbox(kind, from_id, to_id) VALUES ('id', $f, $t)", ("$f", group.ParentId), ("$t", ownerId));
        Reached(conn, journal, MergeStage.Retire);

        var after = Rendered(conn, group.Rows.Keys);
        var chaptersAfter = Chapters(conn, ids);
        Check(SameRecords(before, after), "the records in the old form");
        Check(chaptersBefore.SequenceEqual(chaptersAfter), "the chapters");
        CheckStored(conn, ownerId, group);
        conn.ExecuteNonQuery("UPDATE merge_journal SET after = $a WHERE id = $id", ("$a", Digest(after, chaptersAfter)), ("$id", journal));
        Reached(conn, journal, MergeStage.Verify);
        return ownerId;
    }

    private static void WriteOrigin(SqliteConnection conn, long ownerId, TitleOrigin origin, LibraryTitle title, SqliteRow? row)
    {
        var owner = origin.Key == title.Owner;
        conn.ExecuteNonQuery("DELETE FROM merge_origin WHERE source = $s AND url = $u AND role = 'detached'", ("$s", origin.Key.Source), ("$u", origin.Key.Url));
        conn.ExecuteNonQuery("""
            INSERT INTO merge_origin(manga_id, source, url, listing_id, role, title, priority, follow, download, edge, original)
            VALUES ($m, $s, $u, $l, $r, $t, $p, $f, $d, $e, $o)
            """, ("$m", ownerId), ("$s", origin.Key.Source), ("$u", origin.Key.Url), ("$l", row?.Long("id")), ("$r", RoleName(origin.Role)),
            ("$t", row?.Text("title")), ("$p", origin.Priority), ("$f", origin.Update), ("$d", origin.Download), ("$e", origin.EdgeExtra.Write()),
            ("$o", row is null ? null : MergeTitles.OriginalOf(MergeTitles.Manga(row.Blob("payload")).Set("categories", Uids(row)), owner).Write()));
        if (!owner)
        {
            conn.ExecuteNonQuery("INSERT INTO merged_ref(parent_id, child_source, child_url, is_info, priority) VALUES ($m, $s, $u, $i, $p)",
                ("$m", ownerId), ("$s", origin.Key.Source), ("$u", origin.Key.Url), ("$i", origin.Key == title.InfoOrigin), ("$p", origin.Priority));
        }
    }

    private static string RoleName(OriginRole role) => role.ToString().ToLowerInvariant();

    private static List<long> Uids(SqliteRow row) => (List<long>)row["uids"]!;

    private static void CheckStored(SqliteConnection conn, long ownerId, Group group)
    {
        var title = group.Title;
        var shown = MergeTitles.Record(conn, ownerId)!;
        Check(OldShape.StateFields.All(field => shown.SameField(field, title.State)), "the title");
        Check(shown.Messages("tracking").Count == title.Trackers.Count && shown.Messages("tracking").Zip(title.Trackers).All(pair => pair.First.SameAs(pair.Second)), "the trackers");
        var row = conn.Query("SELECT title, favorite FROM manga WHERE id = $id", ("$id", ownerId)).First();
        Check(row.Text("title") == title.State.Text("title") && row.Bool("favorite") == title.State.Flag("favorite"), "the library entry");
        var origins = conn.Query("SELECT * FROM merge_origin WHERE manga_id = $id ORDER BY id", ("$id", ownerId));
        Check(origins.Count == title.Origins.Count && origins.Zip(title.Origins).All(pair =>
            pair.First.Long("source") == pair.Second.Key.Source && pair.First.Text("url") == pair.Second.Key.Url
            && pair.First.Text("role") == RoleName(pair.Second.Role) && pair.First.Long("priority") == pair.Second.Priority
            && pair.First.Bool("follow") == pair.Second.Update && pair.First.Bool("download") == pair.Second.Download
            && LegacyMessage.Read(MessageShape.Edge, pair.First.Blob("edge")).SameAs(pair.Second.EdgeExtra)
            && pair.First.LongOrNull("listing_id") == group.Rows.GetValueOrDefault(pair.Second.Key)?.Long("id")), "the listings");
        Check(conn.Scalar<long>("SELECT COUNT(*) FROM merge_tracker_parked WHERE manga_id = $id", ("$id", ownerId)) == title.TrackerRecords.Count, "the kept trackers");
        Check(conn.Scalar<long>("SELECT COUNT(*) FROM merge_conflict WHERE manga_id = $id", ("$id", ownerId)) == title.Conflicts.Count, "the kept values");
        Check(Row(conn, group.Parent) is null, "the old title");
    }

    private long Revert(SqliteConnection conn, MergedRow title, VerifiedBackup backup)
    {
        var origins = conn.Query("SELECT source, url, listing_id FROM merge_origin WHERE manga_id = $id AND listing_id IS NOT NULL ORDER BY id", ("$id", title.MangaId));
        var keys = origins.Select(row => new OriginKey(row.Long("source"), row.Text("url"))).Append(title.ParentKey).ToList();
        if (Row(conn, title.ParentKey) is not null) throw new RefusedException("parentTaken");
        CheckBackup(conn, keys, backup);
        var ids = origins.Select(row => row.Long("listing_id")).ToList();
        var before = Rendered(conn, keys);
        var chaptersBefore = Chapters(conn, ids);
        var old = JsonTree.Parse(conn.Scalar<string>("SELECT legacy FROM merge_journal WHERE parent_url = $u AND direction IN ('converted', 'merged') ORDER BY id DESC LIMIT 1", ("$u", title.ParentUrl))!);
        var listings = origins.Select(row => conn.Query("SELECT * FROM manga WHERE id = $id", ("$id", row.Long("listing_id"))).First()).ToList();
        var journal = Journal(conn, title.ParentKey, title.MangaId, "reverted", backup, Snapshot(conn, listings), "", Digest(before, chaptersBefore));
        Reached(conn, journal, MergeStage.Claim);

        var shown = MergeTitles.Record(conn, title.MangaId)!;
        var parent = MergeTitles.LegacyParent(title, shown);
        var listing = MergeTitles.LegacyListing(shown, MergeTitles.Original(conn, title.MangaId)!, owner: true);
        MergeTitles.WriteRow(conn, title.MangaId, listing, DateAdded(old, title.MangaId, listing));
        MergeTitles.WriteCategories(conn, title.MangaId, listing);
        Reached(conn, journal, MergeStage.Owner);

        foreach (var id in ids.Where(id => id != title.MangaId))
        {
            var record = MergeTitles.LegacyListing(MergeTitles.Record(conn, id)!, MergeTitles.Original(conn, id)!, owner: false);
            conn.ExecuteNonQuery("UPDATE manga SET favorite = $f, payload = $p WHERE id = $id",
                ("$f", record.Flag("favorite")), ("$p", MergeTitles.Payload(record)), ("$id", id));
        }
        Reached(conn, journal, MergeStage.Listings);

        var free = conn.Scalar<long>("SELECT COUNT(*) FROM manga WHERE id = $id", ("$id", title.ParentId)) == 0;
        conn.ExecuteNonQuery("""
            INSERT INTO manga(id, source, url, title, author, artist, description, genres, status, thumbnail_url, favorite, date_added,
                version, last_modified_at, seq, origin, payload, last_chapter_refresh)
            VALUES ($id, $source, $url, $title, $author, $artist, $description, $genres, $status, $thumb, $favorite, $added, $v, $lm, $seq, $o, $payload, $lr)
            """, [.. MergeTitles.Columns(parent), ("$id", free ? title.ParentId : null), ("$source", OriginKey.MergedSource), ("$url", title.ParentUrl),
                ("$added", DateAdded(old, title.ParentId, parent)), ("$v", title.Version), ("$lm", title.ModifiedAt), ("$seq", title.Seq), ("$o", title.Origin),
                ("$lr", OldRow(old, title.ParentId)?["last_chapter_refresh"]?.AsLong() ?? 0)]);
        var parentId = Row(conn, title.ParentKey)!.Long("id");
        MergeTitles.WriteCategories(conn, parentId, parent);
        conn.ExecuteNonQuery("DELETE FROM merged_ref WHERE parent_id = $id", ("$id", title.MangaId));
        foreach (var edge in parent.Messages("mergedMangaReferences"))
        {
            conn.ExecuteNonQuery("""
                INSERT OR IGNORE INTO merged_ref(parent_id, child_source, child_url, is_info, priority) VALUES ($m, $s, $u, $i, $p)
                """, ("$m", parentId), ("$s", edge.Whole("mangaSourceId")), ("$u", edge.Text("mangaUrl")), ("$i", edge.Flag("isInfoManga")), ("$p", edge.Whole("chapterPriority")));
        }
        foreach (var chapter in conn.Query("SELECT * FROM merge_recovery WHERE manga_id = $id", ("$id", title.MangaId))) RestoreChapter(conn, parentId, chapter);
        Reached(conn, journal, MergeStage.Origins);

        if (title.Generation > 1 || MergeState.HeldGroup(conn, title.ParentText, "") is not null) MergeState.HoldConverted(conn, title);
        conn.ExecuteNonQuery("DELETE FROM merge_title WHERE manga_id = $id", ("$id", title.MangaId));
        foreach (var table in new[] { "merge_origin", "merge_tracker_parked", "merge_conflict", "merge_recovery" })
            conn.ExecuteNonQuery($"DELETE FROM {table} WHERE manga_id = $id", ("$id", title.MangaId));
        Reached(conn, journal, MergeStage.Trackers);

        MoveTrackerWork(conn, title.MangaId, parentId);
        RestoreTrackerWork(conn, old, title.MangaId, parentId, title.ParentId);
        Reached(conn, journal, MergeStage.References);

        Alias(conn, title.ParentKey, title.MangaId, null, "owner");
        conn.ExecuteNonQuery("INSERT INTO merge_outbox(kind, from_id, to_id) VALUES ('id', $f, $t)", ("$f", title.MangaId), ("$t", parentId));
        Reached(conn, journal, MergeStage.Retire);

        var after = Rendered(conn, keys);
        var chaptersAfter = Chapters(conn, ids);
        Check(SameRecords(before, after), "the records in the old form");
        Check(chaptersBefore.SequenceEqual(chaptersAfter), "the chapters");
        conn.ExecuteNonQuery("UPDATE merge_journal SET after = $a WHERE id = $id", ("$a", Digest(after, chaptersAfter)), ("$id", journal));
        Reached(conn, journal, MergeStage.Verify);
        return parentId;
    }

    private static void RestoreChapter(SqliteConnection conn, long parentId, SqliteRow row)
    {
        var chapter = LegacyMessage.Read(MessageShape.Chapter, row.Blob("payload"));
        conn.ExecuteNonQuery("""
            INSERT INTO chapter(manga_id, url, name, scanlator, chapter_number, source_order, date_upload, date_fetch, read, bookmark,
                last_page_read, version, last_modified_at, seq, origin, payload)
            VALUES ($m, $u, $n, $sc, $num, $ord, $up, $fe, $r, $b, $lp, $v, $lm, $seq, $o, $p)
            """, ("$m", parentId), ("$u", row.Text("url")), ("$n", chapter.Text("name")), ("$sc", chapter.Has("scanlator") ? chapter.Text("scanlator") : null),
            ("$num", (double)chapter.Decimal("chapterNumber")), ("$ord", chapter.Whole("sourceOrder")), ("$up", chapter.Whole("dateUpload")), ("$fe", chapter.Whole("dateFetch")),
            ("$r", chapter.Flag("read")), ("$b", chapter.Flag("bookmark")), ("$lp", chapter.Whole("lastPageRead")), ("$v", row.Long("version")),
            ("$lm", row.Long("last_modified_at")), ("$seq", row.Long("seq")), ("$o", row.TextOrNull("origin")), ("$p", row.Blob("payload")));
    }

    private static JsonTree? OldRow(JsonTree old, long mangaId) => old["manga"]!.AsList().FirstOrDefault(row => row["id"]!.AsLong() == mangaId);

    private static long DateAdded(JsonTree old, long mangaId, LegacyMessage record)
    {
        if (OldRow(old, mangaId) is not { } row) return record.Whole("dateAdded");
        var then = MergeTitles.Manga(System.Convert.FromBase64String(row["payload"]!.AsText())).Whole("dateAdded");
        return then == record.Whole("dateAdded") ? row["date_added"]!.AsLong() : record.Whole("dateAdded");
    }

    internal static void MoveTrackerWork(SqliteConnection conn, long from, long to)
    {
        if (MergeTitles.HasTable(conn, "track_queue"))
        {
            conn.ExecuteNonQuery("""
                UPDATE track_queue SET by_hand = by_hand | (SELECT other.by_hand FROM track_queue other WHERE other.manga_id = $t AND other.sync_id = track_queue.sync_id)
                WHERE manga_id = $f AND sync_id IN (SELECT sync_id FROM track_queue WHERE manga_id = $t)
                """, ("$f", from), ("$t", to));
            conn.ExecuteNonQuery("UPDATE OR REPLACE track_queue SET manga_id = $t WHERE manga_id = $f", ("$f", from), ("$t", to));
        }
        foreach (var table in new[] { "track_unlinked", "track_removed" })
            conn.ExecuteNonQuery($"UPDATE OR REPLACE {table} SET manga_id = $t WHERE manga_id = $f", ("$f", from), ("$t", to));
    }

    internal static void MoveTrackerWork(SqliteConnection conn, long from, long to, long service)
    {
        foreach (var table in TrackerTables(conn))
            conn.ExecuteNonQuery($"UPDATE OR REPLACE {table} SET manga_id = $t WHERE manga_id = $f AND sync_id = $s", ("$f", from), ("$t", to), ("$s", service));
    }

    private static void RestoreTrackerWork(SqliteConnection conn, JsonTree old, long ownerId, long parentId, long oldParentId)
    {
        foreach (var table in TrackerTables(conn))
        {
            var ofParent = old[table]?.AsList().Where(row => row["manga_id"]!.AsLong() == oldParentId).Select(Named).ToHashSet() ?? [];
            foreach (var row in old[table]?.AsList().Where(row => row["manga_id"]!.AsLong() == ownerId) ?? [])
            {
                if (!ofParent.Contains(Named(row)))
                {
                    var column = table == "track_removed" ? "remote_id" : table == "track_queue" ? "revision" : "sync_id";
                    conn.ExecuteNonQuery($"DELETE FROM {table} WHERE manga_id = $m AND sync_id = $s AND {column} = $c",
                        ("$m", parentId), ("$s", row["sync_id"]!.AsLong()), ("$c", row[column]!.AsLong()));
                }
                var names = row.Entries.Select(entry => entry.Key).ToList();
                conn.ExecuteNonQuery($"INSERT OR IGNORE INTO {table}({string.Join(", ", names)}) VALUES ({string.Join(", ", names.Select(name => "$" + name))})",
                    row.Entries.Select(entry => ("$" + entry.Key, Value(entry.Value))).ToArray());
            }
        }
    }

    private static (long, long) Named(JsonTree row) => (row["sync_id"]!.AsLong(), row["remote_id"]?.AsLong() ?? 0);

    private static object? Value(JsonTree tree) => tree.Kind switch
    {
        JsonKind.Null => null,
        JsonKind.Number => tree.AsLong(),
        _ => tree.AsText(),
    };

    private static IEnumerable<string> TrackerTables(SqliteConnection conn) =>
        MergeTitles.HasTable(conn, "track_queue") ? ["track_unlinked", "track_removed", "track_queue"] : ["track_unlinked", "track_removed"];

    private static void Alias(SqliteConnection conn, OriginKey parent, long ownerId, long? oldId, string state) =>
        conn.ExecuteNonQuery("""
            INSERT INTO merge_alias(source, url, manga_id, old_id, state) VALUES ($s, $u, $m, $o, $st)
            ON CONFLICT(source, url) DO UPDATE SET manga_id = $m, old_id = $o, state = $st
            """, ("$s", parent.Source), ("$u", parent.Url), ("$m", ownerId), ("$o", oldId), ("$st", state));

    internal static void JournalMerged(SqliteConnection conn, OriginKey parent, IReadOnlyList<long> ids)
    {
        var rows = ids.Select(id => conn.Query("SELECT * FROM manga WHERE id = $id", ("$id", id)).First()).ToList();
        JournalPlain(conn, parent.Url, ids[0], "merged", Snapshot(conn, rows));
    }

    internal static void JournalDissolved(SqliteConnection conn, MergedRow title, IEnumerable<string> tables)
    {
        var tree = JsonTree.Map();
        foreach (var table in tables)
            tree.Put(table, JsonTree.List(conn.Query($"SELECT * FROM {table} WHERE manga_id = $id ORDER BY rowid", ("$id", title.MangaId)).Select(Tree)));
        JournalPlain(conn, title.ParentUrl, title.MangaId, "dissolved", tree);
    }

    private static void JournalPlain(SqliteConnection conn, string parentUrl, long mangaId, string direction, JsonTree legacy) => conn.ExecuteNonQuery("""
        INSERT INTO merge_journal(parent_url, manga_id, direction, stage, plan_version, backup, backup_digest, legacy, title, before, after, at)
        VALUES ($u, $m, $d, 0, $v, '', '', $l, '', '', '', $at)
        """, ("$u", parentUrl), ("$m", mangaId), ("$d", direction), ("$v", MergeStoreSwitch.PlanVersion), ("$l", legacy.ToString()), ("$at", SqliteLibraryStore.NowMs()));

    private static JsonTree Snapshot(SqliteConnection conn, IEnumerable<SqliteRow> rows)
    {
        var tree = JsonTree.Map();
        var ids = rows.Select(row => row.Long("id")).ToList();
        foreach (var row in rows) row["uids"] = MergeTitles.Categories(conn, row.Long("id"));
        foreach (var (table, column) in new[] { ("manga", "id"), ("manga_category", "manga_id"), ("merged_ref", "parent_id") }.Concat(TrackerTables(conn).Select(table => (table, "manga_id"))))
        {
            tree.Put(table, JsonTree.List(ids.SelectMany(id => conn.Query($"SELECT * FROM {table} WHERE {column} = $id ORDER BY rowid", ("$id", id))).Select(Tree)));
        }
        return tree;
    }

    private static JsonTree Tree(SqliteRow row)
    {
        var tree = JsonTree.Map();
        foreach (var name in row.Names)
        {
            tree.Put(name, row[name] switch
            {
                null => JsonTree.Null,
                long number => JsonTree.Of(number),
                byte[] bytes => JsonTree.Of(System.Convert.ToBase64String(bytes)),
                var value => JsonTree.Of((string)value),
            });
        }
        return tree;
    }

    private static List<string> Chapters(SqliteConnection conn, IReadOnlyList<long> mangaIds) => mangaIds.SelectMany(id => conn.Query("""
        SELECT id, manga_id, url, read, bookmark, last_page_read, last_read_at, page_count, version, seq FROM chapter WHERE manga_id = $id ORDER BY id
        """, ("$id", id))).Select(row => string.Join('|', row.Names.Select(name => row[name]))).ToList();

    private static bool SameRecords(IReadOnlyList<LegacyMessage> left, IReadOnlyList<LegacyMessage> right) =>
        left.Count == right.Count && left.Zip(right).All(pair => pair.First.SameAs(pair.Second));

    private static string Digest(IReadOnlyList<LegacyMessage> records, IReadOnlyList<string> chapters)
    {
        using var hash = IncrementalHash.CreateHash(HashAlgorithmName.SHA256);
        foreach (var record in records) hash.AppendData(record.Write());
        foreach (var chapter in chapters) hash.AppendData(Encoding.UTF8.GetBytes(chapter + "\n"));
        return System.Convert.ToHexString(hash.GetHashAndReset());
    }

    private static long Journal(SqliteConnection conn, OriginKey parent, long ownerId, string direction, VerifiedBackup backup, JsonTree legacy, string title, string before) =>
        conn.Scalar<long>("""
            INSERT INTO merge_journal(parent_url, manga_id, direction, stage, plan_version, backup, backup_digest, legacy, title, before, after, at)
            VALUES ($u, $m, $d, 0, $v, $b, $bd, $l, $t, $be, '', $at) RETURNING id
            """, ("$u", parent.Url), ("$m", ownerId), ("$d", direction), ("$v", MergeStoreSwitch.PlanVersion), ("$b", backup.Name), ("$bd", backup.Digest),
            ("$l", legacy.ToString()), ("$t", title), ("$be", before), ("$at", SqliteLibraryStore.NowMs()));

    private void Reached(SqliteConnection conn, long journal, MergeStage stage)
    {
        conn.ExecuteNonQuery("UPDATE merge_journal SET stage = $s WHERE id = $id", ("$s", (int)stage + 1), ("$id", journal));
        AfterStage?.Invoke(stage);
    }

    private static void Check(bool same, string what)
    {
        if (!same) throw new MergeCheckFailedException(what);
    }
}
