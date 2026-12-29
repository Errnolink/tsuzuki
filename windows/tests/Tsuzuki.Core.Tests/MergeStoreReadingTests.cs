using System.IO.Compression;
using Tsuzuki.Core.Downloads;
using Tsuzuki.Core.Images;
using Tsuzuki.Core.Library;
using Tsuzuki.Core.Merging.Graph;
using Tsuzuki.Core.Proto;
using Tsuzuki.Core.Sources;
using Tsuzuki.Core.Sources.MangaDex;
using Tsuzuki.Core.Storage;
using Tsuzuki.Core.Sync;
using Xunit;

namespace Tsuzuki.Core.Tests;

public class MergeStoreReadingTests : IDisposable
{
    private const long Alpha = 1001;
    private const long Beta = 2002;
    private const long MangaDex = 2499283573021220255;

    private readonly Shelf sources = new();
    private readonly MergeStoreRig rig;

    public MergeStoreReadingTests()
    {
        rig = new MergeStoreRig(readable: sources.IsReadable);
        sources.Add(Alpha, "Alpha").Chapters = [Chapter("/1", 1), Chapter("/2", 2), Chapter("/extra", -1)];
        sources.Add(Beta, "Beta").Chapters = [Chapter("/1", 1), Chapter("/3", 3), Chapter("/extra", -1)];
    }

    public void Dispose() => rig.Dispose();

    private LibraryRefresher Refresher => new(rig.Store, sources);

    private static SChapter Chapter(string url, double number) => new(url, number < 0 ? "Extra" : "Ch. " + number) { ChapterNumber = number, Scanlator = "Group" };

    private async Task<(long Title, long Alpha, long Beta)> Merged(long second = Beta)
    {
        var refresher = Refresher;
        var first = await refresher.AddToLibraryAsync(Alpha, new SManga("/t", "Alpha title") { ThumbnailUrl = "https://alpha.test/c.jpg" });
        var other = await refresher.AddToLibraryAsync(second, new SManga("/t", "Beta title"));
        await refresher.RefreshAsync(first, false);
        await refresher.RefreshAsync(other, false);
        await rig.Store.SetFavoriteAsync(other, false);
        await rig.MergeOld(first, other);
        return (await rig.Convert(), first, other);
    }

    private async Task<ChapterRow> Row(long title, long source, string url) =>
        (await rig.Store.GetChaptersAsync(title)).Single(c => c.Source == source && c.Url == url);

    [Fact]
    public async Task Two_sources_with_the_same_address_keep_their_own_reading()
    {
        var (title, alpha, beta) = await Merged();
        Assert.Equal(alpha, title);
        var entry = Assert.Single(await rig.Store.GetLibraryAsync());
        Assert.Equal((title, "Alpha title", 5, 5, true), (entry.MangaId, entry.Title, entry.ChapterCount, entry.UnreadCount, entry.IsMerged));

        await rig.Store.SetChapterProgressAsync((await Row(title, Beta, "/1")).ChapterId, 7, false);
        Assert.Equal((0, 7), ((await Row(title, Alpha, "/1")).LastPageRead, (await Row(title, Beta, "/1")).LastPageRead));
        await rig.Store.SetChaptersReadAsync([(await Row(title, Alpha, "/1")).ChapterId, (await Row(title, Alpha, "/extra")).ChapterId], true);
        Assert.False((await Row(title, Beta, "/1")).Read);

        var groups = ChapterGrouping.Group(await rig.Store.GetChaptersAsync(title), title, byListing: true);
        Assert.Equal(5, groups.Count);
        Assert.Equal(2, groups.Count(g => g.Primary.Url == "/extra"));
        Assert.Equal((5, 3), ((await rig.Store.GetLibraryAsync()).Single().ChapterCount, (await rig.Store.GetLibraryAsync()).Single().UnreadCount));

        Assert.All(await rig.Store.GetHistoryAsync(10), h => Assert.Equal((title, "Alpha title"), (h.MangaId, h.Title)));
        Assert.Equal(3, (await rig.Store.GetHistoryAsync(10)).Count);
        Assert.Equal(6, (await rig.Store.GetUpdatesAsync(10)).Count);
        Assert.All(await rig.Store.GetUpdatesAsync(10), u => Assert.Equal((title, "Alpha title"), (u.MangaId, u.Title)));

        var saved = (await rig.Backups.RenderLibrary()).BackupManga;
        Assert.Equal(0, saved.Single(m => m.Source == Alpha).Chapters.Single(c => c.Url == "/1").LastPageRead);
        Assert.Equal(7, saved.Single(m => m.Source == Beta).Chapters.Single(c => c.Url == "/1").LastPageRead);
        Assert.NotEqual(alpha, beta);
    }

