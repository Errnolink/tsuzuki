using Tsuzuki.Core.Library;
using Tsuzuki.Core.Sources;
using Tsuzuki.Core.Storage;
using Xunit;

namespace Tsuzuki.Core.Tests;

public class LibraryBehaviourTests
{
    private const long ChildSource = 111;

    private static ChapterRow Row(string url, double number, string? scanlator = null,
        bool read = false, int page = 0, long lastReadAt = 0, int sourceOrder = 0,
        string? externalUrl = null, long dateUpload = 0)
    {
        var id = Interlocked.Increment(ref _ids);
        return new ChapterRow(id, 1, ChildSource, url, "Ch " + number, scanlator, number,
            dateUpload, sourceOrder, read, false, page, null, lastReadAt, externalUrl, Readable: true);
    }

    private static int _ids;

    [Fact]
    public void Chapter_state_uses_the_progressing_copys_page_count_unless_any_copy_is_read()
    {
        var primary = Row("/a", 1) with { PageCount = 8 };
        var start = new ChapterGroup(primary, []);
        Assert.False(start.Read);
        Assert.False(start.InProgress);

        var alternate = Row("/b", 1, page: 11) with { PageCount = 16 };
        var partial = new ChapterGroup(primary, [alternate]);
        Assert.True(partial.InProgress);
        Assert.Equal(11, partial.Resume!.LastPageRead);
        Assert.Equal(16, partial.Resume.PageCount);

        var complete = new ChapterGroup(alternate, [primary with { Read = true }]);
        Assert.True(complete.Read);
        Assert.False(complete.InProgress);
    }

    [Fact]
    public void Continue_goes_back_to_the_copy_left_half_read_after_another_groups_copy_was_finished()
    {
        var groups = ChapterGrouping.Group(new[]
        {
            Row("/a/2", 2, "A", read: true, lastReadAt: 100),
            Row("/b/2", 2, "B", page: 6, lastReadAt: 200),
            Row("/a/3", 3, "A"),
        });

        var start = ChapterGrouping.NextToRead(groups)!.Start(_ => true)!;

        Assert.Equal(("/b/2", 6), (start.Copy.Url, start.Page));
        Assert.Null(start.LeftBehind);
    }

    [Fact]
    public void Finishing_a_later_copy_moves_on_to_the_next_chapter()
    {
        var groups = ChapterGrouping.Group(new[]
        {
            Row("/b/2", 2, "B", page: 6, lastReadAt: 100),
            Row("/a/2", 2, "A", read: true, lastReadAt: 200),
            Row("/a/3", 3, "A"),
        });

        Assert.Equal(3, ChapterGrouping.NextToRead(groups)!.Number);
    }

    [Fact]
    public void A_copy_that_stands_in_for_one_that_cannot_open_names_the_page_left_behind()
    {
        var group = Assert.Single(ChapterGrouping.Group(new[]
        {
            Row("/missing/2", 2, "A", page: 11, lastReadAt: 200) with { Readable = false },
            Row("/b/2", 2, "B"),
        }));

        var start = group.Start(c => c.Readable)!;

        Assert.Equal(("/b/2", 0), (start.Copy.Url, start.Page));
        Assert.Equal(11, start.LeftBehind!.LastPageRead);
        Assert.Null(group.Start(_ => false));
    }

    [Fact]
    public void GroupPrefersInProgressThenLastReadScanlatorThenMostChapters()
    {
        var rows = new[]
        {
            Row("/w/1", 1, "West"),
            Row("/w/2", 2, "West"),
            Row("/d/4", 4, "Doe", read: true, lastReadAt: 900),
            Row("/h/5", 5, "Hachi", page: 4, sourceOrder: 1),
            Row("/d/5", 5, "Doe", sourceOrder: 2),
            Row("/h/6", 6, "Hachi"),
            Row("/d/6", 6, "Doe"),
            Row("/w/7", 7, "West"),
            Row("/e/7", 7, "East"),
        };

        var groups = ChapterGrouping.Group(rows);

        Assert.Equal(new[] { 7d, 6d, 5d, 4d, 2d, 1d }, groups.Select(g => g.Number));
        var five = groups.First(g => g.Number == 5);
        Assert.Equal("Hachi", five.Primary.Scanlator);
        Assert.Equal("Doe", Assert.Single(five.Alternates).Scanlator);
        Assert.True(five.InProgress);
        Assert.Equal("Doe", groups.First(g => g.Number == 6).Primary.Scanlator);
        Assert.Equal("West", groups.First(g => g.Number == 7).Primary.Scanlator);
    }

