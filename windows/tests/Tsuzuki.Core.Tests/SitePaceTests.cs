using System.Net;
using System.Net.Http.Headers;
using System.Net.Sockets;
using System.Text;
using System.Text.Json;
using System.Text.RegularExpressions;
using Tsuzuki.Core.Extensions;
using Tsuzuki.Core.Sources;
using Tsuzuki.Core.Sources.MangaDex;
using Tsuzuki.Core.Tests.Sources;
using Tsuzuki.Core.Tracking;
using Xunit;

namespace Tsuzuki.Core.Tests;

[Collection("MangaDexLinkFeed")]
public sealed partial class SitePaceTests : IAsyncLifetime
{
    private const string MangaDex = "api.mangadex.org";
    private const string MangaUpdates = "api.mangaupdates.com";
    private const string AniList = "graphql.anilist.co";
    private const string Kitsu = "kitsu.app";
    private const int Titles = 40;
    private const long OtherSite = 123;

    private static readonly long FrenchMangaDex = MangaDexIds.For("fr");

    private readonly StepClock clock = new();
    private readonly Sites sites;
    private Engine engine = null!;

    public SitePaceTests() => sites = new Sites(clock);

    private static CancellationToken Ct => TestContext.Current.CancellationToken;

    private ISource Browsing => engine.Sources.Get(MangaDexIds.For("en"))!;

    private static string Uuid(int n) => $"58be6aa6-06cb-4ca5-bd20-{n:x12}";

    public async ValueTask InitializeAsync()
    {
        MangaDexLinkFeed.Clear();
        var root = Path.Combine(TestLib.TempRoot, Guid.NewGuid().ToString("N"));
        Directory.CreateDirectory(Path.Combine(root, "extensions"));
        await File.WriteAllTextAsync(Path.Combine(root, "extensions", "installed.json"), JsonSerializer.Serialize(
            new List<InstalledExtension> { Extension("dex", FrenchMangaDex, "https://mangadex.org"), Extension("other", OtherSite, "https://other.example") },
            ExtensionJson.Default.ListInstalledExtension), Ct);
        engine = await EngineFactory.OpenAsync(
            new AppPaths(root),
            new EngineOptions(DataSaver: false, TrackerCredentials: new Vault(clock), TrackerApps: new TrackerApps("4242", null), TestHubPort: FreePort(), TestSites: sites, TestClock: clock));
    }

    public async ValueTask DisposeAsync()
    {
        MangaDexLinkFeed.Clear();
        await engine.Extensions.DisposeAsync();
    }

    [Fact]
    public async Task Browsing_and_the_linker_together_never_send_more_than_mangadex_allows_in_any_second()
    {
        await FillLibraryAsync();
        var run = LinkEverythingAsync();
        var pages = Enumerable.Range(1, 30).Select(page => Browsing.GetPopularAsync(page, Ct)).ToList();
        var chapters = Enumerable.Range(900, 10).Select(n => Browsing.GetPageListAsync("/chapter/" + Uuid(n), ct: Ct)).ToList();

        await clock.RunAsync(Task.WhenAll([run, .. pages, .. chapters]));

        Assert.Equal(Titles, sites.To(MangaDex).Count(r => r.Path.StartsWith("/manga/", StringComparison.Ordinal)));
        Assert.Equal(30 + 10 + Titles, sites.To(MangaDex).Count);
        Assert.InRange(sites.MostInAny(MangaDex, TimeSpan.FromSeconds(1)), 4, 5);
    }

    [Fact]
    public async Task A_page_opened_during_a_linking_run_is_answered_without_waiting()
    {
        await FillLibraryAsync();
        var run = LinkEverythingAsync();
        for (var i = 0; i < 5; i++)
        {
            await clock.RunUntilAsync(() => sites.To(MangaDex).Count >= 3 + i * 5);
            var opened = clock.GetUtcNow();

            await StepClock.WhileItStandsAsync(Browsing.GetMangaDetailsAsync("/manga/" + Uuid(500 + i), Ct));
            await StepClock.WhileItStandsAsync(Browsing.GetChapterListAsync("/manga/" + Uuid(500 + i), Ct));

            Assert.Equal(opened, clock.GetUtcNow());
            Assert.False(run.IsCompleted);
        }
        await clock.RunAsync(run);
        Assert.InRange(sites.MostInAny(MangaDex, TimeSpan.FromSeconds(1)), 1, 5);
    }

