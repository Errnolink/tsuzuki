using System.Net;
using System.Text;
using System.Text.Json.Nodes;
using System.Web;
using Tsuzuki.Core.Proto;
using Tsuzuki.Core.Sources;
using Tsuzuki.Core.Tracking;
using Xunit;

namespace Tsuzuki.Core.Tests;

public sealed class BrowserTrackerTests
{
    private const string Secret = "secret-token-one";

    private readonly AutoClock clock = new();
    private readonly FakeSites sites = new();
    private readonly Vault vault = new();
    private readonly TrackerSignInDesk desk;
    private readonly AniListTracker aniList;
    private readonly MyAnimeListTracker myAnimeList;

    public BrowserTrackerTests()
    {
        sites.Clock = clock;
        desk = new TrackerSignInDesk(clock);
        aniList = new AniListTracker(new HttpClient(sites), vault, "4242", clock);
        myAnimeList = new MyAnimeListTracker(new HttpClient(sites), vault, "abcdef0123", clock);
    }

    private BrowserTracker Of(int id) => id == TrackerIds.AniList ? aniList : myAnimeList;

    private static string Reply(int id, string? state, string? denied = null)
    {
        var tail = state is null ? string.Empty : "&state=" + Uri.EscapeDataString(state);
        return id == TrackerIds.AniList
            ? "tsuzuki://anilist-auth" + (denied is null ? "#access_token=" + Secret + "&token_type=Bearer&expires_in=31536000" : "?error=" + denied) + tail
            : "tsuzuki://myanimelist-auth?" + (denied is null ? "code=the-code" : "error=" + denied) + tail;
    }

    private static string State(Uri page) => HttpUtility.ParseQueryString(page.Query)["state"]!;

    private async Task SignInAsync(int id)
    {
        await desk.SignInAsync(Of(id), page =>
        {
            Assert.Equal(LinkReply.Accepted, desk.Receive(Reply(id, State(page))));
            return Task.FromResult(true);
        });
        sites.Requests.Clear();
    }

    private async Task<(Task SignIn, Uri Page)> OpenAsync(int id, CancellationToken ct = default)
    {
        clock.Held = true;
        var opened = new TaskCompletionSource<Uri>();
        var signIn = desk.SignInAsync(Of(id), page =>
        {
            opened.SetResult(page);
            return Task.FromResult(true);
        }, ct);
        return (signIn, await opened.Task.WaitAsync(TimeSpan.FromSeconds(10)));
    }

    private static BackupTracking Track(int id, float chapter, int status = 1, float score = 0) =>
        new() { SyncId = id, MediaId = 104, LastChapterRead = chapter, Status = status, Score = score };

    [Theory]
    [InlineData(TrackerIds.AniList)]
    [InlineData(TrackerIds.MyAnimeList)]
    public async Task Allowing_tsuzuki_in_the_browser_signs_in(int id)
    {
        await SignInAsync(id);

        Assert.True(Of(id).SignedIn);
        Assert.False(Of(id).NeedsNewSignIn);
        Assert.Equal("77", Of(id).Account);
        Assert.True(id == TrackerIds.AniList ? sites.AniListTokens.Contains(Secret) : sites.MalVerifierMatched);
    }

    [Theory]
    [InlineData(TrackerIds.AniList)]
    [InlineData(TrackerIds.MyAnimeList)]
    public async Task A_reply_with_a_wrong_or_missing_state_signs_nobody_in_and_the_real_one_still_works(int id)
    {
        var (signIn, page) = await OpenAsync(id);
        var warned = 0;
        desk.WrongReply += (_, _) => warned++;

        Assert.Equal(LinkReply.WrongSignIn, desk.Receive(Reply(id, "somebody-elses-state")));
        Assert.Equal(LinkReply.WrongSignIn, desk.Receive(Reply(id, null)));
        Assert.Equal(LinkReply.WrongSignIn, desk.Receive(Reply(id, null, denied: "access_denied")));
        Assert.Equal(3, warned);
        Assert.False(signIn.IsCompleted);
        Assert.False(Of(id).SignedIn);

        Assert.Equal(LinkReply.Accepted, desk.Receive(Reply(id, State(page))));
        await signIn;
        Assert.True(Of(id).SignedIn);
    }

