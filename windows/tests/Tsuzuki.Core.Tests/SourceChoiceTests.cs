using Tsuzuki.Core.Library;
using Tsuzuki.Core.Sources;
using Xunit;

namespace Tsuzuki.Core.Tests;

public sealed class SourceChoiceTests
{
    private static string[] Listed(string[] languages, params (string Name, string Lang)[] sources) =>
        [.. SourceLanguages.Visible([.. sources.Select((s, i) => (ISource)new NamedSource(i, s.Name, s.Lang))], languages).Select(s => $"{s.Name} {s.Lang}")];

    [Fact]
    public void An_extension_in_many_languages_lists_only_the_chosen_ones()
    {
        Assert.Equal(["Toons en", "Toons pt-BR"], Listed(["en", "pt"], ("Toons", "de"), ("Toons", "en"), ("Toons", "pt-BR"), ("Toons", "th")));
    }

    [Fact]
    public void An_extension_without_a_chosen_language_stays_listed()
    {
        Assert.Equal(["Toons en", "Lector es"], Listed(["en"], ("Toons", "en"), ("Toons", "de"), ("Lector", "es")));
    }

    [Theory]
    [InlineData("Webtoons.com", true, "Fantasy")]
    [InlineData("Asura Scans", true, "Action", "Manhwa")]
    [InlineData("MangaDex", true, "Long Strip", "Action")]
    [InlineData("MangaDex", false, "Action")]
    [InlineData("Weeb Central", false, "Comedy", "Manga")]
    public void Strips_are_told_from_pages(string source, bool strip, params string[] genres)
    {
        Assert.Equal(strip, StripTitles.Matches(genres, source));
    }

    private sealed record NamedSource(long Id, string Name, string Lang) : ISource
    {
        public bool SupportsLatest => false;
        public Task<IReadOnlyList<FilterSpec>> GetFiltersAsync(CancellationToken ct = default) => throw new NotSupportedException();
        public Task<MangasPage> GetPopularAsync(int page, CancellationToken ct = default) => throw new NotSupportedException();
        public Task<MangasPage> GetLatestAsync(int page, CancellationToken ct = default) => throw new NotSupportedException();
        public Task<MangasPage> SearchAsync(SearchQuery query, int page, CancellationToken ct = default) => throw new NotSupportedException();
        public Task<SManga> GetMangaDetailsAsync(string mangaUrl, CancellationToken ct = default) => throw new NotSupportedException();
        public Task<IReadOnlyList<SChapter>> GetChapterListAsync(string mangaUrl, CancellationToken ct = default) => throw new NotSupportedException();
        public Task<IReadOnlyList<PageRef>> GetPageListAsync(string chapterUrl, bool refresh = false, CancellationToken ct = default) => throw new NotSupportedException();
        public HttpRequestMessage CreateImageRequest(Uri url) => throw new NotSupportedException();
        public Uri WebUrl(string mangaUrl) => throw new NotSupportedException();
    }
}