    [Fact]
    public async Task What_the_reader_opens_overtakes_waiting_background_requests_and_the_rest_keep_their_order()
    {
        var background = new List<Task>();
        using (RequestOrder.Background())
        {
            background.AddRange(Enumerable.Range(1, 6).Select(page => Browsing.GetPopularAsync(page, Ct)));
        }
        var reader = Enumerable.Range(11, 6).Select(page => Browsing.GetPopularAsync(page, Ct)).ToList();

        await clock.RunAsync(Task.WhenAll([.. background, .. reader]));

        Assert.Equal([1, 2, 11, 12, 13, 14, 15, 16, 3, 4, 5, 6], sites.To(MangaDex).OrderBy(r => r.At).ThenBy(r => r.Page).Select(r => r.Page));
    }

    [Fact]
    public async Task A_pause_mangadex_asks_for_holds_every_request_to_it_and_no_other_site()
    {
        sites.Refuse(MangaDex, TimeSpan.FromSeconds(30));
        var asked = clock.GetUtcNow();
        var first = Browsing.GetPopularAsync(1, Ct);
        await clock.SettleAsync();
        var second = Browsing.GetPopularAsync(2, Ct);
        await FillLibraryAsync(1);
        var run = LinkEverythingAsync();
        await clock.SettleAsync();
        Assert.Single(sites.To(MangaDex));

        await StepClock.WhileItStandsAsync(engine.Tracking.Tracker(TrackerIds.MangaUpdates)!.SearchAsync("yotsuba", Ct));
        Assert.Equal(asked, clock.GetUtcNow());

        await clock.RunAsync(Task.WhenAll(first, second, run));
        var after = sites.To(MangaDex).Skip(1).ToList();
        Assert.Equal(3, after.Count);
        Assert.All(after, r => Assert.True(r.At - asked >= TimeSpan.FromSeconds(30), $"asked again after {r.At - asked}"));
        Assert.Equal([1, 2], after.OrderBy(r => r.At).ThenBy(r => r.Page).Take(2).Select(r => r.Page));
    }

    [Fact]
    public async Task A_long_pause_is_said_at_once_and_nothing_is_sent_until_it_is_over()
    {
        sites.Refuse(MangaDex, TimeSpan.FromMinutes(20));
        var asked = clock.GetUtcNow();

        var busy = await Assert.ThrowsAsync<SiteBusyException>(() => clock.RunAsync(Browsing.GetPopularAsync(1, Ct)));
        Assert.True(busy.Until - asked >= TimeSpan.FromMinutes(20));
        await Assert.ThrowsAsync<SiteBusyException>(() => clock.RunAsync(Browsing.GetPopularAsync(1, Ct)));
        Assert.Equal(asked, clock.GetUtcNow());
        Assert.Single(sites.To(MangaDex));

        clock.Advance(TimeSpan.FromMinutes(21));
        await clock.RunAsync(Browsing.GetPopularAsync(1, Ct));
        Assert.Equal(2, sites.To(MangaDex).Count);
    }

    [Theory]
    [InlineData(TrackerIds.MangaUpdates, MangaUpdates, 2, 20)]
    [InlineData(TrackerIds.Kitsu, Kitsu, 3, 12)]
    public async Task A_password_tracker_is_asked_slowly_and_gets_the_pause_it_asks_for(int id, string host, int inASecond, int inTenSeconds)
    {
        var tracker = engine.Tracking.Tracker(id)!;
        await clock.RunAsync(Task.WhenAll(Enumerable.Range(0, 60).Select(_ => tracker.SearchAsync("yotsuba", Ct))));
        Assert.InRange(sites.MostInAny(host, TimeSpan.FromSeconds(1)), 1, inASecond);
        Assert.InRange(sites.MostInAny(host, TimeSpan.FromSeconds(10)), 1, inTenSeconds);

        sites.Refuse(host, TimeSpan.FromSeconds(45));
        var before = sites.To(host).Count;
        await clock.RunAsync(Task.WhenAll(tracker.SearchAsync("yotsuba", Ct), tracker.SearchAsync("dandadan", Ct)));
        var refused = sites.To(host)[before];
        Assert.Equal(before + 3, sites.To(host).Count);
        // What left together with the refused one was on its way already.
        var after = sites.To(host).Skip(before + 1).Where(r => r.At > refused.At).ToList();
        Assert.NotEmpty(after);
        Assert.All(after, r => Assert.True(r.At - refused.At >= TimeSpan.FromSeconds(45), $"asked again after {r.At - refused.At}"));
    }