    [Theory]
    [InlineData(TrackerIds.AniList)]
    [InlineData(TrackerIds.MyAnimeList)]
    public async Task A_reply_works_once_and_never_in_a_later_sign_in(int id)
    {
        var (signIn, page) = await OpenAsync(id);
        var reply = Reply(id, State(page));
        Assert.Equal(LinkReply.Accepted, desk.Receive(reply));
        Assert.Equal(LinkReply.NothingWaiting, desk.Receive(reply));
        await signIn;
        Of(id).Logout();

        var (second, next) = await OpenAsync(id);
        Assert.NotEqual(State(page), State(next));
        Assert.Equal(LinkReply.WrongSignIn, desk.Receive(reply));
        Assert.False(second.IsCompleted);
        Assert.False(Of(id).SignedIn);
    }

    [Theory]
    [InlineData(TrackerIds.AniList)]
    [InlineData(TrackerIds.MyAnimeList)]
    public async Task Refusing_on_the_site_says_so_and_keeps_the_earlier_sign_in(int id)
    {
        await SignInAsync(id);
        var before = vault.Read(id);
        var (signIn, page) = await OpenAsync(id);

        desk.Receive(Reply(id, State(page), denied: "access_denied"));

        Assert.Contains("didn't allow", (await Assert.ThrowsAsync<TrackerSignInException>(() => signIn)).Message);
        Assert.Equal(before, vault.Read(id));
    }

    [Theory]
    [InlineData(TrackerIds.AniList)]
    [InlineData(TrackerIds.MyAnimeList)]
    public async Task Cancelling_in_tsuzuki_makes_a_late_reply_worthless(int id)
    {
        using var cancel = new CancellationTokenSource();
        var (signIn, page) = await OpenAsync(id, cancel.Token);
        cancel.Cancel();
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() => signIn);