    [Fact]
    public async Task A_refresh_gives_each_source_its_own_chapters_and_keeps_the_title()
    {
        var (title, alpha, beta) = await Merged();
        sources[Alpha].Details = new SManga("/t", "Renamed by Alpha") { Description = "From Alpha", Initialized = true };
        sources[Alpha].Chapters = [.. sources[Alpha].Chapters, Chapter("/4", 4)];
        sources[Beta].Chapters = [.. sources[Beta].Chapters, Chapter("/4", 4), Chapter("/5", 5)];

        var result = (await Refresher.RefreshAsync(title, includeDetails: true))!;

        Assert.Equal(3, result.Added);
        Assert.Equal(alpha, (await Row(title, Alpha, "/4")).OwnerMangaId);
        Assert.Equal(beta, (await Row(title, Beta, "/4")).OwnerMangaId);
        var shown = (await rig.Store.GetMangaAsync(title))!;
        Assert.Equal(("Alpha title", "From Alpha"), (shown.Title, shown.Description));
        Assert.Equal("Renamed by Alpha", (await rig.Backups.RenderLibrary()).BackupManga.Single(m => m.Source == Alpha).Title);
        Assert.Equal((1, 0), ((await Refresher.RefreshLibraryAsync()).Checked, (await Refresher.RefreshLibraryAsync()).Failed));
    }

    [Fact]
    public async Task Opening_a_listing_from_browse_does_not_change_the_title_in_the_library()
    {
        var (title, _, beta) = await Merged();
        await rig.Store.UpsertFromSourceAsync(Alpha, new SManga("/t", "Search result") { ThumbnailUrl = "https://alpha.test/new.jpg" });
        await rig.Store.UpsertFromSourceAsync(Beta, new SManga("/t", "Other result"));
        await rig.Store.SetFavoriteAsync(beta, true);
        var entry = Assert.Single(await rig.Store.GetLibraryAsync());
        Assert.Equal((title, "Alpha title", "https://alpha.test/c.jpg"), (entry.MangaId, entry.Title, entry.ThumbnailUrl));
    }

    [Fact]
    public async Task A_refused_extension_does_not_stop_the_other_sources_of_a_merged_title()
    {
        var (title, _, _) = await Merged();
        sources[Alpha].Failure = new InvalidDataException("Asura isn't signed by its store, so it wasn't installed.");
        sources[Beta].Chapters = [.. sources[Beta].Chapters, Chapter("/4", 4)];

        Assert.Equal(1, (await Refresher.RefreshAsync(title, false))!.Added);
        Assert.Equal(4, (await Row(title, Beta, "/4")).ChapterNumber);
    }

    [Fact]
    public async Task An_empty_answer_from_one_source_is_a_fault_only_for_its_own_chapters()
    {
        var (title, _, _) = await Merged();
        sources[Alpha].Chapters = [];
        sources[Beta].Chapters = [.. sources[Beta].Chapters, Chapter("/4", 4)];
        Assert.Equal(1, (await Refresher.RefreshAsync(title, false))!.Added);
        Assert.Equal(7, (await rig.Store.GetChaptersAsync(title)).Count);
        Assert.Equal(4, (await Row(title, Beta, "/4")).ChapterNumber);

        sources[Beta].Chapters = [];
        await Assert.ThrowsAsync<InvalidOperationException>(() => Refresher.RefreshAsync(title, false));
        Assert.Equal(7, (await rig.Store.GetChaptersAsync(title)).Count);
    }

