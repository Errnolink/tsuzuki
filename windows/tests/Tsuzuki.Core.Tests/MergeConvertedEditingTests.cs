using Tsuzuki.Core.Library;
using Tsuzuki.Core.Merging.Graph;
using Tsuzuki.Core.Sources;
using Tsuzuki.Core.Storage;
using Xunit;

namespace Tsuzuki.Core.Tests;

public sealed class MergeConvertedEditingTests : IDisposable
{
    private readonly MergeStoreRig rig = new();
    private readonly SqliteMergeEditor merges;
    private long alpha, beta, gamma, title, shelf;

    public MergeConvertedEditingTests() => merges = new SqliteMergeEditor(rig.Db, rig.Store);

    public void Dispose() => rig.Dispose();

    private static MergedRef Part(long source) => new(source, "/t", false, 0);

    private async Task<long> Listing(long source, string name, bool favourite)
    {
        var id = await rig.Store.UpsertFromSourceAsync(source, new SManga("/t", name)
        {
            Description = name + " text", ThumbnailUrl = $"https://covers.test/{name}.jpg", Initialized = true,
        });
        if (favourite) await rig.Store.SetFavoriteAsync(id, true);
        await rig.Store.SyncChaptersFromSourceAsync(id, [new SChapter("/1", "One") { ChapterNumber = 1 }, new SChapter("/" + name, name) { ChapterNumber = source }]);
        return id;
    }

    private async Task Fill()
    {
        shelf = (await rig.Store.CreateCategoryAsync("Shelf")).Uid;
        alpha = await Listing(11, "Alpha", true);
        await rig.Store.SetMangaCategoriesAsync(alpha, [shelf]);
        beta = await Listing(22, "Beta", false);
        gamma = await Listing(33, "Gamma", true);
        await rig.MergeOld(alpha, beta);
        title = await rig.Convert();
        Assert.Equal(alpha, title);
        await rig.Store.EditTrackingAsync(title, t => { t.Add(new Tsuzuki.Core.Proto.BackupTracking { SyncId = 2, MediaId = 7, LastChapterRead = 5 }); return true; });
    }

    private Task<long> Generation() => rig.Count("SELECT COALESCE(MAX(generation), 0) FROM merge_title");

    private async Task<string> Sources(long id) =>
        string.Join(' ', (await rig.Store.GetMangaAsync(id))!.MergedRefs.Select(r => r.Source + (r.IsInfoManga ? "*" : "")));

    private async Task<List<string>> Chapters(long id) => [.. (await rig.Store.GetChaptersAsync(id)).Select(c => c.Source + c.Url).Order()];

    private Task<List<string>> Everything() => rig.Db.ReadAsync(db => db.Query("SELECT id, manga_id, url, read, last_page_read FROM chapter ORDER BY id")
        .Select(row => string.Join('|', row.Names.Select(name => row[name]))).ToList());

    [Fact]
    public async Task A_source_is_attached_and_detached_and_nothing_is_deleted()
    {
        await Fill();
        var read = (await rig.Store.GetChaptersAsync(gamma)).Single(c => c.Url == "/1");
        await rig.Store.SetChapterProgressAsync(read.ChapterId, 6, true);
        var chapters = await Everything();

        Assert.Equal(title, await merges.MergeAsync(title, gamma));
        Assert.Equal(2, await Generation());
        var entry = Assert.Single(await rig.Store.GetLibraryAsync());
        Assert.Equal((title, "Alpha", true), (entry.MangaId, entry.Title, entry.IsMerged));
        Assert.Equal(6, (await Chapters(title)).Count);
        Assert.Equal(title, await merges.MergeAsync(title, gamma));
        Assert.Equal(2, await Generation());

        await merges.RemoveAsync(title, Part(33));
        Assert.Equal(3, await Generation());
        Assert.Equal(["Alpha", "Gamma"], (await rig.Store.GetLibraryAsync()).Select(e => e.Title));
        var free = (await rig.Store.GetMangaAsync(gamma))!;
        Assert.Equal((true, 0), (free.Favorite, free.MergedRefs.Count));
        Assert.True((await rig.Store.GetChapterAsync(read.ChapterId))!.Read);
        Assert.Equal(4, (await Chapters(title)).Count);
        Assert.Equal(chapters, await Everything());
        await rig.CheckSound();
        Assert.Contains((await rig.Backups.RenderLibrary()).BackupManga, m => m.Source == 33 && (!m.HasFavorite || m.Favorite));
        Assert.Equal(2, (await rig.Backups.RenderLibrary()).BackupManga.Single(m => m.Source == 6969).MergedMangaReferences.Count(r => r.MangaSourceId != 6969));

        Assert.Equal(title, await merges.MergeAsync(title, gamma));
        Assert.Equal(6, (await Chapters(title)).Count);
        await Assert.ThrowsAsync<InvalidOperationException>(async () => await merges.MergeAsync(await Listing(44, "Delta", true), gamma));
    }