    [Fact]
    public async Task A_tracker_search_during_a_linking_run_is_answered_without_waiting()
    {
        sites.Links = """{"al":"30013"}""";
        await FillLibraryAsync();
        var run = LinkEverythingAsync();
        await clock.RunUntilAsync(() => sites.To(AniList).Count >= 10);
        var opened = clock.GetUtcNow();

        await StepClock.WhileItStandsAsync(engine.Tracking.Tracker(TrackerIds.AniList)!.SearchAsync("yotsuba", Ct));

        Assert.Equal(opened, clock.GetUtcNow());
        Assert.False(run.IsCompleted);
        await clock.RunAsync(run);
        Assert.Equal(Titles + 1, sites.To(AniList).Count);
        Assert.InRange(sites.MostInAny(AniList, TimeSpan.FromMinutes(1)), 20, 30);
    }

    [Theory]
    [InlineData(TrackerIds.MangaUpdates)]
    [InlineData(TrackerIds.Kitsu)]
    public async Task A_password_tracker_answers_the_reader_before_the_background(int id)
    {
        var tracker = engine.Tracking.Tracker(id)!;
        List<Task> background = [];
        using (RequestOrder.Background())
        {
            background.AddRange(Enumerable.Range(0, 20).Select(_ => tracker.SearchAsync("behind", Ct)));
        }
        await clock.SettleAsync();
        var opened = clock.GetUtcNow();

        await StepClock.WhileItStandsAsync(tracker.SearchAsync("yotsuba", Ct));

        Assert.Equal(opened, clock.GetUtcNow());
        Assert.Contains(background, t => !t.IsCompleted);
        await clock.RunAsync(Task.WhenAll(background));
    }

    [Fact]
    public async Task A_chapter_opened_while_its_download_waits_does_not_wait_with_the_download()
    {
        Task download;
        using (RequestOrder.Background())
        {
            download = Task.WhenAll(Enumerable.Range(1, 40).Select(n => Browsing.GetPageListAsync("/chapter/" + Uuid(n), ct: Ct)));
        }
        await clock.RunUntilAsync(() => sites.To(MangaDex).Count == 30);
        await clock.SettleAsync();
        var opened = clock.GetUtcNow();

        await StepClock.WhileItStandsAsync(Browsing.GetPageListAsync("/chapter/" + Uuid(40), ct: Ct));

        Assert.Equal(opened, clock.GetUtcNow());
        await clock.RunAsync(download);
        Assert.InRange(sites.MostInAny(MangaDex, TimeSpan.FromMinutes(1)), 30, 40);
    }

    [Fact]
    public async Task A_mangadex_extension_waits_in_the_same_line_as_browsing_and_another_site_does_not()
    {
        await StepClock.WhileItStandsAsync(Task.WhenAll(Enumerable.Range(1, 5).Select(page => Browsing.GetPopularAsync(page, Ct))));

        var extension = engine.Sources.Get(FrenchMangaDex)!.GetPopularAsync(1, Ct);
        // Neither has a file on disk, so each call ends with that error once its turn comes.
        await Assert.ThrowsAsync<ExtensionHostException>(() => StepClock.WhileItStandsAsync(engine.Sources.Get(OtherSite)!.GetPopularAsync(1, Ct)));
        await clock.SettleAsync();
        Assert.False(extension.IsCompleted);

        clock.Advance(TimeSpan.FromSeconds(1));
        await Assert.ThrowsAsync<ExtensionHostException>(() => StepClock.WhileItStandsAsync(extension));
    }

    private static InstalledExtension Extension(string package, long source, string site) =>
        new(package, package, "1.4.1", 1, "https://store.example/index.json", package + ".apk", null, default, [new InstalledSource(source, package, "fr", true, site)]);

