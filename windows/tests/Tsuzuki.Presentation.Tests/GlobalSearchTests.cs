using Tsuzuki.Core.Sources;
using Tsuzuki.Presentation;
using Xunit;

namespace Tsuzuki.Presentation.Tests;

public sealed class GlobalSearchTests
{
    [Fact]
    public async Task One_broken_source_does_not_hide_what_the_others_found()
    {
        var answers = new List<SourceAnswer>();
        var finished = await new GlobalSearch().RunAsync("moon",
        [
            new Fake(1, (_, _) => throw new HttpRequestException("down")),
            new Fake(2, (_, _) => Found("/a", "/a", "/b")),
            new Fake(3, (_, _) => Found()),
        ], answers.Add);

        Assert.True(finished);
        var byId = answers.ToDictionary(a => a.Source.Id);
        Assert.Equal(SourceAnswerState.Failed, byId[1].State);
        Assert.Equal(["/a", "/b"], byId[2].Mangas.Select(m => m.Url));
        Assert.Equal(SourceAnswerState.Nothing, byId[3].State);
    }

    [Fact]
    public async Task A_late_answer_to_the_old_words_never_lands_in_the_new_search()
    {
        var slow = new TaskCompletionSource<MangasPage>();
        var search = new GlobalSearch();
        var answers = new List<string>();
        var source = new Fake(1, (text, _) => text == "old" ? slow.Task : Found("/new"));
        var old = search.RunAsync("old", [source], a => answers.AddRange(a.Mangas.Select(m => m.Url)));
        var current = search.RunAsync("new", [source], a => answers.AddRange(a.Mangas.Select(m => m.Url)));
        slow.SetResult(new MangasPage([new SManga("/old", "Old")], false));

        Assert.False(await old);
        Assert.True(await current);
        Assert.Equal(["/new"], answers);
    }

    [Fact]
    public async Task A_source_that_never_answers_is_reported_instead_of_blocking_the_page()
    {
        var answers = new List<SourceAnswer>();
        await new GlobalSearch(atOnce: 1, patience: TimeSpan.FromMilliseconds(50)).RunAsync("moon",
        [
            new Fake(1, (_, _) => new TaskCompletionSource<MangasPage>().Task),
            new Fake(2, (_, _) => Found("/a")),
        ], answers.Add);

        Assert.Equal([(1L, SourceAnswerState.Failed), (2L, SourceAnswerState.Found)], answers.Select(a => (a.Source.Id, a.State)));
    }

    private static Task<MangasPage> Found(params string[] urls) =>
        Task.FromResult(new MangasPage([.. urls.Select(u => new SManga(u, u))], false));

    private sealed class Fake(long id, Func<string, CancellationToken, Task<MangasPage>> answer) : ISource
    {
        public long Id => id;
        public string Name => "Source " + id;
        public string Lang => "en";
        public bool SupportsLatest => false;
        public Task<IReadOnlyList<FilterSpec>> GetFiltersAsync(CancellationToken ct = default) => throw new NotSupportedException();
        public Task<MangasPage> GetPopularAsync(int page, CancellationToken ct = default) => throw new NotSupportedException();
        public Task<MangasPage> GetLatestAsync(int page, CancellationToken ct = default) => throw new NotSupportedException();
        public Task<MangasPage> SearchAsync(SearchQuery query, int page, CancellationToken ct = default) => answer(query.Text, ct);
        public Task<SManga> GetMangaDetailsAsync(string mangaUrl, CancellationToken ct = default) => throw new NotSupportedException();
        public Task<IReadOnlyList<SChapter>> GetChapterListAsync(string mangaUrl, CancellationToken ct = default) => throw new NotSupportedException();
        public Task<IReadOnlyList<PageRef>> GetPageListAsync(string chapterUrl, bool refresh = false, CancellationToken ct = default) => throw new NotSupportedException();
        public HttpRequestMessage CreateImageRequest(Uri url) => throw new NotSupportedException();
        public Uri WebUrl(string mangaUrl) => throw new NotSupportedException();
    }
}
