using Tsuzuki.Core.Sources;

namespace Tsuzuki.App.Dev;

public sealed class DownSource : ISource
{
    public long Id => 900100900101;
    public string Name => "Closed shelf";
    public string Lang => "en";
    public bool SupportsLatest => false;
    public Task<IReadOnlyList<FilterSpec>> GetFiltersAsync(CancellationToken ct = default) => throw new NotSupportedException();
    public Task<MangasPage> GetPopularAsync(int page, CancellationToken ct = default) => throw new NotSupportedException();
    public Task<MangasPage> GetLatestAsync(int page, CancellationToken ct = default) => throw new NotSupportedException();
    public Task<MangasPage> SearchAsync(SearchQuery query, int page, CancellationToken ct = default) => throw new HttpRequestException("closed");
    public Task<SManga> GetMangaDetailsAsync(string mangaUrl, CancellationToken ct = default) => throw new NotSupportedException();
    public Task<IReadOnlyList<SChapter>> GetChapterListAsync(string mangaUrl, CancellationToken ct = default) => throw new NotSupportedException();
    public Task<IReadOnlyList<PageRef>> GetPageListAsync(string chapterUrl, bool refresh = false, CancellationToken ct = default) => throw new NotSupportedException();
    public HttpRequestMessage CreateImageRequest(Uri url) => throw new NotSupportedException();
    public Uri WebUrl(string mangaUrl) => throw new NotSupportedException();
}