    [Theory]
    [InlineData(Alpha)]
    [InlineData(Beta)]
    public async Task A_missing_extension_keeps_the_title_and_its_downloaded_files(long missing)
    {
        var root = Path.Combine(rig.Folder, "downloads");
        foreach (var (name, folder) in new[] { ("Alpha", "Alpha title"), ("Beta", "Beta title") })
        {
            var path = Path.Combine(root, DownloadNames.SourceFolder(name, "en"), DownloadNames.MangaFolder(folder));
            Directory.CreateDirectory(path);
            using var zip = ZipFile.Open(Path.Combine(path, DownloadNames.ChapterName("Ch. 1", "Group", "/1") + ".cbz"), ZipArchiveMode.Create);
            using var page = zip.CreateEntry("001.jpg").Open();
            page.Write([0xFF, 0xD8, 0xFF, (byte)name[0]]);
        }
        var (title, alpha, beta) = await Merged();
        await rig.Db.WriteAsync(db => db.ExecuteNonQuery($"UPDATE manga SET title = 'Shown name' WHERE id = {title}"));
        sources.Remove(missing);
        var images = new NoImages();
        var queue = new DownloadQueue(rig.Db, rig.Store, sources, images, images, Path.Combine(rig.Folder, "extracted"),
            new DownloadOptions { Root = root }, new DownloadEnvironment());
        await queue.StartAsync();
        try
        {
            await queue.RescanAsync();
            foreach (var (listing, letter) in new[] { (alpha, 'A'), (beta, 'B') })
            {
                Assert.True(queue.IsDownloaded(listing, "/1"));
                var pages = (await queue.OpenLocalAsync(listing, "/1"))!;
                Assert.Equal((byte)letter, File.ReadAllBytes(Assert.Single(pages).ImageUrl!.LocalPath)[3]);
            }
            var entry = Assert.Single(await rig.Store.GetLibraryAsync());
            Assert.True(entry.Readable);
            Assert.Equal(6, (await rig.Store.GetChaptersAsync(title)).Count);
            Assert.False((await Row(title, missing, "/1")).Readable);
            Assert.NotNull(await Refresher.RefreshAsync(title, true));
            Assert.Equal(6, (await rig.Store.GetChaptersAsync(title)).Count);

            Assert.Equal(1, await queue.DeleteAsync([(beta, "/1")]));
            Assert.True(queue.IsDownloaded(alpha, "/1"));
        }
        finally
        {
            await queue.StopAsync();
        }
    }

    [Fact]
    public async Task A_source_that_comes_back_goes_on_where_it_was()
    {
        var (title, _, beta) = await Merged();
        var read = await Row(title, Beta, "/3");
        await rig.Store.SetChapterProgressAsync(read.ChapterId, 12, true);
        var gone = sources.Remove(Beta);
        await Refresher.RefreshAsync(title, false);
        gone.Chapters = [.. gone.Chapters, Chapter("/6", 6)];
        sources.Return(gone);

        Assert.Equal(1, (await Refresher.RefreshAsync(title, false))!.Added);

        Assert.Equal((read.ChapterId, true, 12), ((await Row(title, Beta, "/3")).ChapterId, (await Row(title, Beta, "/3")).Read, (await Row(title, Beta, "/3")).LastPageRead));
        Assert.Equal(beta, (await Row(title, Beta, "/6")).OwnerMangaId);
    }

    [Fact]
    public async Task A_listing_that_was_never_here_joins_its_title_when_its_source_is_there()
    {
        using var lost = await MergeStoreRig.OfCase("07-missing-source");
        var id = Assert.Single(await lost.ConvertAll());
        var before = (await lost.Store.GetChaptersAsync(id)).Count;
        var shelf = new Shelf();
        shelf.Add(9010, "Never").Chapters = [Chapter("/n/1", 1)];
        shelf[9010].Details = new SManga("/never/orbit", "Never's orbit") { Initialized = true };

        Assert.Equal(1, (await new LibraryRefresher(lost.Store, shelf).RefreshAsync(id, false))!.Added);

        Assert.Equal(before + 1, (await lost.Store.GetChaptersAsync(id)).Count);
        Assert.Equal("attached", await lost.Db.ReadAsync(db => db.Scalar<string>("SELECT role FROM merge_origin WHERE source = 9010 AND url = '/never/orbit'")));
        Assert.Equal(ConversionOutcome.Done, (await lost.Merges.RevertAsync(id, await lost.Backup())).Outcome);
        await lost.CheckSound();
    }

