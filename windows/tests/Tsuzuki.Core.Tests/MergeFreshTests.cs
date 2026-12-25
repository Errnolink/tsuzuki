using Google.Protobuf;
using Tsuzuki.Core.Library;
using Tsuzuki.Core.Merging.Graph;
using Tsuzuki.Core.Proto;
using Tsuzuki.Core.Sources;
using Tsuzuki.Core.Storage;
using Tsuzuki.Core.Sync;
using Xunit;

namespace Tsuzuki.Core.Tests;

public sealed class MergeFreshTests : IDisposable
{
    private readonly MergeStoreRig rig = new();
    private readonly SqliteMergeEditor merges;
    private long alpha, beta, shelf, pile;

    public MergeFreshTests() => merges = new SqliteMergeEditor(rig.Db, rig.Store);

    public void Dispose() => rig.Dispose();

    private async Task<long> Listing(long source, string url, string name, bool favourite = true)
    {
        var id = await rig.Store.UpsertFromSourceAsync(source, new SManga(url, name) { Description = name + " text", ThumbnailUrl = $"https://covers.test/{name}.jpg", Initialized = true });
        if (favourite) await rig.Store.SetFavoriteAsync(id, true);
        await rig.Store.SyncChaptersFromSourceAsync(id, [new SChapter("/1", "One") { ChapterNumber = 1 }, new SChapter("/" + name, name) { ChapterNumber = source }]);
        return id;
    }

    private Task Track(long id, int service, long media, float progress) => rig.Store.EditTrackingAsync(id, trackers =>
    {
        trackers.Add(new BackupTracking { SyncId = service, MediaId = media, LastChapterRead = progress });
        return true;
    });

    private async Task Fill()
    {
        shelf = (await rig.Store.CreateCategoryAsync("Shelf")).Uid;
        pile = (await rig.Store.CreateCategoryAsync("Pile")).Uid;
        alpha = await Listing(11, "/a", "Alpha");
        beta = await Listing(22, "/b", "Beta");
        await rig.Store.SetMangaCategoriesAsync(alpha, [shelf]);
        await rig.Store.SetMangaCategoriesAsync(beta, [pile]);
        await Track(alpha, 2, 70, 3);
        await Track(beta, 2, 70, 8);
        await Track(beta, 3, 90, 5);
        var chapters = await rig.Store.GetChaptersAsync(alpha);
        await rig.Store.SetChapterProgressAsync(chapters.Single(c => c.Url == "/1").ChapterId, 4, true);
        chapters = await rig.Store.GetChaptersAsync(beta);
        await rig.Store.SetChapterProgressAsync(chapters.Single(c => c.Url == "/Beta").ChapterId, 6, false);
        await rig.Db.WriteAsync(db => db.ExecuteNonQuery("""
            UPDATE chapter SET bookmark = 1, payload = $p WHERE id = $id
            """, ("$p", new BackupChapter { Url = "/1", Name = "One", ChapterNumber = 1, Bookmark = true }.ToByteArray()), ("$id", chapters.Single(c => c.Url == "/1").ChapterId)));
    }

    private Task<List<string>> Chapters() => rig.Db.ReadAsync(db => db.Query("SELECT id, manga_id, url, read, bookmark, last_page_read, last_read_at FROM chapter ORDER BY id")
        .Select(row => string.Join('|', row.Names.Select(name => row[name]))).ToList());

    private Task<string> Records() => rig.Db.ReadAsync(db => string.Join('\n', db.Query("SELECT id, source, favorite, date_added, title, payload FROM manga WHERE source <> 6969 ORDER BY id").Select(row =>
        $"{row.Long("id")} {row.Long("favorite")} {row.Long("date_added")} {row.Text("title")} {MergeTitles.Record(db, row).Without("version", "lastModifiedAt").ToTree().Canonical()}")));

    private async Task<string> Trackers(long id) => string.Join(' ', (await rig.Store.GetTrackingAsync(id)).OrderBy(t => t.SyncId).Select(t => $"{t.SyncId}:{t.MediaId}:{t.LastChapterRead}"));

    private Task<long> OldTitles() => rig.Count("SELECT COUNT(*) FROM manga WHERE source = 6969");

