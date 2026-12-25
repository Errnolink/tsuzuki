using System.Collections.Concurrent;
using Tsuzuki.Core.Downloads;
using Tsuzuki.Core.Images;
using Tsuzuki.Core.Library;
using Tsuzuki.Core.Merging.Graph;
using Tsuzuki.Core.Sources;
using Tsuzuki.Core.Storage;
using Xunit;

namespace Tsuzuki.Core.Tests;

public sealed class MergeCoverSourceTests
{
    private const string Shared = "https://covers.test/shared.jpg";

    private static MergedRef Part(long source) => new(source, "/t", false, 0);

    private static SManga Manga(string name, string? cover = null) =>
        new("/t", name) { Description = name + " text", ThumbnailUrl = cover ?? $"https://covers.test/{name}.jpg", Initialized = true };

    private static async Task<long> Merged(MergeStoreRig rig, string? cover = null)
    {
        long first = 0;
        long parent = 0;
        foreach (var (source, name) in new[] { (11L, "Alpha"), (22L, "Beta") })
        {
            var id = await rig.Store.UpsertFromSourceAsync(source, Manga(name, cover));
            await rig.Store.SyncChaptersFromSourceAsync(id, [new SChapter("/" + name, name) { ChapterNumber = source }]);
            if (first != 0)
            {
                parent = await rig.MergeOld(first, id);
                continue;
            }
            first = id;
            await rig.Store.SetFavoriteAsync(id, true);
            var chapter = Assert.Single(await rig.Store.GetChaptersAsync(id));
            await rig.Store.SetChapterProgressAsync(chapter.ChapterId, 2, false);
        }
        return parent;
    }

    private static async Task<List<(string? Cover, long From, long Source)>> Everywhere(MergeStoreRig rig, long id)
    {
        var library = Assert.Single(await rig.Store.GetLibraryAsync());
        var details = (await rig.Store.GetMangaAsync(id))!;
        var name = Assert.Single(await rig.Store.GetTitlesAsync());
        var history = Assert.Single(await rig.Store.GetHistoryAsync(9));
        var going = Assert.Single(await rig.Store.GetContinueReadingAsync(9));
        var updates = await rig.Store.GetUpdatesAsync(9);
        Assert.Equal(2, updates.Count);
        return [.. new[]
        {
            (library.ThumbnailUrl, library.CoverSource, library.Source), (details.ThumbnailUrl, details.CoverSource, details.Source),
            (name.ThumbnailUrl, name.CoverSource, name.Source), (history.ThumbnailUrl, history.CoverSource, history.Source),
            (going.ThumbnailUrl, going.CoverSource, going.Source),
        }.Concat(updates.Select(u => (u.ThumbnailUrl, u.CoverSource, u.Source))).Distinct()];
    }

    [Fact]
    public async Task A_cover_goes_with_the_source_it_comes_from()
    {
        using var rig = new MergeStoreRig();
        await Merged(rig);
        var title = await rig.Convert();
        var merges = new SqliteMergeEditor(rig.Db, rig.Store);
        Assert.Equal([("https://covers.test/Alpha.jpg", 11, 11)], await Everywhere(rig, title));

        await merges.SetInfoSourceAsync(title, Part(22));
        Assert.Equal([("https://covers.test/Beta.jpg", 22, 11)], await Everywhere(rig, title));
        var own = (await rig.Merges.OwnListingAsync(title))!;
        Assert.Equal((11L, "Alpha", "https://covers.test/Alpha.jpg"), (own.Source, own.Title, own.ThumbnailUrl));

        await merges.SetInfoSourceAsync(title, Part(11));
        Assert.Equal([("https://covers.test/Alpha.jpg", 11, 11)], await Everywhere(rig, title));
    }

    [Fact]
    public async Task A_picture_two_sources_share_goes_with_the_main_source()
    {
        using var rig = new MergeStoreRig();
        await Merged(rig, Shared);
        var title = await rig.Convert();
        Assert.Equal([(Shared, 11, 11)], await Everywhere(rig, title));
        await new SqliteMergeEditor(rig.Db, rig.Store).SetInfoSourceAsync(title, Part(22));
        Assert.Equal([(Shared, 22, 11)], await Everywhere(rig, title));
    }