    [Fact]
    public async Task MangaDex_inside_a_title_still_names_its_trackers()
    {
        var uuid = "8f3e1818-a015-491d-bd81-3addc4d7d56a";
        sources.Add(MangaDex, "MangaDex").Chapters = [Chapter("/1", 1)];
        var refresher = Refresher;
        var first = await refresher.AddToLibraryAsync(Alpha, new SManga("/t", "Alpha title"));
        var dex = await rig.Store.UpsertFromSourceAsync(MangaDex, new SManga("/manga/" + uuid, "Dex title"));
        await rig.MergeOld(first, dex);
        var title = await rig.Convert();
        var links = new MangaDexLinkStore(rig.Db, rig.Store);
        Assert.Equal(uuid, await links.ResolveUuidAsync(title));
        Assert.Equal([title], await links.ResolveMangaIdsAsync(uuid));
    }

    [Fact]
    public async Task Everything_the_phone_sends_ends_the_same_as_without_the_conversion()
    {
        const string Address = "/title/glass-river";
        using var old = await MergeStoreRig.OfCase("01-equal-chapter-addresses");
        using var now = await MergeStoreRig.OfCase("01-equal-chapter-addresses");
        var id = await now.Convert();
        var phone = LegacyMessage.Read(MessageShape.Backup, Google.Protobuf.MessageExtensions.ToByteArray(await old.Backups.RenderLibrary()));
        LegacyMessage Newer(LegacyMessage record) => record.Set("version", record.Whole("version") + 5).Set("lastModifiedAt", 1_800_000_000L);
        LegacyMessage Read(LegacyMessage record, string url) => record
            .Set("chapters", record.Messages("chapters").Select(c => c.Text("url") == url ? Newer(c.Copy()).Set("read", true).Set("lastPageRead", 30L) : c).ToList())
            .Set("history", new[] { new LegacyMessage(MessageShape.History).Set("url", url).Set("lastRead", 1_800_000_000_000L) }.ToList());
        LegacyMessage[] steps =
        [
            MergeGraphBooks.Edit(phone, 2002, Address, record => Newer(Read(record, "/chapter/1"))),
            MergeGraphBooks.Edit(phone, 1001, Address, record => Newer(Read(record, "/chapter/2")).Set("title", "Renamed listing").Set("favorite", true)),
            MergeGraphBooks.Edit(phone, 6969, Address, record => Newer(record).Set("title", "Renamed on the phone").Set("notes", "a note").Set("tracking",
                new List<LegacyMessage> { new LegacyMessage(MessageShape.Tracking).Set("syncId", 2).Set("mediaId", 5L).Set("lastChapterRead", 4f) })),
            MergeGraphBooks.Edit(phone, 6969, Address, record => Newer(Newer(record)).Set("title", "Renamed on the phone").Set("tracking",
                new List<LegacyMessage> { new LegacyMessage(MessageShape.Tracking).Set("syncId", 2).Set("mediaId", 5L).Set("lastChapterRead", 4f) }).Set("history",
                new List<LegacyMessage> { new LegacyMessage(MessageShape.History).Set("url", "/chapter/2").Set("lastRead", 1_900_000_000_000L) })
                .Set("chapters", new List<LegacyMessage> { new LegacyMessage(MessageShape.Chapter).Set("url", "/chapter/2").Set("name", "On the parent").Set("read", true) })),
        ];
        foreach (var step in steps)
        {
            foreach (var side in new[] { old, now })
                await new SyncEngine(side.Db, side.Store).Merge("phone", "Phone", Tsuzuki.Core.Proto.Backup.Parser.ParseFrom(step.Write()), 0, false, []);
            Assert.Equal(await old.InBackup(), await now.InBackup());
            Assert.Equal(await Sent(old), await Sent(now));
        }

        var shown = (await now.Store.GetMangaAsync(id))!;
        Assert.Equal(("Renamed on the phone", true), (shown.Title, shown.Favorite));
        Assert.Equal(4, Assert.Single(await now.Store.GetTrackingAsync(id)).LastChapterRead);
        Assert.Single(await now.Store.GetLibraryAsync());
        var rows = await now.Store.GetChaptersAsync(id);
        Assert.Equal(4, rows.Count);
        Assert.True(rows.Single(c => c.Source == 2002 && c.Url == "/chapter/1").Read);
        Assert.Equal(1_800_000_000_000L, rows.Single(c => c.Source == 1001 && c.Url == "/chapter/2").LastReadAt);
        Assert.False(rows.Single(c => c.Source == 2002 && c.Url == "/chapter/2").Read);

        Assert.Equal(ConversionOutcome.Done, (await now.Merges.RevertAsync(id, await now.Backup())).Outcome);
        Assert.Equal(await old.InBackup(), await now.InBackup());
        await now.CheckSound();

        static Task<string> Sent(MergeStoreRig side) => side.Db.ReadAsync(db =>
            LegacyMessage.Read(MessageShape.Backup, Google.Protobuf.MessageExtensions.ToByteArray(side.Store.Items.RenderStore(db))).ToTree().Canonical());
    }

