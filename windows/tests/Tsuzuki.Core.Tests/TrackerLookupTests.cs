using System.Net;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using Tsuzuki.Core.Tracking;
using Xunit;

namespace Tsuzuki.Core.Tests;

/// <summary>
/// The lookup by id that links a MangaDex title automatically, against answers in the shape each site documents.
/// No site was asked. The AniList and MyAnimeList bodies are the ones BrowserTrackerTests already stands in with.
/// </summary>
public sealed class TrackerLookupTests
{
    [Fact]
    public async Task AniList_finds_a_title_by_its_id_and_asks_for_every_field_it_reads()
    {
        var site = new Site("""{"data":{"Page":{"media":[{"id":104,"title":{"userPreferred":"Yotsuba&!"},"coverImage":{"large":"https://img.example/104.jpg"},"chapters":140,"description":"Koiwai"}]}}}""");
        var vault = new Vault();
        vault.Write(TrackerIds.AniList, JsonSerializer.Serialize(new TrackerSession("4242", "secret", null, DateTimeOffset.UtcNow.AddDays(30), "77", "Kim")));
        var tracker = new AniListTracker(new HttpClient(site), vault, "4242");

        var found = await tracker.FindByIdAsync("104");

        Assert.Equal(new TrackSearchResult(104, "Yotsuba&!", "https://anilist.co/manga/104", "https://img.example/104.jpg", 140, "Koiwai"), found);
        Assert.Equal("https://graphql.anilist.co", site.Address!.GetLeftPart(UriPartial.Authority));
        var query = JsonNode.Parse(site.Body!)!["query"]!.GetValue<string>();
        Assert.Contains("Page(perPage:1){media(id:$id,type:MANGA)", query);
        Assert.Equal(104, JsonNode.Parse(site.Body!)!["variables"]!["id"]!.GetValue<int>());
        foreach (var field in new[] { "id", "title{userPreferred}", "coverImage{large}", "chapters", "description(asHtml:false)" })
        {
            Assert.Contains(field, query);
        }
    }

    [Fact]
    public async Task MyAnimeList_finds_a_title_by_its_id_and_asks_for_every_field_it_reads()
    {
        var site = new Site("""{"id":104,"title":"Yotsuba&!","num_chapters":140,"media_type":"manga","main_picture":{"medium":"https://img.example/m.jpg","large":"https://img.example/l.jpg"},"synopsis":"Koiwai"}""");
        var vault = new Vault();
        vault.Write(TrackerIds.MyAnimeList, JsonSerializer.Serialize(new TrackerSession("abcdef0123", "secret", null, DateTimeOffset.UtcNow.AddDays(30), "77", "Kim")));
        var tracker = new MyAnimeListTracker(new HttpClient(site), vault, "abcdef0123");

        var found = await tracker.FindByIdAsync("104");

        Assert.Equal(new TrackSearchResult(104, "Yotsuba&!", "https://myanimelist.net/manga/104", "https://img.example/l.jpg", 140, "Koiwai"), found);
        var address = site.Address!;
        Assert.Equal("https://api.myanimelist.net/v2/manga/104", address.GetLeftPart(UriPartial.Path));
        var asked = Uri.UnescapeDataString(address.Query).TrimStart('?').Split('&').Single(part => part.StartsWith("fields=", StringComparison.Ordinal))["fields=".Length..];
        foreach (var field in new[] { "id", "title", "num_chapters", "main_picture", "synopsis" })
        {
            Assert.Contains(field, asked.Split(','));
        }
    }

    [Fact]
    public async Task Kitsu_finds_a_title_by_its_slug_without_narrowing_the_answer()
    {
        var site = new Site("""{"data":[{"id":"12345","attributes":{"canonicalTitle":"Promise Cinderella","posterImage":{"small":"https://img.example/12345.jpg"},"chapterCount":22,"synopsis":"Ketsueki"}}]}""");
        var tracker = new KitsuTracker(new HttpClient(site), new Vault());
        Assert.IsAssignableFrom<ITrackerByIdLookup>(tracker);

        var found = await tracker.FindByIdAsync("promise-cinderella");

        Assert.Equal(new TrackSearchResult(12345, "Promise Cinderella", "https://kitsu.app/manga/12345", "https://img.example/12345.jpg", 22, "Ketsueki"), found);
        var address = site.Address!;
        Assert.Equal("https://kitsu.app/api/edge/manga", address.GetLeftPart(UriPartial.Path));
        Assert.Equal("?filter[slug]=promise-cinderella", Uri.UnescapeDataString(address.Query));
    }

    [Fact]
    public async Task MangaUpdates_finds_a_title_by_its_id_from_the_base36_link()
    {
        var id = TrackerLinks.FromBase36("8kzzzqx");
        var site = new Site(new JsonObject
        {
            ["series_id"] = id,
            ["title"] = "Yotsuba&!",
            ["url"] = "https://www.mangaupdates.com/series/8kzzzqx/yotsuba-to",
            ["image"] = new JsonObject { ["url"] = new JsonObject { ["original"] = "https://img.example/mu.jpg" } },
            ["description"] = "Koiwai Yotsuba",
        }.ToJsonString());
        var vault = new Vault();
        vault.Write(TrackerIds.MangaUpdates, "secret");
        var tracker = new MangaUpdatesTracker(new HttpClient(site), vault);
        Assert.IsAssignableFrom<ITrackerByIdLookup>(tracker);

        var found = await tracker.FindByIdAsync("8kzzzqx");

        Assert.Equal(new TrackSearchResult(id, "Yotsuba&!", "https://www.mangaupdates.com/series/8kzzzqx/yotsuba-to", "https://img.example/mu.jpg", 0, "Koiwai Yotsuba"), found);
        Assert.Equal("https://api.mangaupdates.com/v1/series/" + id, site.Address!.ToString());
    }