    [Theory]
    [InlineData(true)]
    [InlineData(false)]
    public async Task A_title_that_is_not_converted_asks_as_before(bool on)
    {
        using var rig = new MergeStoreRig(on);
        var parent = await Merged(rig);
        await new SqliteMergeEditor(rig.Db, rig.Store).SetInfoSourceAsync(parent, Part(22));
        var shown = await Everywhere(rig, parent);
        Assert.Equal(("https://covers.test/Beta.jpg", OriginKey.MergedSource, OriginKey.MergedSource), shown[0]);
        Assert.All(shown, cover => Assert.Equal(cover.Source, cover.From));
        Assert.Null(await rig.Merges.OwnListingAsync(parent));
        Assert.Equal(11, await DownloadedWith(rig, parent));
    }

    [Fact]
    public async Task A_download_takes_the_cover_from_its_own_source()
    {
        using var rig = new MergeStoreRig();
        await Merged(rig);
        var title = await rig.Convert();
        Assert.Equal(11, await DownloadedWith(rig, title));
        await new SqliteMergeEditor(rig.Db, rig.Store).SetInfoSourceAsync(title, Part(22));
        Assert.Equal(22, await DownloadedWith(rig, title));
    }

    private static async Task<long> DownloadedWith(MergeStoreRig rig, long id)
    {
        var images = new Images(rig.Folder);
        var manga = (await rig.Store.GetMangaAsync(id))!;
        var chapter = (await rig.Store.GetChaptersAsync(id)).Single(c => c.Source == 11);
        var root = Path.Combine(rig.Folder, "downloads", Guid.NewGuid().ToString("N"));
        await new ChapterDownloader(images, images, new DownloadEnvironment { PageRetryDelay = TimeSpan.FromMilliseconds(1) })
            .DownloadAsync(new ChapterJob(manga, chapter, new Source(), Path.Combine("Alpha", "One.cbz"), []), root, new Progress<(int, int)>(), CancellationToken.None);
        return Assert.Single(images.Asked, image => image.Url.Host == "covers.test").Source;
    }

    private sealed class Images(string folder) : IImageCache
    {
        public ConcurrentQueue<ImageRequest> Asked { get; } = new();

        public async Task<string> GetFileAsync(ImageRequest image, ImagePriority priority, CancellationToken ct = default)
        {
            Asked.Enqueue(image);
            var path = Path.Combine(folder, Guid.NewGuid().ToString("N") + ".img");
            await File.WriteAllBytesAsync(path, [0xFF, 0xD8, 0xFF, 0xE0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0xFF, 0xD9], ct);
            return path;
        }

        public void Prefetch(IEnumerable<ImageRequest> images)
        {
        }

        public void Invalidate(ImageRequest request)
        {
        }
    }

    private sealed class Source : ISource
    {
        public long Id => 11;
        public string Name => "Eleven";
        public string Lang => "en";
        public bool SupportsLatest => false;

        public Task<IReadOnlyList<FilterSpec>> GetFiltersAsync(CancellationToken ct = default) => throw new NotSupportedException();
        public Task<MangasPage> GetPopularAsync(int page, CancellationToken ct = default) => throw new NotSupportedException();
        public Task<MangasPage> GetLatestAsync(int page, CancellationToken ct = default) => throw new NotSupportedException();
        public Task<MangasPage> SearchAsync(SearchQuery query, int page, CancellationToken ct = default) => throw new NotSupportedException();
        public Task<SManga> GetMangaDetailsAsync(string mangaUrl, CancellationToken ct = default) => throw new NotSupportedException();
        public Task<IReadOnlyList<SChapter>> GetChapterListAsync(string mangaUrl, CancellationToken ct = default) => throw new NotSupportedException();
        public Task<IReadOnlyList<PageRef>> GetPageListAsync(string chapterUrl, bool refresh = false, CancellationToken ct = default) =>
            Task.FromResult<IReadOnlyList<PageRef>>([new PageRef(0, new Uri("https://pages.test/1.jpg"), "1")]);
        public HttpRequestMessage CreateImageRequest(Uri url) => new(HttpMethod.Get, url);
        public Uri WebUrl(string mangaUrl) => new("https://eleven.test" + mangaUrl);
    }
}