    [Fact]
    public void PreferredGroupWinsOverProgressAndChapterCount()
    {
        var rows = new[]
        {
            Row("/p/1", 1, "MangaPlus"),
            Row("/p/2", 2, "MangaPlus"),
            Row("/p/3", 3, "MangaPlus", page: 5),
            Row("/f/3", 3, "Fan TL"),
            Row("/p/4", 4, "MangaPlus"),
        };
        ChapterGrouping.PreferredFor = id => id == 42 ? "fan tl" : null;
        try
        {
            Assert.Equal("Fan TL", ChapterGrouping.Group(rows, 42).First(g => g.Number == 3).Primary.Scanlator);
            Assert.Equal("MangaPlus", ChapterGrouping.Group(rows, 7).First(g => g.Number == 3).Primary.Scanlator);
            Assert.Equal("MangaPlus", ChapterGrouping.Group(rows, 42).First(g => g.Number == 4).Primary.Scanlator);
        }
        finally
        {
            ChapterGrouping.PreferredFor = null;
        }
    }

    [Fact]
    public void NextToReadResumesTheUnfinishedChapter()
    {
        var groups = ChapterGrouping.Group(new[]
        {
            Row("/c/5", 5, "A", read: true, lastReadAt: 900),
            Row("/c/4", 4, "A", page: 3, lastReadAt: 1000),
            Row("/c/3", 3, "A"),
            Row("/c/2", 2, "A", read: true),
        });

        Assert.Equal(4, ChapterGrouping.NextToRead(groups)!.Number);
    }

    [Fact]
    public void NextToReadPicksTheNextUnreadAfterTheLastReadChapter()
    {
        var groups = ChapterGrouping.Group(new[]
        {
            Row("/c/6", 6, "A"),
            Row("/c/5", 5, "A", read: true, lastReadAt: 2000),
            Row("/c/4", 4, "A", read: true),
        });

        Assert.Equal(6, ChapterGrouping.NextToRead(groups)!.Number);
    }

    [Fact]
    public void NextToReadStartsAtTheFirstChapterWhenNothingWasRead()
    {
        var groups = ChapterGrouping.Group(new[]
        {
            Row("/c/2", 2, "A"),
            Row("/c/1", 1, "A"),
        });

        Assert.Equal(1, ChapterGrouping.NextToRead(groups)!.Number);
    }

    [Fact]
    public async Task RefreshAsyncOnMergedMangaRefreshesChildrenAndAggregatesCounts()
    {
        var (db, store) = TestLib.NewLibrary();
        try
        {
            var source = new FakeSource(new[]
            {
                new SChapter("/c/1", "1") { ChapterNumber = 1, Scanlator = "A" },
                new SChapter("/c/2", "2") { ChapterNumber = 2, Scanlator = "A" },
            });
            var refresher = new LibraryRefresher(store, new SourceRegistry([source], _ => null));
            var parent = await store.UpsertFromSourceAsync(6969, new SManga("/manga/agg", "Aggregate"));
            var child = await store.UpsertFromSourceAsync(ChildSource, new SManga("/manga/child", "Child"));
            await store.SetFavoriteAsync(parent, true);
            await db.WriteAsync(connection => connection.ExecuteNonQuery(
                "INSERT OR IGNORE INTO merged_ref(parent_id, child_source, child_url, is_info, priority) VALUES ($p, $s, $u, 0, 0)",
                ("$p", parent), ("$s", ChildSource), ("$u", "/manga/child")));

            var first = await refresher.RefreshAsync(parent, includeDetails: false);
            Assert.Equal(new ChapterSyncResult(2, 0, 0), first);

            source.Chapters =
            [
                new SChapter("/c/2", "2") { ChapterNumber = 2, Scanlator = "A" },
                new SChapter("/c/3", "3") { ChapterNumber = 3, Scanlator = "A" },
            ];
            var second = await refresher.RefreshAsync(parent, includeDetails: false);
        Assert.Equal(new ChapterSyncResult(1, 0, 1), second);

            var childChapters = await store.GetChaptersAsync(child);
            Assert.Equal(2, childChapters.Count);
            Assert.Contains(childChapters, c => c.Url == "/c/3");
            Assert.DoesNotContain(childChapters, c => c.Url == "/c/1");
        }
        finally
        {
            db.Dispose();
        }
    }