    [Theory]
    [InlineData(true)]
    [InlineData(false)]
    public async Task Expired_password_logins_request_sign_in_instead_of_retrying_forever(bool kitsu)
    {
        var vault = new Vault();
        vault.Write(TrackerIds.Kitsu, "expired\n21");
        vault.Write(TrackerIds.MangaUpdates, "expired");
        var site = new Site("{}") { Status = HttpStatusCode.Unauthorized };
        var client = new HttpClient(site);
        ITracker tracker = kitsu ? new KitsuTracker(client, vault) : new MangaUpdatesTracker(client, vault);
        await Assert.ThrowsAsync<TrackerSignInException>(() => tracker.RefreshAsync(new() { MediaId = 42, LibraryId = 7 }, TestContext.Current.CancellationToken));
    }

    [Fact]
    public async Task Updating_a_Kitsu_link_without_an_entry_id_finds_the_entry_and_keeps_web_dates()
    {
        var site = new Site("""{"data":[{"id":"123","attributes":{"progress":4,"startedAt":"2026-10-08T00:00:00Z","finishedAt":"2026-11-18"}}]}""");
        var vault = new Vault();
        vault.Write(TrackerIds.Kitsu, "old-login\n21");
        var tracker = new KitsuTracker(new HttpClient(site), vault, new AutoClock());
        var track = new Tsuzuki.Core.Proto.BackupTracking { MediaId = 42, LastChapterRead = 7, Score = 0.5f };
        var ct = TestContext.Current.CancellationToken;
        var entry = await tracker.RefreshAsync(track, ct);
        Assert.Equal(TrackDates.Of(2026, 10, 8), entry!.StartedReadingDate);
        Assert.Equal(TrackDates.Of(2026, 11, 18), entry.FinishedReadingDate);
        await tracker.UpdateAsync(track, ct);

        Assert.EndsWith("/library-entries/123", site.Address!.AbsolutePath);
        var attributes = JsonNode.Parse(site.Body!)!["data"]!["attributes"]!.AsObject();
        Assert.False(attributes.ContainsKey("startedAt"));
        Assert.False(attributes.ContainsKey("finishedAt"));
        Assert.Equal(7, attributes["progress"]!.GetValue<int>());
        Assert.Equal(2, attributes["ratingTwenty"]!.GetValue<int>());
    }

    [Fact]
    public async Task Kitsu_renews_an_expired_session_after_restart_and_creates_a_missing_entry()
    {
        var site = new KitsuSite();
        var vault = new Vault();
        var client = new HttpClient(site);
        var ct = TestContext.Current.CancellationToken;
        var clock = new AutoClock();
        await new KitsuTracker(client, vault, clock).LoginAsync("name", "password", ct);
        var tracker = new KitsuTracker(client, vault, clock);
        var track = new Tsuzuki.Core.Proto.BackupTracking { MediaId = 42, LastChapterRead = 7 };
        await tracker.UpdateAsync(track, ct);
        Assert.Equal("Bearer renewed", site.Authorization);
        Assert.Equal("/api/edge/library-entries/99", site.Patched);
        Assert.Equal(99, track.LibraryId);
    }

    private sealed class KitsuSite : HttpMessageHandler
    {
        public string? Patched { get; private set; }
        public string? Authorization { get; private set; }

        protected override async Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken ct)
        {
            var path = request.RequestUri!.AbsolutePath;
            Authorization = request.Headers.Authorization?.ToString();
            if (request.Method == HttpMethod.Patch) Patched = path;
            var content = request.Content is null ? "" : await request.Content.ReadAsStringAsync(ct);
            var json = path switch
            {
                "/api/oauth/token" when content.Contains("refresh_token=renew-me") => """{"access_token":"renewed","expires_in":600}""",
                "/api/oauth/token" => """{"access_token":"old","refresh_token":"renew-me","expires_in":0}""",
                "/api/edge/users" => """{"data":[{"id":"21"}]}""",
                "/api/edge/library-entries" when request.Method == HttpMethod.Post => """{"data":{"id":"99"}}""",
                _ => """{"data":[]}""",
            };
            return new(HttpStatusCode.OK) { Content = new StringContent(json, Encoding.UTF8, "application/json") };
        }
    }

    private sealed class Site(string answer) : HttpMessageHandler
    {
        public string? Body { get; private set; }

        public Uri? Address { get; private set; }
        public HttpStatusCode Status { get; init; } = HttpStatusCode.OK;

        protected override async Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken)
        {
            Body = request.Content is null ? null : await request.Content.ReadAsStringAsync(cancellationToken);
            Address = request.RequestUri;
            return new HttpResponseMessage(Status) { Content = new StringContent(answer, Encoding.UTF8, "application/json") };
        }
    }

    private sealed class Vault : ITrackerCredentials
    {
        private readonly Dictionary<int, string> secrets = [];

        public string? Read(int trackerId) => secrets.GetValueOrDefault(trackerId);

        public void Write(int trackerId, string? value)
        {
            if (value is null)
            {
                secrets.Remove(trackerId);
            }
            else
            {
                secrets[trackerId] = value;
            }
        }
    }
}