    private async Task<long> OldTitle(long source, long other, string url)
    {
        BackupManga Of(long id, string name) => new() { Source = id, Url = url, Title = name, Favorite = false, Chapters = { new BackupChapter { Url = "/1", Name = "One" } } };
        var parent = new BackupManga { Source = 6969, Url = url, Title = "Old", Favorite = true };
        foreach (var (id, priority) in new[] { (6969L, -1), (source, 0), (other, 1) })
            parent.MergedMangaReferences.Add(new BackupMergedMangaReference { MangaSourceId = id, MangaUrl = url, MergeUrl = url, ChapterPriority = priority, IsInfoManga = id == source, GetChapterUpdates = id != 6969, DownloadChapters = id != 6969 });
        await rig.Restore(MergeForms.Read(new Proto.Backup { BackupManga = { parent, Of(source, "First"), Of(other, "Second") } }));
        return (await rig.Store.FindMangaIdAsync(6969, url))!.Value;
    }

    [Fact]
    public async Task Two_titles_become_one_new_title_at_once_and_everything_of_both_stays()
    {
        await Fill();
        var chapters = await Chapters();
        var history = (await rig.Store.GetHistoryAsync(100)).Select(h => (h.ChapterId, h.LastPageRead)).ToList();

        Assert.Equal(alpha, await merges.MergeAsync(alpha, beta));

        Assert.Equal(0, await OldTitles());
        Assert.Empty(await rig.Merges.OldTitlesAsync());
        Assert.Equal(1, await rig.Count("SELECT generation FROM merge_title"));
        var entry = Assert.Single(await rig.Store.GetLibraryAsync());
        Assert.Equal((alpha, "Alpha", true), (entry.MangaId, entry.Title, entry.IsMerged));
        Assert.Equal(4, (await rig.Store.GetChaptersAsync(alpha)).Count);
        Assert.Equal([shelf, pile], entry.CategoryUids.Order());
        Assert.Equal("2:70:8 3:90:5", await Trackers(alpha));
        Assert.Equal(chapters, await Chapters());
        Assert.Equal(history, (await rig.Store.GetHistoryAsync(100)).Select(h => (h.ChapterId, h.LastPageRead)));
        await rig.CheckSound();
        var graph = MergeConverter.Convert(MergeForms.Read(await rig.Backups.RenderLibrary()));
        var title = Assert.Single(graph.Titles);
        Assert.Equal((new OriginKey(11, "/a"), new OriginKey(11, "/a"), new OriginKey(6969, "/a"), 0), (title.Owner, title.InfoOrigin, title.Wrapper!.Key, graph.Quarantine.Count));
        Assert.Equal([new OriginKey(11, "/a"), new OriginKey(22, "/b")], title.Origins.Select(origin => origin.Key));
    }

    [Fact]
    public async Task A_title_from_a_source_that_is_not_in_the_library_is_added_and_a_third_joins()
    {
        await Fill();
        var found = await Listing(33, "/c", "Gamma", favourite: false);
        Assert.Equal(alpha, await merges.MergeAsync(alpha, found));
        Assert.Equal(["Alpha", "Beta"], (await rig.Store.GetLibraryAsync()).Select(e => e.Title).Order());
        Assert.Equal(alpha, await merges.MergeAsync(alpha, beta));
        Assert.Equal((2L, 0L), (await rig.Count("SELECT generation FROM merge_title"), await OldTitles()));
        Assert.Equal((6, "2:70:8 3:90:5"), ((await rig.Store.GetChaptersAsync(Assert.Single(await rig.Store.GetLibraryAsync()).MangaId)).Count, await Trackers(alpha)));
    }

    [Theory]
    [InlineData("INSERT ON merge_journal")]
    [InlineData("INSERT ON merge_title")]
    [InlineData("INSERT ON merge_origin")]
    [InlineData("INSERT ON merge_tracker_parked")]
    [InlineData("INSERT ON merged_ref")]
    [InlineData("INSERT ON manga_category")]
    [InlineData("UPDATE OF favorite ON manga")]
    [InlineData("UPDATE OF version ON merge_title")]
    public async Task A_merge_that_breaks_off_leaves_both_titles_as_they_were(string step)
    {
        await Fill();
        await rig.Db.WriteAsync(db => db.ExecuteNonQuery($"CREATE TRIGGER fault AFTER {step} BEGIN SELECT RAISE(ABORT, 'broken'); END"));
        var rows = await rig.Rows();
        var kept = await rig.InBackup();
        await Assert.ThrowsAsync<Microsoft.Data.Sqlite.SqliteException>(() => merges.MergeAsync(alpha, beta));
        Assert.Equal(rows, await rig.Rows());
        Assert.Equal(kept, await rig.InBackup());
        Assert.Equal(0, await rig.Count("SELECT (SELECT COUNT(*) FROM merge_title) + (SELECT COUNT(*) FROM merge_origin) + (SELECT COUNT(*) FROM merge_journal)"));
        await rig.Db.WriteAsync(db => db.ExecuteNonQuery("DROP TRIGGER fault"));
        Assert.Equal(alpha, await merges.MergeAsync(alpha, beta));
    }