        Assert.Equal(LinkReply.NothingWaiting, desk.Receive(Reply(id, State(page))));
        Assert.False(Of(id).SignedIn);
    }

    [Fact]
    public async Task A_sign_in_that_is_never_answered_ends_by_itself()
    {
        var page = new Uri("about:blank");
        var ended = await Assert.ThrowsAsync<TrackerSignInException>(() => desk.SignInAsync(aniList, opened =>
        {
            page = opened;
            return Task.FromResult(true);
        }));
        Assert.Contains("took too long", ended.Message);
        Assert.Equal(LinkReply.NothingWaiting, desk.Receive(Reply(TrackerIds.AniList, State(page))));
    }

    [Theory]
    [InlineData("tsuzuki://pair?host=http%3A%2F%2F10.0.0.2%3A7351&key=abc&name=PC")]
    [InlineData("https://anilist-auth/?state=x")]
    [InlineData("nonsense")]
    public async Task Pairing_links_and_foreign_links_never_touch_a_waiting_sign_in(string link)
    {
        var (signIn, _) = await OpenAsync(TrackerIds.AniList);
        Assert.Equal(LinkReply.NotForTrackers, desk.Receive(link));
        Assert.False(signIn.IsCompleted);
    }

    [Fact]
    public async Task A_build_without_app_ids_says_so_and_opens_no_browser()
    {
        var tracker = new AniListTracker(new HttpClient(sites), vault, null, clock);
        var opened = false;
        var why = await Assert.ThrowsAsync<TrackerSignInException>(() => desk.SignInAsync(tracker, _ => Task.FromResult(opened = true)));
        Assert.Contains("can't sign in", why.Message);
        Assert.False(opened);
        Assert.False(tracker.SignedIn);
        Assert.False(tracker.NeedsNewSignIn);
    }

    [Theory]
    [InlineData(TrackerIds.AniList)]
    [InlineData(TrackerIds.MyAnimeList)]
    public async Task Somebody_else_cannot_take_over_a_sign_in_without_signing_out_first(int id)
    {
        await SignInAsync(id);
        sites.User = 88;
        var (signIn, page) = await OpenAsync(id);
        desk.Receive(Reply(id, State(page)));
        await Assert.ThrowsAsync<TrackerSignInException>(() => signIn);
        Assert.Equal("77", Of(id).Account);
    }

    [Fact]
    public async Task An_anilist_sign_in_ends_with_its_year_and_asks_for_a_new_one()
    {
        await SignInAsync(TrackerIds.AniList);
        clock.Advance(TimeSpan.FromDays(366));

        Assert.False(aniList.SignedIn);
        Assert.True(aniList.NeedsNewSignIn);
        await Assert.ThrowsAsync<TrackerSignInException>(() => aniList.SearchAsync("yotsuba"));
        Assert.Empty(sites.Requests);
    }

    [Fact]
    public async Task Anilist_refusing_once_is_asked_again_and_refusing_twice_ends_the_sign_in()
    {
        await SignInAsync(TrackerIds.AniList);
        sites.AniListRefusals = 1;
        await aniList.SearchAsync("yotsuba");
        Assert.True(aniList.SignedIn);

        sites.AniListRefusals = 2;
        await Assert.ThrowsAsync<TrackerSignInException>(() => aniList.SearchAsync("yotsuba"));
        Assert.True(aniList.NeedsNewSignIn);
        Assert.Equal("77", aniList.Account);
    }

    [Fact]
    public async Task An_expired_myanimelist_token_is_renewed_once_for_all_waiting_requests()
    {
        await SignInAsync(TrackerIds.MyAnimeList);
        clock.Advance(TimeSpan.FromHours(2));

        await Task.WhenAll(Enumerable.Range(0, 5).Select(_ => Task.Run(() => myAnimeList.SearchAsync("yotsuba"))));

        Assert.Equal(["refresh-1"], sites.Renewals);
        clock.Advance(TimeSpan.FromHours(2));
        await myAnimeList.SearchAsync("yotsuba");
        Assert.Equal(["refresh-1", "refresh-2"], sites.Renewals);
    }

    [Fact]
    public async Task A_renewal_myanimelist_refuses_asks_for_a_new_sign_in_and_is_not_repeated()
    {
        await SignInAsync(TrackerIds.MyAnimeList);
        clock.Advance(TimeSpan.FromHours(2));
        sites.RefuseRenewal = true;

        await Assert.ThrowsAsync<TrackerSignInException>(() => myAnimeList.SearchAsync("yotsuba"));
        await Assert.ThrowsAsync<TrackerSignInException>(() => myAnimeList.SearchAsync("yotsuba"));

        Assert.True(myAnimeList.NeedsNewSignIn);
        Assert.Single(sites.Renewals);
    }

    [Theory]
    [InlineData(true)]
    [InlineData(false)]
    public async Task A_lost_connection_or_a_site_that_is_down_during_a_renewal_keeps_the_sign_in(bool offline)
    {
        await SignInAsync(TrackerIds.MyAnimeList);
        clock.Advance(TimeSpan.FromHours(2));
        sites.Offline = offline;
        sites.TokenDown = !offline;

        await Assert.ThrowsAnyAsync<HttpRequestException>(() => myAnimeList.SearchAsync("yotsuba"));
        Assert.True(myAnimeList.SignedIn);

        sites.Offline = sites.TokenDown = false;
        clock.Advance(TimeSpan.FromMinutes(2));
        Assert.Single(await myAnimeList.SearchAsync("yotsuba"));
    }

    [Theory]
    [InlineData(TrackerIds.AniList)]
    [InlineData(TrackerIds.MyAnimeList)]
    public async Task No_connection_during_the_sign_in_leaves_nothing_behind(int id)
    {
        if (id == TrackerIds.AniList)
        {
            sites.Offline = true;
        }
        var (signIn, page) = await OpenAsync(id);
        sites.Offline = true;
        desk.Receive(Reply(id, State(page)));
        await Assert.ThrowsAnyAsync<HttpRequestException>(() => signIn);
        Assert.Null(vault.Read(id));
    }

    [Theory]
    [InlineData("POINT_100", 73, "73", 101, 73)]
    [InlineData("POINT_10_DECIMAL", 73, "7.3", 101, 73)]
    [InlineData("POINT_10", 70, "7", 11, 70)]
    [InlineData("POINT_5", 70, "4 ★", 6, 70)]
    [InlineData("POINT_3", 60, "😐", 4, 60)]
    public async Task Every_anilist_score_format_is_offered_shown_and_saved_as_the_reader_uses_it(string format, float score, string shown, int choices, int sent)
    {
        System.Globalization.CultureInfo.CurrentCulture = System.Globalization.CultureInfo.InvariantCulture;
        sites.ScoreFormat = format;
        await SignInAsync(TrackerIds.AniList);

        Assert.Equal(choices, aniList.Scores.Count);
        Assert.Equal(score, aniList.Scores.Single(s => s.Label == shown).Value);
        Assert.Equal(shown, aniList.ScoreText(score));

        sites.Entry = sites.AniListEntry(progress: 3, score: 10);
        var remote = await aniList.RefreshAsync(Track(TrackerIds.AniList, 3));
        var rated = remote!.Clone();
        rated.Score = score;
        await aniList.UpdateAsync(rated, remote);
        Assert.Equal(sent, sites.Saved.Single()["scoreRaw"]!.GetValue<int>());
        Assert.False(sites.Saved.Single().ContainsKey("progress"));
    }

    [Fact]
    public async Task A_score_format_changed_on_anilist_is_picked_up_with_the_next_title()
    {
        await SignInAsync(TrackerIds.AniList);
        sites.ScoreFormat = "POINT_3";
        sites.Entry = sites.AniListEntry(progress: 3, score: 85);
        await aniList.RefreshAsync(Track(TrackerIds.AniList, 3));
        Assert.Equal("😊", aniList.ScoreText(85));
    }

    [Fact]
    public async Task Myanimelist_scores_run_from_one_to_ten()
    {
        await SignInAsync(TrackerIds.MyAnimeList);
        Assert.Equal(["-", "1", "2", "3", "4", "5", "6", "7", "8", "9", "10"], myAnimeList.Scores.Select(s => s.Label));
        sites.MalEntry = JsonNode.Parse("""{"status":"reading","score":4,"num_chapters_read":3,"is_rereading":false}""");
        var remote = await myAnimeList.RefreshAsync(Track(TrackerIds.MyAnimeList, 3));
        var rated = remote!.Clone();
        rated.Score = 9;
        await myAnimeList.UpdateAsync(rated, remote);
        Assert.Equal("score=9", Assert.Single(sites.MalForms));
    }

    [Fact]
    public async Task Anilist_reads_and_writes_status_chapter_dates_and_keeps_private()
    {
        await SignInAsync(TrackerIds.AniList);
        sites.Entry = JsonNode.Parse("""{"id":9001,"status":"PAUSED","progress":12,"private":true,"score":80,"startedAt":{"year":2025,"month":3,"day":9},"completedAt":{"year":null,"month":null,"day":null},"media":{"chapters":140,"title":{"userPreferred":"Yotsuba&!"}}}""");

        var remote = (await aniList.RefreshAsync(Track(TrackerIds.AniList, 3)))!;

        Assert.Equal((9001L, AniListTracker.Paused, 12f, 80f, true, 140), (remote.LibraryId, remote.Status, remote.LastChapterRead, remote.Score, remote.Private, remote.TotalChapters));
        Assert.Equal(new DateTime(2025, 3, 9), DateTimeOffset.FromUnixTimeMilliseconds(remote.StartedReadingDate).LocalDateTime);
        Assert.Equal(0, remote.FinishedReadingDate);

        var done = remote.Clone();
        done.Status = AniListTracker.Completed;
        done.LastChapterRead = 140;
        done.FinishedReadingDate = new DateTimeOffset(new DateTime(2026, 1, 10, 9, 0, 0, DateTimeKind.Local)).ToUnixTimeMilliseconds();
        await aniList.UpdateAsync(done, remote);
        Assert.Equal("""{"mediaId":104,"progress":140,"status":"COMPLETED","completedAt":{"year":2026,"month":1,"day":10}}""", sites.Saved.Single().ToJsonString());
    }

    [Fact]
    public async Task Myanimelist_reads_and_writes_status_chapter_and_dates()
    {
        await SignInAsync(TrackerIds.MyAnimeList);
        sites.MalEntry = JsonNode.Parse("""{"status":"reading","is_rereading":true,"score":8,"num_volumes_read":1,"num_chapters_read":12,"start_date":"2025-03-09","updated_at":"2025-11-06T12:00:00+00:00"}""");

        var remote = (await myAnimeList.RefreshAsync(Track(TrackerIds.MyAnimeList, 3)))!;

        Assert.Equal((MyAnimeListTracker.Rereading, 12f, 8f, 140), (remote.Status, remote.LastChapterRead, remote.Score, remote.TotalChapters));
        Assert.Equal(new DateTime(2025, 3, 9), DateTimeOffset.FromUnixTimeMilliseconds(remote.StartedReadingDate).LocalDateTime);

        var done = remote.Clone();
        done.Status = MyAnimeListTracker.Completed;
        done.LastChapterRead = 140;
        done.FinishedReadingDate = new DateTimeOffset(new DateTime(2026, 1, 10, 9, 0, 0, DateTimeKind.Local)).ToUnixTimeMilliseconds();
        await myAnimeList.UpdateAsync(done, remote);
        Assert.Equal("num_chapters_read=140&status=completed&is_rereading=false&finish_date=2026-01-10", Assert.Single(sites.MalForms));
    }

    [Theory]
    [InlineData(TrackerIds.AniList)]
    [InlineData(TrackerIds.MyAnimeList)]
    public async Task Linking_finds_the_title_and_puts_it_on_the_list_only_when_it_is_not_there(int id)
    {
        await SignInAsync(id);
        var found = Assert.Single(await Of(id).SearchAsync("yotsuba"));
        Assert.Equal((104L, "Yotsuba&!", 140), (found.RemoteId, found.Title, found.TotalChapters));

        var added = await Of(id).BindAsync(found);
        Assert.Equal((Of(id).PlanStatus, 104L), (added.Status, added.MediaId));
        Assert.Equal(1, sites.Saved.Count + sites.MalForms.Count);

        sites.Entry = sites.AniListEntry(progress: 30, score: 80);
        sites.MalEntry = JsonNode.Parse("""{"status":"reading","score":8,"num_chapters_read":30}""");
        var kept = await Of(id).BindAsync(found);
        Assert.Equal((Of(id).ReadingStatus, 30f), (kept.Status, kept.LastChapterRead));
        Assert.Equal(1, sites.Saved.Count + sites.MalForms.Count);
    }

    [Theory]
    [InlineData(TrackerIds.AniList, 30)]
    [InlineData(TrackerIds.MyAnimeList, 65)]
    public async Task Many_requests_stay_under_the_sites_limit(int id, int perMinute)
    {
        await SignInAsync(id);
        for (var i = 0; i < 100; i++)
        {
            await Of(id).SearchAsync("yotsuba");
        }
        var times = sites.Requests.ToList();
        Assert.All(times, start => Assert.InRange(times.Count(t => t >= start && t < start.AddMinutes(1)), 1, perMinute));
    }

    [Theory]
    [InlineData(TrackerIds.AniList)]
    [InlineData(TrackerIds.MyAnimeList)]
    public async Task A_site_that_asks_for_a_pause_gets_it(int id)
    {
        await SignInAsync(id);
        sites.TooMany = TimeSpan.FromSeconds(40);
        Assert.Single(await Of(id).SearchAsync("yotsuba"));
        Assert.Equal(2, sites.Requests.Count);
        Assert.True(sites.Requests[1] - sites.Requests[0] >= TimeSpan.FromSeconds(40));

        sites.TooMany = TimeSpan.FromMinutes(20);
        var busy = await Assert.ThrowsAsync<SiteBusyException>(() => Of(id).SearchAsync("yotsuba"));
        Assert.True(busy.Until - clock.GetUtcNow() >= TimeSpan.FromMinutes(19));
        await Assert.ThrowsAsync<SiteBusyException>(() => Of(id).SearchAsync("yotsuba"));
        Assert.Equal(3, sites.Requests.Count);
    }

    [Fact]
    public async Task An_anilist_error_inside_a_good_answer_counts_as_a_failure()
    {
        await SignInAsync(TrackerIds.AniList);
        sites.AniListError = true;
        await Assert.ThrowsAsync<HttpRequestException>(() => aniList.UpdateAsync(Track(TrackerIds.AniList, 5)));
        Assert.True(aniList.SignedIn);
    }

    [Theory]
    [InlineData(TrackerIds.AniList)]
    [InlineData(TrackerIds.MyAnimeList)]
    public async Task No_error_text_carries_a_token(int id)
    {
        await SignInAsync(id);
        var errors = new List<Exception>();
        async Task Collect(Func<Task> work) => errors.Add(await Assert.ThrowsAnyAsync<Exception>(work));
        sites.Garbage = "{\"access_token\":\"" + Secret + "\", broken";
        await Collect(() => Of(id).SearchAsync("yotsuba"));
        await Collect(() => Of(id).RefreshAsync(Track(id, 1)));
        clock.Advance(TimeSpan.FromHours(2));
        await Collect(() => Of(id).UpdateAsync(Track(id, 1)));
        Assert.All(errors, e => Assert.DoesNotContain("token-", e.ToString()));
    }

    [Fact]
    public async Task An_ended_sign_in_keeps_the_change_asks_once_and_sends_it_after_the_new_sign_in()
    {
        var (db, store) = TestLib.NewLibrary();
        using var library = db;
        var id = await store.UpsertFromSourceAsync(2499283573021220255, new Tsuzuki.Core.Sources.SManga("/manga/a", "Yotsuba&!"));
        await store.EditTrackingAsync(id, tracks =>
        {
            tracks.Add(Track(TrackerIds.AniList, 3));
            return true;
        });
        await SignInAsync(TrackerIds.AniList);
        sites.Entry = sites.AniListEntry(progress: 3, score: 80);
        var service = new TrackService(db, store, [aniList], clock);
        var asked = 0;
        service.SignInNeeded += (_, _) => asked++;

        clock.Advance(TimeSpan.FromDays(366));
        await service.ChapterReadAsync(id, 4);
        await service.ChapterReadAsync(id, 5);
        Assert.Equal((1, 1), (asked, await service.PendingAsync()));
        Assert.Empty(sites.Saved);

        await SignInAsync(TrackerIds.AniList);
        await service.DrainAsync();
        Assert.Equal(5, sites.Saved.Single()["progress"]!.GetValue<int>());
        Assert.False(sites.Saved.Single().ContainsKey("scoreRaw"));
        Assert.Equal(0, await service.PendingAsync());
    }

    [Theory]
    [InlineData(10)]
    [InlineData(1000)]
    [InlineData(1001)]
    [InlineData(4321)]
    public void A_long_token_survives_being_kept_in_pieces(int length)
    {
        var secret = string.Concat(Enumerable.Range(0, length).Select(i => (char)('a' + i % 26)));
        var parts = SecretParts.Split(secret);
        Assert.All(parts, p => Assert.InRange(p.Length, 1, 1200));
        Assert.Equal(secret, SecretParts.Join(i => i < parts.Count ? parts[i] : null));
    }

    [Fact]
    public void Pieces_of_two_different_tokens_are_never_put_together()
    {
        var first = SecretParts.Split(new string('a', 2500));
        var second = SecretParts.Split(new string('b', 2500));
        Assert.Null(SecretParts.Join(i => i == 0 ? second[0] : first[i]));
    }

    private sealed class Vault : ITrackerCredentials
    {
        private readonly Dictionary<int, string> secrets = [];

        public string? Read(int trackerId)
        {
            lock (secrets) return secrets.GetValueOrDefault(trackerId);
        }

        public void Write(int trackerId, string? secret)
        {
            lock (secrets)
            {
                if (secret is null) secrets.Remove(trackerId);
                else secrets[trackerId] = secret;
            }
        }
    }

    private sealed class FakeSites : HttpMessageHandler
    {
        private int round;
        private string? malToken;

        public AutoClock Clock { get; set; } = null!;
        public List<DateTimeOffset> Requests { get; } = [];
        public HashSet<string> AniListTokens { get; } = [];
        public List<JsonObject> Saved { get; } = [];
        public List<string> MalForms { get; } = [];
        public List<string> Renewals { get; } = [];
        public JsonNode? Entry { get; set; }
        public JsonNode? MalEntry { get; set; }
        public string ScoreFormat { get; set; } = "POINT_100";
        public int User { get; set; } = 77;
        public int AniListRefusals { get; set; }
        public bool AniListError { get; set; }
        public bool MalVerifierMatched { get; private set; }
        public bool RefuseRenewal { get; set; }
        public bool TokenDown { get; set; }
        public bool Offline { get; set; }
        public string? Garbage { get; set; }
        public TimeSpan? TooMany { get; set; }

        public JsonNode AniListEntry(int progress, int score) =>
            JsonNode.Parse("{\"id\":9001,\"status\":\"CURRENT\",\"progress\":" + progress + ",\"private\":false,\"score\":" + score + ",\"startedAt\":{\"year\":null,\"month\":null,\"day\":null},\"completedAt\":{\"year\":null,\"month\":null,\"day\":null},\"media\":{\"chapters\":140,\"title\":{\"userPreferred\":\"Yotsuba&!\"}}}")!;

        protected override async Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken)
        {
            if (Offline) throw new HttpRequestException("offline");
            var body = request.Content is null ? string.Empty : await request.Content.ReadAsStringAsync(cancellationToken);
            lock (Requests)
            {
                Requests.Add(Clock.GetUtcNow());
                if (TooMany is { } pause)
                {
                    TooMany = null;
                    var busy = Json(HttpStatusCode.TooManyRequests, """{"data":null,"errors":[{"message":"Too Many Requests.","status":429}]}""");
                    busy.Headers.RetryAfter = new System.Net.Http.Headers.RetryConditionHeaderValue(pause);
                    return busy;
                }
                if (Garbage is { } garbage) return Json(HttpStatusCode.OK, garbage);
                return request.RequestUri!.Host switch
                {
                    "graphql.anilist.co" => AniList(request, JsonNode.Parse(body)!),
                    "myanimelist.net" => Token(HttpUtility.ParseQueryString(body)),
                    "api.myanimelist.net" => Mal(request, body),
                    _ => throw new InvalidOperationException("A request went to " + request.RequestUri.Host),
                };
            }
        }

        private HttpResponseMessage AniList(HttpRequestMessage request, JsonNode body)
        {
            if (AniListRefusals > 0)
            {
                AniListRefusals--;
                return Json(HttpStatusCode.BadRequest, """{"data":null,"errors":[{"message":"Invalid token","status":400}]}""");
            }
            if (AniListError) return Json(HttpStatusCode.OK, """{"data":{"SaveMediaListEntry":null},"errors":[{"message":"validation","status":400}]}""");
            AniListTokens.Add(request.Headers.Authorization!.Parameter!);
            var query = body["query"]!.GetValue<string>();
            var viewer = "\"Viewer\":{\"id\":" + User + ",\"name\":\"reader\",\"mediaListOptions\":{\"scoreFormat\":\"" + ScoreFormat + "\"}}";
            if (query.Contains("SaveMediaListEntry"))
            {
                Saved.Add(body["variables"]!.DeepClone().AsObject());
                return Json(HttpStatusCode.OK, """{"data":{"SaveMediaListEntry":{"id":9001}}}""");
            }
            if (query.Contains("mediaList("))
            {
                return Json(HttpStatusCode.OK, "{\"data\":{" + viewer + ",\"Page\":{\"mediaList\":[" + Entry?.ToJsonString() + "]}}}");
            }
            return query.Contains("media(")
                ? Json(HttpStatusCode.OK, """{"data":{"Page":{"media":[{"id":104,"title":{"userPreferred":"Yotsuba&!"},"coverImage":{"large":"https://img.example/104.jpg"},"chapters":140,"description":"Koiwai"}]}}}""")
                : Json(HttpStatusCode.OK, "{\"data\":{" + viewer + "}}");
        }

        private HttpResponseMessage Token(System.Collections.Specialized.NameValueCollection form)
        {
            if (TokenDown) return Json(HttpStatusCode.ServiceUnavailable, "<html>down</html>");
            Assert.Equal("abcdef0123", form["client_id"]);
            Assert.Null(form["client_secret"]);
            if (form["grant_type"] == "refresh_token")
            {
                Renewals.Add(form["refresh_token"]!);
                if (RefuseRenewal || form["refresh_token"] != "refresh-" + round)
                {
                    return Json(HttpStatusCode.Unauthorized, """{"error":"invalid_token","message":"token is invalid"}""");
                }
            }
            else
            {
                MalVerifierMatched = form["code"] == "the-code" && form["code_verifier"] is { Length: >= 43 and <= 128 } && form["redirect_uri"] == "tsuzuki://myanimelist-auth";
            }
            round++;
            malToken = "token-" + round;
            return Json(HttpStatusCode.OK, "{\"token_type\":\"Bearer\",\"expires_in\":3600,\"access_token\":\"" + malToken + "\",\"refresh_token\":\"refresh-" + round + "\"}");
        }

        private HttpResponseMessage Mal(HttpRequestMessage request, string body)
        {
            if (request.Headers.Authorization?.Parameter != malToken) return Json(HttpStatusCode.Unauthorized, """{"error":"invalid_token"}""");
            const string media = "\"id\":104,\"title\":\"Yotsuba&!\",\"num_chapters\":140,\"media_type\":\"manga\",\"main_picture\":{\"medium\":\"https://img.example/m.jpg\",\"large\":\"https://img.example/l.jpg\"}";
            var path = request.RequestUri!.AbsolutePath;
            if (path == "/v2/users/@me") return Json(HttpStatusCode.OK, "{\"id\":" + User + ",\"name\":\"reader\"}");
            if (path == "/v2/manga") return Json(HttpStatusCode.OK, "{\"data\":[{\"node\":{" + media + "}},{\"node\":{\"id\":5,\"title\":\"A novel\",\"media_type\":\"light_novel\"}}],\"paging\":{}}");
            if (path == "/v2/manga/104/my_list_status" && request.Method == HttpMethod.Put)
            {
                MalForms.Add(body);
                return Json(HttpStatusCode.OK, """{"status":"reading","is_rereading":false,"num_volumes_read":0,"num_chapters_read":3,"score":0}""");
            }
            return Json(HttpStatusCode.OK, "{" + media + (MalEntry is null ? string.Empty : ",\"my_list_status\":" + MalEntry.ToJsonString()) + "}");
        }

        private static HttpResponseMessage Json(HttpStatusCode status, string body) => new(status) { Content = new StringContent(body, Encoding.UTF8, "application/json") };
    }
}