    [Fact]
    public async Task What_the_reader_does_reaches_the_phone_in_the_old_form()
    {
        using var side = await MergeStoreRig.OfCase("01-equal-chapter-addresses");
        var id = await side.Convert();
        var cursor = await side.Db.ReadAsync(db => side.Db.GetSeq(db));
        await side.Store.SetMangaCategoriesAsync(id, []);
        var row = (await side.Store.GetChaptersAsync(id)).Single(c => c.Source == 2002 && c.Url == "/chapter/2");
        await side.Store.SetChapterProgressAsync(row.ChapterId, 9, true);
        var sent = await side.Db.ReadAsync(db => side.Store.Items.ItemsSince(db, cursor));
        Assert.Equal(["2002|/title/glass-river", "6969|/title/glass-river"], sent.Where(i => i.Kind == SyncKind.Manga).Select(i => i.Key).Order());
        Assert.Empty(sent.Single(i => i.Key == "6969|/title/glass-river").Refs);
        Assert.True(BackupChapter.Parser.ParseFrom(Assert.Single(sent, i => i.Kind == SyncKind.Chapter).Payload).Read);
    }

    [Fact]
    public async Task A_big_library_converts_and_goes_back()
    {
        const int Titles = 2300, Merges = 93, Chapters = 90_000;
        using var big = new MergeStoreRig();
        var backup = new Tsuzuki.Core.Proto.Backup();
        var perTitle = Chapters / Titles;
        for (var i = 0; i < Titles; i++)
        {
            var manga = TestLib.Manga(i % 2 == 0 ? Alpha : Beta, "/t/" + (i < 2 * Merges ? i / 2 : i), "Title " + i, version: 1, modified: 100);
            manga.Favorite = i >= 2 * Merges;
            for (var c = 0; c < perTitle + (i < Chapters % Titles ? 1 : 0); c++)
            {
                manga.Chapters.Add(TestLib.Chapter("/" + c, "Ch. " + c, c, read: c % 3 == 0, page: c % 7, version: 1, modified: 100, order: c));
                if (c % 3 == 0) manga.History.Add(new BackupHistory { Url = "/" + c, LastRead = 1_700_000_000_000 + c });
            }
            backup.BackupManga.Add(manga);
        }
        for (var i = 0; i < Merges; i++)
        {
            var parent = TestLib.Manga(6969, "/t/" + i, "Merged " + i, version: 1, modified: 100);
            parent.Favorite = true;
            parent.MergedMangaReferences.Add(new BackupMergedMangaReference { MangaSourceId = 6969, MangaUrl = "/t/" + i, MergeUrl = "/t/" + i, ChapterPriority = -1 });
            parent.MergedMangaReferences.Add(new BackupMergedMangaReference { MangaSourceId = Alpha, MangaUrl = "/t/" + i, MergeUrl = "/t/" + i, IsInfoManga = true });
            parent.MergedMangaReferences.Add(new BackupMergedMangaReference { MangaSourceId = Beta, MangaUrl = "/t/" + i, MergeUrl = "/t/" + i, ChapterPriority = 1 });
            backup.BackupManga.Add(parent);
        }
        await big.Backups.RestoreAsync(new MemoryStream(Google.Protobuf.MessageExtensions.ToByteArray(backup)));
        Assert.Equal(Chapters, await big.Count("SELECT COUNT(*) FROM chapter"));
        var rows = await big.Rows();
        var kept = await big.InBackup();
        var library = (await big.Store.GetLibraryAsync()).Select(e => (e.Title, e.UnreadCount, e.ChapterCount, e.LastReadAt)).ToList();
        var log = TestContext.Current.TestOutputHelper!;

        var made = await big.Backup();
        var watch = System.Diagnostics.Stopwatch.StartNew();
        var ids = new List<long>();
        foreach (var parent in await big.Merges.CandidatesAsync()) ids.Add((await big.Merges.ConvertAsync(parent, made)).MangaId);
        log.WriteLine($"{Merges} merged titles of {Titles} with {Chapters} chapters converted in {watch.ElapsedMilliseconds} ms");
        Assert.Equal(Merges, ids.Distinct().Count());
        Assert.Equal(0, await big.Count("SELECT COUNT(*) FROM manga WHERE source = 6969"));
        watch.Restart();
        var after = await big.Store.GetLibraryAsync();
        log.WriteLine($"library read in {watch.ElapsedMilliseconds} ms");
        Assert.Equal(library, after.Select(e => (e.Title, e.UnreadCount, e.ChapterCount, e.LastReadAt)));
        watch.Restart();
        await big.Store.GetHistoryAsync(500);
        await big.Store.GetUpdatesAsync(500);
        log.WriteLine($"history and updates read in {watch.ElapsedMilliseconds} ms");
        Assert.Equal(kept, await big.InBackup());
        made = await big.Backup();
        watch.Restart();
        foreach (var id in ids) Assert.Equal(ConversionOutcome.Done, (await big.Merges.RevertAsync(id, made)).Outcome);
        log.WriteLine($"put back in {watch.ElapsedMilliseconds} ms");
        Assert.Equal(rows, await big.Rows());
        await big.CheckSound();
    }