    [Fact]
    public async Task Undoing_a_fresh_merge_gives_both_titles_back_as_they_were()
    {
        await Fill();
        await rig.Db.WriteAsync(db =>
        {
            foreach (var (id, name) in new[] { (alpha, "Mine"), (beta, "Yours") })
                MergeTitles.WriteRow(db, id, MergeTitles.Record(db, id)!.Set("customTitle", name).Set("notes", name + " notes").Set("dateAdded", 1000 + id));
            return 0;
        });
        var seen = await rig.Seen();
        var records = await Records();
        await merges.MergeAsync(alpha, beta);
        Assert.NotEqual(seen, await rig.Seen());
        await merges.UnmergeAsync(alpha);
        Assert.Equal(seen, await rig.Seen());
        Assert.Equal(records, await Records());
        Assert.Equal(0, await OldTitles());
        await rig.CheckSound();

        await merges.MergeAsync(alpha, beta);
        Assert.Equal(3, await rig.Count("SELECT generation FROM merge_title"));
        await merges.UnmergeAsync(alpha);
        Assert.Equal(records, await Records());
    }

    [Fact]
    public async Task What_changed_while_they_were_one_title_goes_back_to_the_title_it_belongs_to()
    {
        await Fill();
        await merges.MergeAsync(alpha, beta);
        await rig.Store.EditTrackingAsync(alpha, trackers => { trackers.Single(t => t.SyncId == 3).LastChapterRead = 12; return true; });
        var other = (await rig.Store.CreateCategoryAsync("Other")).Uid;
        await rig.Store.SetMangaCategoriesAsync(alpha, [other]);
        await rig.Store.SetChaptersReadAsync([(await rig.Store.GetChaptersAsync(alpha)).Single(c => c.Url == "/Beta").ChapterId], true);
        await merges.UnmergeAsync(alpha);
        Assert.Equal(("2:70:3", "2:70:8 3:90:12"), (await Trackers(alpha), await Trackers(beta)));
        var library = (await rig.Store.GetLibraryAsync()).ToDictionary(e => e.MangaId);
        Assert.Equal((other, pile), (Assert.Single(library[alpha].CategoryUids), Assert.Single(library[beta].CategoryUids)));
        Assert.True((await rig.Store.GetChaptersAsync(beta)).Single(c => c.Url == "/Beta").Read);
    }

    [Fact]
    public async Task An_old_merged_title_goes_on_as_before_and_never_mixes_with_a_new_one()
    {
        await Fill();
        var old = await OldTitle(55, 66, "/old");
        var part = (await rig.Store.FindMangaIdAsync(66, "/old"))!.Value;
        await merges.MergeAsync(alpha, beta);
        var kept = await rig.InBackup();
        var gamma = await Listing(33, "/c", "Gamma", favourite: false);
        foreach (var (target, candidate) in new[] { (alpha, old), (alpha, part), (gamma, old), (gamma, part) })
            await Assert.ThrowsAsync<OldMergedTitleException>(() => merges.MergeAsync(target, candidate));
        foreach (var candidate in new[] { alpha, beta }) await Assert.ThrowsAsync<InvalidOperationException>(() => merges.MergeAsync(old, candidate));
        Assert.Equal((1L, 1L), (await OldTitles(), await rig.Count("SELECT COUNT(*) FROM merge_title")));

        Assert.Equal(old, await merges.MergeAsync(old, gamma));
        Assert.Equal(old, await merges.MergeAsync(part, gamma));
        Assert.Equal((1L, 1L), (await OldTitles(), await rig.Count("SELECT COUNT(*) FROM merge_title")));
        Assert.Equal([old], await rig.Merges.OldTitlesAsync());
        Assert.Equal("33/c 55/old 66/old", string.Join(' ', (await rig.Store.GetMangaAsync(old))!.MergedRefs.Where(r => r.Source != 6969).Select(r => r.Source + r.Url).Order()));
        Assert.Contains("\"title\":\"Alpha\"", kept);
        Assert.Equal(["Alpha", "Old"], (await rig.Store.GetLibraryAsync()).Select(e => e.Title).Order());
    }