    private async Task FillLibraryAsync(int titles = Titles)
    {
        for (var n = 1; n <= titles; n++)
        {
            var id = await engine.Library.UpsertFromSourceAsync(MangaDexIds.For("en"), new SManga("/manga/" + Uuid(n), "Title " + n), Ct);
            await engine.Library.SetFavoriteAsync(id, true, Ct);
        }
    }

    private async Task LinkEverythingAsync()
    {
        while (await engine.AutoTrack.BackfillStepAsync(Ct).ConfigureAwait(false))
        {
        }
    }

    private static int FreePort()
    {
        using var probe = new TcpListener(IPAddress.Loopback, 0);
        probe.Start();
        return ((IPEndPoint)probe.LocalEndpoint).Port;
    }

    private sealed class Vault(TimeProvider clock) : ITrackerCredentials
    {
        public string? Read(int trackerId) => trackerId == TrackerIds.AniList
            ? JsonSerializer.Serialize(new TrackerSession("4242", "token", null, clock.GetUtcNow().AddDays(30), "77", "reader"))
            : null;

        public void Write(int trackerId, string? secret)
        {
        }
    }

    private sealed record Asked(DateTimeOffset At, string Host, string Path, int Page);

    private sealed partial class Sites(StepClock clock) : HttpMessageHandler
    {
        private readonly List<Asked> asked = [];
        private readonly Dictionary<string, TimeSpan> refusals = [];

        public string Links { get; set; } = "[]";

        public void Refuse(string host, TimeSpan pause)
        {
            lock (asked) refusals[host] = pause;
        }

        public IReadOnlyList<Asked> To(string host)
        {
            lock (asked) return [.. asked.Where(a => a.Host == host)];
        }

        public int MostInAny(string host, TimeSpan window)
        {
            var times = To(host).Select(a => a.At).ToList();
            return times.Max(start => times.Count(t => t >= start && t < start + window));
        }

        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken)
        {
            clock.Touch();
            var url = request.RequestUri!;
            var offset = Offset().Match(url.Query);
            lock (asked)
            {
                asked.Add(new Asked(clock.GetUtcNow(), url.Host, url.AbsolutePath, offset.Success ? int.Parse(offset.Groups[1].Value) / MangaDexSource.MangaLimit + 1 : 0));
                if (refusals.Remove(url.Host, out var pause))
                {
                    var refusal = new HttpResponseMessage(HttpStatusCode.TooManyRequests) { Content = new StringContent("") };
                    refusal.Headers.RetryAfter = new RetryConditionHeaderValue(pause);
                    return Task.FromResult(refusal);
                }
            }
            return Task.FromResult(url.Host switch
            {
                MangaDex when url.AbsolutePath.StartsWith("/manga/", StringComparison.Ordinal) && url.Query.Length == 0 =>
                    Json("""{"result":"ok","data":{"id":"x","attributes":{"title":{"en":"T"},"altTitles":[],"description":{},"contentRating":"safe","tags":[],"links":LINKS},"relationships":[]}}""".Replace("LINKS", Links)),
                MangaDex when url.AbsolutePath.EndsWith("/feed", StringComparison.Ordinal) => FakeMangaDexServer.Json("yotsuba-feed.json"),
                MangaDex when url.AbsolutePath.EndsWith("/aggregate", StringComparison.Ordinal) => FakeMangaDexServer.Json("yotsuba-aggregate.json"),
                MangaDex when url.AbsolutePath.StartsWith("/manga/", StringComparison.Ordinal) => FakeMangaDexServer.Json("yotsuba-details.json"),
                MangaDex => FakeMangaDexServer.Json(FakeMangaDexServer.FixtureFor(url.AbsolutePath, url.Query)),
                MangaUpdates => Json("""{"results":[]}"""),
                AniList => Json("""{"data":{"Page":{"media":[]}}}"""),
                Kitsu => Json("""{"data":[]}"""),
                _ => throw new InvalidOperationException("A request went to " + url.Host),
            });
        }

        private static HttpResponseMessage Json(string body) =>
            new(HttpStatusCode.OK) { Content = new StringContent(body, Encoding.UTF8, "application/json") };

        [GeneratedRegex(@"offset=(\d+)")]
        private static partial Regex Offset();
    }
}
