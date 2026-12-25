using System.Text.Json;
using Tsuzuki.Core.Sources;

namespace Tsuzuki.App.Dev;

public sealed record SampleTitle(string Url, string Title, string Author, string Artist, string Description, string[] Genres, MangaStatus Status, string Cover, int Chapters, string Category);

public sealed class SampleSource(string root) : ISource
{
    public const long SourceId = 900100900100;
    private const int PageSize = 40;
    private static readonly string[] Groups = ["Paper Lantern", "Harbour Scans"];

    private readonly SampleTitle[] titles = JsonSerializer.Deserialize<SampleTitle[]>(File.ReadAllText(Path.Combine(root, "titles.json")), JsonSerializerOptions.Web)!;
    private readonly string[] pages = [.. Directory.EnumerateFiles(Path.Combine(root, "pages"), "*.png").Order()];

    public IReadOnlyList<SampleTitle> Titles => titles;
    public long Id => SourceId;
    public string Name => "Sample shelf";
    public string Lang => "en";
    public bool SupportsLatest => true;

    public Task<IReadOnlyList<FilterSpec>> GetFiltersAsync(CancellationToken ct = default) => Task.FromResult<IReadOnlyList<FilterSpec>>(
    [
        new("sort", "Sort by", FilterKind.Select, Options("Popularity", "Latest update", "Title")),
        new("author", "Author", FilterKind.Text, []),
        new("status", "Status", FilterKind.Multi, Options("Ongoing", "Completed", "On hiatus")),
        new("genre", "Genres", FilterKind.TriState, [.. titles.SelectMany(t => t.Genres).Distinct().Order().Select(g => new FilterOption(g, g))]),
    ]);

    private static IReadOnlyList<FilterOption> Options(params string[] labels) => [.. labels.Select(l => new FilterOption(l, l))];

    public Task<MangasPage> GetPopularAsync(int page, CancellationToken ct = default) => Task.FromResult(Page(Mixed(), page));

    private IEnumerable<SampleTitle> Mixed() =>
        titles.Select((title, i) => (title, at: i < SampleLibrary.InLibrary ? i : (i - SampleLibrary.InLibrary) * 1.7 + 0.5)).OrderBy(p => p.at).Select(p => p.title);

    public Task<MangasPage> GetLatestAsync(int page, CancellationToken ct = default) => Task.FromResult(Page(titles.Reverse(), page));

    public Task<MangasPage> SearchAsync(SearchQuery query, int page, CancellationToken ct = default) =>
        Task.FromResult(Page(titles.Where(t => t.Title.Contains(query.Text, StringComparison.CurrentCultureIgnoreCase)), page));

    public Task<SManga> GetMangaDetailsAsync(string mangaUrl, CancellationToken ct = default) =>
        Task.FromResult(Manga(titles.First(t => t.Url == mangaUrl)));

    public Task<IReadOnlyList<SChapter>> GetChapterListAsync(string mangaUrl, CancellationToken ct = default)
    {
        var title = titles.First(t => t.Url == mangaUrl);
        var now = DateTimeOffset.UtcNow;
        return Task.FromResult<IReadOnlyList<SChapter>>([.. Enumerable.Range(1, title.Chapters).Reverse().Select(n => new SChapter($"{mangaUrl}/{n}", $"Chapter {n}")
        {
            ChapterNumber = n,
            Scanlator = Groups[n % 7 == 0 ? 1 : 0],
            DateUpload = now.AddDays(-7 * (title.Chapters - n)).ToUnixTimeMilliseconds(),
            PageCount = pages.Length,
        })]);
    }

    public Task<IReadOnlyList<PageRef>> GetPageListAsync(string chapterUrl, bool refresh = false, CancellationToken ct = default) =>
        Task.FromResult<IReadOnlyList<PageRef>>([.. pages.Select((p, i) => new PageRef(i, new Uri(p), $"{chapterUrl}#{i}"))]);

    public HttpRequestMessage CreateImageRequest(Uri url) => new(HttpMethod.Get, url);

    public Uri WebUrl(string mangaUrl) => new("https://example.invalid" + mangaUrl);

    public SManga Manga(SampleTitle t) => new(t.Url, t.Title)
    {
        Author = t.Author,
        Artist = t.Artist,
        Description = t.Description,
        Genres = t.Genres,
        Status = t.Status,
        ThumbnailUrl = new Uri(Path.Combine(root, "covers", t.Cover)).AbsoluteUri,
        Initialized = true,
    };

    private MangasPage Page(IEnumerable<SampleTitle> from, int page)
    {
        var all = from.ToList();
        return new([.. all.Skip((page - 1) * PageSize).Take(PageSize).Select(Manga)], all.Count > page * PageSize);
    }
}