    [Fact]
    public async Task An_address_another_merged_title_uses_is_refused_and_nothing_changes()
    {
        await Fill();
        await OldTitle(55, 66, "/a");
        var other = await Listing(33, "/b", "Gamma");
        var rows = await rig.Rows();
        var error = await Assert.ThrowsAsync<InvalidOperationException>(() => merges.MergeAsync(alpha, beta));
        Assert.Contains("other title", error.Message);
        Assert.Equal(rows, await rig.Rows());
        Assert.Equal(beta, await merges.MergeAsync(beta, alpha));
        await Assert.ThrowsAsync<InvalidOperationException>(async () => await merges.MergeAsync(other, await Listing(44, "/d", "Delta")));
        Assert.Equal(1, await rig.Count("SELECT COUNT(*) FROM merge_title"));
    }

    [Fact]
    public async Task What_is_left_of_a_merged_title_that_is_gone_does_not_stand_in_the_way()
    {
        var old = await OldTitle(55, 66, "/old");
        await rig.Store.SetFavoriteAsync(old, false);
        var (first, second) = ((await rig.Store.FindMangaIdAsync(55, "/old"))!.Value, (await rig.Store.FindMangaIdAsync(66, "/old"))!.Value);
        await rig.Store.SetFavoriteAsync(first, true);
        var version = await rig.Count("SELECT version FROM manga WHERE source = 6969");
        Assert.Equal(first, await merges.MergeAsync(first, second));
        Assert.Equal(0, await OldTitles());
        Assert.True(await rig.Count("SELECT version FROM merge_title") > version);

        var apart = await OldTitle(77, 88, "/gone");
        await rig.Store.SetFavoriteAsync(apart, false);
        var gamma = await Listing(33, "/c", "Gamma");
        Assert.Equal(gamma, await merges.MergeAsync(gamma, (await rig.Store.FindMangaIdAsync(88, "/gone"))!.Value));
        Assert.Equal(0, MergeConverter.Convert(MergeForms.Read(await rig.Backups.RenderLibrary())).Quarantine.Count);
        Assert.Equal(2, await rig.Count("SELECT COUNT(*) FROM merge_title"));
    }

    [Fact]
    public async Task A_fresh_title_can_be_put_back_into_the_old_form()
    {
        await Fill();
        await merges.MergeAsync(alpha, beta);
        var kept = await rig.InBackup();
        var result = await rig.Merges.RevertAsync(alpha, await rig.Backup());
        Assert.Equal((ConversionOutcome.Done, ""), (result.Outcome, result.Reason));
        Assert.Equal(kept, await rig.InBackup());
        Assert.Equal(result.MangaId, Assert.Single(await rig.Merges.OldTitlesAsync()));
        await rig.CheckSound();
    }

    [Fact]
    public async Task Taking_the_first_title_out_and_undoing_the_rest_gives_every_title_back()
    {
        await Fill();
        var gamma = await Listing(33, "/c", "Gamma");
        await rig.Db.WriteAsync(db =>
        {
            foreach (var id in new[] { alpha, beta, gamma }) MergeTitles.WriteRow(db, id, MergeTitles.Record(db, id)!.Set("dateAdded", 1000 + id));
            return 0;
        });
        async Task<string> Library()
        {
            var lines = new List<string>();
            foreach (var e in (await rig.Store.GetLibraryAsync()).OrderBy(e => e.MangaId))
                lines.Add($"{e.MangaId} {e.Title} {e.DateAdded} {e.IsMerged} {e.ThumbnailUrl} {e.ChapterCount} {await Trackers(e.MangaId)}");
            return string.Join('\n', lines);
        }
        var before = await Library();
        await merges.MergeAsync(alpha, beta);
        await merges.MergeAsync(alpha, gamma);
        await merges.RemoveAsync(alpha, new MergedRef(11, "/a", true, 0));
        Assert.Equal(2, (await rig.Store.GetLibraryAsync()).Count);
        await merges.UnmergeAsync(await rig.Merges.TitleLeftByAsync(alpha));
        Assert.Equal(before, await Library());
        await rig.CheckSound();
    }
}