    [Fact]
    public async Task The_first_source_can_be_detached_and_the_title_goes_on_with_the_next()
    {
        await Fill();
        await merges.MergeAsync(title, gamma);
        var chapters = await Everything();
        await merges.RemoveAsync(title, Part(11));

        var next = await rig.Merges.TitleLeftByAsync(title);
        Assert.Equal((beta, "22* 33", 3L), (next, await Sources(next), await Generation()));
        var library = (await rig.Store.GetLibraryAsync()).ToDictionary(e => e.MangaId);
        Assert.Equal((2, true, false), (library.Count, library[next].IsMerged, library[alpha].IsMerged));
        Assert.Equal(("Beta", shelf), (library[next].Title, Assert.Single(library[next].CategoryUids)));
        Assert.Equal(5, Assert.Single(await rig.Store.GetTrackingAsync(next)).LastChapterRead);
        Assert.Equal(["11/1", "11/Alpha"], await Chapters(alpha));
        Assert.Equal(4, (await Chapters(next)).Count);
        Assert.Equal(chapters, await Everything());
        await rig.CheckSound();
        var moves = new List<(long, long)>();
        await rig.Merges.DrainAsync((from, to) => { moves.Add((from, to)); return Task.CompletedTask; });
        Assert.Contains((alpha, beta), moves);

        Assert.Equal(ConversionOutcome.Done, (await rig.Merges.RevertAsync(next, await rig.Backup())).Outcome);
        Assert.Equal(2, (await rig.Store.GetLibraryAsync()).Count);
        await rig.CheckSound();
    }

    [Fact]
    public async Task Main_source_order_updates_and_downloads_change_with_one_generation_each()
    {
        await Fill();
        await merges.SetInfoSourceAsync(title, Part(22));
        var shown = (await rig.Store.GetMangaAsync(title))!;
        Assert.Equal(("Beta", "Beta text", "https://covers.test/Beta.jpg", "11 22*", 2L), (shown.Title, shown.Description, shown.ThumbnailUrl, await Sources(title), await Generation()));
        await merges.ReorderAsync(title, [Part(22), Part(11)]);
        Assert.Equal(("22* 11", 3L), (await Sources(title), await Generation()));
        await merges.SetUpdatesAsync(title, Part(22), false);
        await merges.SetDownloadsAsync(title, Part(11), false);
        Assert.Equal(5, await Generation());
        var edges = (await rig.Backups.RenderLibrary()).BackupManga.Single(m => m.Source == 6969).MergedMangaReferences.Where(r => r.MangaSourceId != 6969).ToDictionary(r => r.MangaSourceId);
        Assert.Equal((false, true, 0, true), (edges[22].GetChapterUpdates, edges[22].DownloadChapters, edges[22].ChapterPriority, edges[22].IsInfoManga));
        Assert.Equal((true, false, 1, false), (edges[11].GetChapterUpdates, edges[11].DownloadChapters, edges[11].ChapterPriority, edges[11].IsInfoManga));
        await merges.SetInfoSourceAsync(title, Part(11));
        Assert.Equal("Alpha", (await rig.Store.GetMangaAsync(title))!.Title);
        var error = await Assert.ThrowsAsync<InvalidOperationException>(() => merges.RemoveAsync(title, Part(22)));
        Assert.Equal("A merge needs at least two titles. Unmerge it instead.", error.Message);
        Assert.Equal(6, await Generation());
    }