    [Fact]
    public async Task OneTitleFailingWithAnUnexpectedErrorDoesNotStopTheLibraryUpdate()
    {
        var (db, store) = TestLib.NewLibrary();
        try
        {
            var source = new FakeSource([new SChapter("/c/1", "1") { ChapterNumber = 1 }]) { FailingUrl = "/manga/bad" };
            var refresher = new LibraryRefresher(store, new SourceRegistry([source], _ => null));
            var ids = new List<long>();
            foreach (var url in new[] { "/manga/bad", "/manga/a", "/manga/b", "/manga/c" })
            {
                var id = await store.UpsertFromSourceAsync(ChildSource, new SManga(url, url));
                await store.SetFavoriteAsync(id, true);
                ids.Add(id);
            }

            var result = await refresher.RefreshLibraryAsync(ct: TestContext.Current.CancellationToken);

            Assert.Equal((4, 3, 1), (result.Checked, result.NewChapters, result.Failed));
            Assert.Equal(["/manga/a", "/manga/b", "/manga/c"], result.Titles);
            foreach (var id in ids.Skip(1)) Assert.Single(await store.GetChaptersAsync(id));
        }
        finally
        {
            db.Dispose();
        }
    }

    [Fact]
    public async Task AskingWhileACheckRunsWaitsForItsResult()
    {
        var (db, store) = TestLib.NewLibrary();
        using var database = db;
        var hold = new TaskCompletionSource();
        var source = new FakeSource([new SChapter("/c/1", "1") { ChapterNumber = 1 }]) { Hold = hold.Task };
        var refresher = new LibraryRefresher(store, new SourceRegistry([source], _ => null));
        await store.SetFavoriteAsync(await store.UpsertFromSourceAsync(ChildSource, new SManga("/manga/a", "a")), true);

        var timer = refresher.RefreshLibraryAsync(ct: TestContext.Current.CancellationToken);
        var button = refresher.RefreshLibraryAsync(ct: TestContext.Current.CancellationToken);
        hold.SetResult();

        Assert.Equal(1, (await timer).Checked);
        Assert.Equal(1, (await button).Checked);
    }

    [Fact]
    public void AChapterFinishedInOneCopyAndLaterOpenedInAnotherIsNotFinished()
    {
        var done = Row("/h/5", 5, "Hachi", read: true, page: 20, lastReadAt: 100);
        var again = ChapterGrouping.Group([done, Row("/d/5", 5, "Doe", page: 4, lastReadAt: 900)]).Single();
        Assert.True(again.Read);
        Assert.False(again.Finished);
        Assert.Equal(4, again.Start(_ => true)!.Page);
        Assert.True(ChapterGrouping.Group([done, Row("/d/5", 5, "Doe")]).Single().Finished);
    }

    private sealed class FakeSource(SChapter[] chapters) : ISource
    {
        public SChapter[] Chapters = chapters;

        public long Id => ChildSource;
        public string Name => "Fake";
        public string Lang => "en";
        public bool SupportsLatest => false;

        public Task<IReadOnlyList<FilterSpec>> GetFiltersAsync(CancellationToken ct = default) =>
            throw new NotSupportedException();

        public Task<MangasPage> GetPopularAsync(int page, CancellationToken ct = default) =>
            throw new NotSupportedException();

        public Task<MangasPage> GetLatestAsync(int page, CancellationToken ct = default) =>
            throw new NotSupportedException();

        public Task<MangasPage> SearchAsync(SearchQuery query, int page, CancellationToken ct = default) =>
            throw new NotSupportedException();

        public Task<SManga> GetMangaDetailsAsync(string mangaUrl, CancellationToken ct = default) =>
            throw new NotSupportedException();

        public Task Hold = Task.CompletedTask;

        public async Task<IReadOnlyList<SChapter>> GetChapterListAsync(string mangaUrl, CancellationToken ct = default)
        {
            await Hold;
            return mangaUrl == FailingUrl ? throw new FormatException("unparseable publish date") : Chapters;
        }

        public string? FailingUrl;

        public Task<IReadOnlyList<PageRef>> GetPageListAsync(string chapterUrl, bool refresh = false, CancellationToken ct = default) =>
            throw new NotSupportedException();

        public HttpRequestMessage CreateImageRequest(Uri url) => new(HttpMethod.Get, url);

        public Uri WebUrl(string mangaUrl) => throw new NotSupportedException();
    }
}