    private sealed class Shelf : ISourceRegistry
    {
        private readonly Dictionary<long, Book> books = [];

        public Book this[long id] => books[id];
        public Book Add(long id, string name) => books[id] = new Book(id, name);
        public void Return(Book book) => books[book.Id] = book;
        public Book Remove(long id)
        {
            books.Remove(id, out var book);
            return book!;
        }

        public IReadOnlyList<ISource> All => [.. books.Values];
        public ISource? Get(long sourceId) => books.GetValueOrDefault(sourceId);
        public bool IsReadable(long sourceId) => books.ContainsKey(sourceId);
        public string DisplayName(long sourceId) => sourceId switch { Alpha => "Alpha", Beta => "Beta", _ => sourceId.ToString() };
    }

    private sealed class Book(long id, string name) : ISource
    {
        public IReadOnlyList<SChapter> Chapters { get; set; } = [];
        public SManga? Details { get; set; }
        public Exception? Failure { get; set; }
        public long Id => id;
        public string Name => name;
        public string Lang => "en";
        public bool SupportsLatest => false;
        public Task<IReadOnlyList<FilterSpec>> GetFiltersAsync(CancellationToken ct = default) => throw new NotSupportedException();
        public Task<MangasPage> GetPopularAsync(int page, CancellationToken ct = default) => throw new NotSupportedException();
        public Task<MangasPage> GetLatestAsync(int page, CancellationToken ct = default) => throw new NotSupportedException();
        public Task<MangasPage> SearchAsync(SearchQuery query, int page, CancellationToken ct = default) => throw new NotSupportedException();
        public Task<SManga> GetMangaDetailsAsync(string mangaUrl, CancellationToken ct = default) => Task.FromResult(Details ?? new SManga(mangaUrl, name + " title"));
        public Task<IReadOnlyList<SChapter>> GetChapterListAsync(string mangaUrl, CancellationToken ct = default) => Failure is { } failure ? Task.FromException<IReadOnlyList<SChapter>>(failure) : Task.FromResult(Chapters);
        public Task<IReadOnlyList<PageRef>> GetPageListAsync(string chapterUrl, bool refresh = false, CancellationToken ct = default) => throw new NotSupportedException();
        public HttpRequestMessage CreateImageRequest(Uri url) => new(HttpMethod.Get, url);
        public Uri WebUrl(string mangaUrl) => new("https://books.test" + mangaUrl);
    }

    private sealed class NoImages : IImageCache
    {
        public Task<string> GetFileAsync(ImageRequest image, ImagePriority priority, CancellationToken ct = default) => throw new HttpRequestException("no network in this test");
        public void Prefetch(IEnumerable<ImageRequest> images) { }
        public void Invalidate(ImageRequest request) { }
    }
}