    [Fact]
    public async Task Unmerge_gives_every_source_back_as_its_own_title()
    {
        await Fill();
        await merges.SetInfoSourceAsync(title, Part(22));
        var chapters = await Everything();
        await merges.UnmergeAsync(title);
        var library = (await rig.Store.GetLibraryAsync()).ToDictionary(e => e.Title);
        Assert.Equal(["Alpha", "Beta", "Gamma"], library.Keys.Order());
        Assert.All(library.Values, e => Assert.False(e.IsMerged));
        Assert.Equal((shelf, shelf), (Assert.Single(library["Alpha"].CategoryUids), Assert.Single(library["Beta"].CategoryUids)));
        Assert.Equal(chapters, await Everything());
        Assert.Equal(0, await rig.Count("SELECT COUNT(*) FROM merge_title") + await rig.Count("SELECT COUNT(*) FROM merge_origin") + await rig.Count("SELECT COUNT(*) FROM manga WHERE source = 6969"));
        await rig.CheckSound();
        await rig.Store.SetFavoriteAsync(beta, false);
        await merges.MergeAsync(alpha, beta);
        Assert.Equal(4, await Generation());
    }

    [Theory]
    [InlineData("merge_title")]
    [InlineData("merged_ref")]
    public async Task An_edit_that_breaks_off_leaves_the_title_as_it_was(string table)
    {
        await Fill();
        await merges.MergeAsync(title, gamma);
        await rig.Db.WriteAsync(db => db.ExecuteNonQuery($"CREATE TRIGGER fault AFTER {(table == "merge_title" ? "UPDATE OF version" : "INSERT")} ON {table} BEGIN SELECT RAISE(ABORT, 'broken'); END"));
        var rows = await rig.Rows();
        var kept = await rig.InBackup();
        foreach (var edit in new Func<Task>[] { () => merges.RemoveAsync(title, Part(11)), () => merges.SetInfoSourceAsync(title, Part(22)), () => merges.ReorderAsync(title, [Part(33)]) })
            await Assert.ThrowsAsync<Microsoft.Data.Sqlite.SqliteException>(edit);
        Assert.Equal(rows, await rig.Rows());
        Assert.Equal(kept, await rig.InBackup());
        Assert.Equal(2, await Generation());
    }

    [Fact]
    public async Task With_the_switch_off_updates_and_downloads_change_the_old_form_only()
    {
        using var off = new MergeStoreRig(on: false);
        var first = await off.Store.UpsertFromSourceAsync(11, new SManga("/t", "Alpha"));
        await off.Store.SetFavoriteAsync(first, true);
        var parent = await new SqliteMergeEditor(off.Db, off.Store).MergeAsync(first, await off.Store.UpsertFromSourceAsync(22, new SManga("/t", "Beta")));
        await new SqliteMergeEditor(off.Db, off.Store).SetUpdatesAsync(parent, Part(22), false);
        Assert.False((await off.Backups.RenderLibrary()).BackupManga.Single(m => m.Source == 6969).MergedMangaReferences.Single(r => r.MangaSourceId == 22).GetChapterUpdates);
        Assert.Equal(parent, await off.Merges.TitleLeftByAsync(parent));
        await new SqliteMergeEditor(off.Db, off.Store).UnmergeAsync(parent);
        Assert.Equal(2, (await off.Store.GetLibraryAsync()).Count);
        Assert.Equal(0, await off.Count("SELECT COUNT(*) FROM sqlite_master WHERE name LIKE 'merge\\_%' ESCAPE '\\' OR name LIKE 'sync\\_%' ESCAPE '\\'"));
    }
}
