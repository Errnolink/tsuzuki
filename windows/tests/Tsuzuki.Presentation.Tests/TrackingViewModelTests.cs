using Tsuzuki.Core.Proto;
using Tsuzuki.Core.Tracking;
using Xunit;

namespace Tsuzuki.Presentation.Tests;

public sealed class TrackingViewModelTests
{
    private static BackupTracking Track(int syncId, string title, double progress = 3, int total = 8, float score = 0, int status = 1, string url = "") =>
        new() { SyncId = syncId, Title = title, LastChapterRead = (float)progress, TotalChapters = total, Score = score, Status = status, TrackingUrl = url };

    [Fact]
    public async Task Rows_reflect_the_tracks_the_service_returns()
    {
        var fake = new FakeService(
        [
            Track(TrackerIds.AniList, "From the phone", progress: 12, total: 140, score: 70),
            Track(TrackerIds.MangaUpdates, "Signed in on the PC"),
        ],
        [new FakeTracker(TrackerIds.MangaUpdates, "MangaUpdates", signedIn: true)]);
        var vm = new TrackingViewModel(41, fake, null, new InlineUi());
        await vm.LoadAsync("Page title");
        Assert.Equal(2, vm.Rows.Count);
        var phone = vm.Rows.Single(r => r.SyncId == TrackerIds.AniList);
        Assert.Equal("AniList", phone.TrackerName);
        Assert.Equal("From the phone", phone.TrackTitle);
        Assert.True(phone.PhoneOnly);
        Assert.Equal(12, phone.Progress);
        Assert.Equal(140, phone.Total);
        Assert.Equal(70, phone.Score);
        Assert.Equal("synced from phone", phone.Subtitle);
        var native = vm.Rows.Single(r => r.SyncId == TrackerIds.MangaUpdates);
        Assert.Equal("MangaUpdates", native.TrackerName);
        Assert.True(native.CanEditProgress);
        Assert.Empty(vm.Links);
    }

    [Fact]
    public async Task Unbound_trackers_appear_as_link_or_sign_in_rows()
    {
        var fake = new FakeService(
            [Track(TrackerIds.AniList, "From the phone")],
            [new FakeTracker(TrackerIds.Kitsu, "Kitsu", signedIn: false), new FakeTracker(TrackerIds.MangaUpdates, "MangaUpdates", signedIn: true)]);
        var vm = new TrackingViewModel(41, fake, null, new InlineUi());
        await vm.LoadAsync("Page title");
        var link = vm.Links.Single(l => l.TrackerId == TrackerIds.MangaUpdates);
        Assert.True(link.SignedIn);
        var signIn = vm.Links.Single(l => l.TrackerId == TrackerIds.Kitsu);
        Assert.False(signIn.SignedIn);
    }

    [Fact]
    public async Task Trackers_can_be_signed_in_to_before_anything_is_tracked()
    {
        var fake = new FakeService([], [new FakeTracker(TrackerIds.Kitsu, "Kitsu", signedIn: false)]);
        var vm = new TrackingViewModel(41, fake, null, new InlineUi());
        await vm.LoadAsync("Page title");
        Assert.Empty(vm.Rows);
        Assert.False(Assert.Single(vm.Links).SignedIn);
    }

    [Fact]
    public async Task Progress_updates_before_the_service_call_returns_and_survives_completion()
    {
        var fake = new FakeService([Track(TrackerIds.AniList, "From the phone")], []);
        var vm = new TrackingViewModel(41, fake, null, new InlineUi());
        await vm.LoadAsync("Page title");
        fake.GateSave();
        var save = vm.SetProgressAsync(TrackerIds.AniList, 5);
        Assert.Equal(5, vm.Rows.Single(r => r.SyncId == TrackerIds.AniList).Progress);
        fake.ReleaseSave();
        await save;
        Assert.Equal(5, vm.Rows.Single(r => r.SyncId == TrackerIds.AniList).Progress);
        Assert.Single(fake.Saved);
        Assert.Equal(5, fake.Saved[0].LastChapterRead);
    }

    [Fact]
    public async Task A_press_is_announced_before_the_site_has_answered()
    {
        var fake = new FakeService([Track(TrackerIds.AniList, "Linked", progress: 3)], []);
        var vm = new TrackingViewModel(41, fake, null, new InlineUi());
        await vm.LoadAsync("Page title");
        var shown = new List<(double, string)>();
        vm.Changed += (_, _) => shown.Add((vm.Rows.Single().Progress, vm.Rows.Single().StatusLabel));
        fake.GateSave();
        var one = vm.SetProgressAsync(TrackerIds.AniList, vm.Rows.Single().Progress + 1);
        var two = vm.SetProgressAsync(TrackerIds.AniList, vm.Rows.Single().Progress + 1);
        var three = vm.SetStatusAsync(TrackerIds.AniList, 2);
        Assert.Equal([(4, "Reading"), (5, "Reading"), (5, "Completed")], shown);
        fake.ReleaseSave();
        await Task.WhenAll(one, two, three);
    }

    [Theory]
    [InlineData(60, 1, "Reading")]
    [InlineData(60, 4, "Plan to read")]
    [InlineData(60, 5, "Dropped")]
    [InlineData(60, 0, "Not followed")]
    [InlineData(0, 1, "Reading")]
    [InlineData(0, 4, "Plan to read")]
    public async Task MangaDex_lists_have_the_phones_words_also_when_they_came_from_Neko(int syncId, int status, string label)
    {
        var fake = new FakeService([Track(syncId, "From the phone", status: status, url: "https://mangadex.org/title/1")], []);
        var vm = new TrackingViewModel(41, fake, null, new InlineUi());
        await vm.LoadAsync("Page title");
        var row = vm.Rows.Single();
        Assert.Equal("MangaDex MDList", row.TrackerName);
        Assert.Equal(TrackerIds.MdList, row.Service);
        Assert.Equal(label, row.StatusLabel);
        Assert.Equal(11, row.ScoreOptions.Count);
        await vm.SetStatusAsync(syncId, 2);
        Assert.Equal("Completed", vm.Rows.Single().StatusLabel);
        Assert.Equal((syncId, 2), (fake.Saved.Single().SyncId, fake.Saved.Single().Status));
    }

    [Fact]
    public async Task Bangumi_keeps_its_own_order_of_statuses()
    {
        var fake = new FakeService([Track(5, "From the phone", status: 3)], []);
        var vm = new TrackingViewModel(41, fake, null, new InlineUi());
        await vm.LoadAsync("Page title");
        Assert.Equal("Reading", vm.Rows.Single().StatusLabel);
    }

    [Fact]
    public async Task A_failing_service_call_restores_the_previous_value_and_reports_an_error()
    {
        var fake = new FakeService([Track(TrackerIds.AniList, "From the phone", progress: 3)], []);
        var failed = new List<string>();
        var vm = new TrackingViewModel(41, fake, null, new InlineUi());
        await vm.LoadAsync("Page title");
        vm.Failed += (_, name) => failed.Add(name);
        fake.GateSave();
        var save = vm.SetProgressAsync(TrackerIds.AniList, 5);
        Assert.Equal(5, vm.Rows.Single().Progress);
        fake.FailSave(new HttpRequestException("offline"));
        await save;
        Assert.Equal(3, vm.Rows.Single().Progress);
        Assert.Equal(["AniList"], failed);
    }

    [Fact]
    public async Task Progress_is_clamped_between_zero_and_the_known_total()
    {
        var fake = new FakeService([Track(TrackerIds.AniList, "From the phone", progress: 3, total: 8)], []);
        var vm = new TrackingViewModel(41, fake, null, new InlineUi());
        await vm.LoadAsync("Page title");
        await vm.SetProgressAsync(TrackerIds.AniList, -3);
        Assert.Equal(0, vm.Rows.Single().Progress);
        await vm.SetProgressAsync(TrackerIds.AniList, 99);
        Assert.Equal(8, vm.Rows.Single().Progress);
        Assert.Equal(8, fake.Saved.Last().LastChapterRead);
    }

    [Fact]
    public async Task Setting_the_score_and_status_writes_the_edited_track()
    {
        var fake = new FakeService(
            [Track(TrackerIds.Kitsu, "Linked", status: 1), Track(TrackerIds.AniList, "Phone", score: 70)],
            [new FakeTracker(TrackerIds.Kitsu, "Kitsu", signedIn: true)]);
        var vm = new TrackingViewModel(41, fake, null, new InlineUi());
        await vm.LoadAsync("Page title");
        await vm.SetStatusAsync(TrackerIds.Kitsu, 2);
        var kitsu = vm.Rows.Single(r => r.SyncId == TrackerIds.Kitsu);
        Assert.Equal("Completed", kitsu.StatusLabel);
        Assert.Equal(2, fake.Saved.Single(t => t.SyncId == TrackerIds.Kitsu).Status);
        await vm.SetScoreAsync(TrackerIds.AniList, 75);
        Assert.Equal(75, vm.Rows.Single(r => r.SyncId == TrackerIds.AniList).Score);
    }

    [Fact]
    public async Task Remove_deletes_the_row_and_unbinds()
    {
        var fake = new FakeService([Track(TrackerIds.AniList, "From the phone")], []);
        var vm = new TrackingViewModel(41, fake, null, new InlineUi());
        await vm.LoadAsync("Page title");
        await vm.RemoveAsync(TrackerIds.AniList);
        Assert.Empty(vm.Rows);
        Assert.Equal([TrackerIds.AniList], fake.Unbound);
    }

    [Fact]
    public async Task Binding_a_search_result_adds_a_row()
    {
        var fake = new FakeService([], [new FakeTracker(TrackerIds.Kitsu, "Kitsu", signedIn: true)]);
        var vm = new TrackingViewModel(41, fake, null, new InlineUi()) { HighestRead = 4 };
        await vm.LoadAsync("Page title");
        var results = await vm.SearchAsync(TrackerIds.Kitsu, "tonari");
        Assert.Single(results);
        await vm.BindAsync(TrackerIds.Kitsu, results[0]);
        var row = vm.Rows.Single(r => r.SyncId == TrackerIds.Kitsu);
        Assert.Equal(4, row.Progress);
        Assert.Equal("Kitsu", row.TrackerName);
        Assert.Equal(4, fake.Stored.Single(t => t.SyncId == TrackerIds.Kitsu).LastChapterRead);
    }

    [Fact]
    public async Task A_phone_only_row_reports_its_writable_fields_and_a_signed_out_native_row_reports_none()
    {
        var fake = new FakeService(
            [Track(TrackerIds.AniList, "Phone", url: "https://anilist.co/manga/1"), Track(TrackerIds.Kitsu, "Linked", url: "https://kitsu.app/manga/9")],
            [new FakeTracker(TrackerIds.Kitsu, "Kitsu", signedIn: false)]);
        var vm = new TrackingViewModel(41, fake, null, new InlineUi());
        await vm.LoadAsync("Page title");
        var phone = vm.Rows.Single(r => r.SyncId == TrackerIds.AniList);
        Assert.True(phone.CanEditStatus);
        Assert.True(phone.CanEditProgress);
        Assert.True(phone.CanEditScore);
        Assert.Equal("Reading", phone.StatusLabel);
        Assert.Equal("https://anilist.co/manga/1", phone.Url);
        var signedOut = vm.Rows.Single(r => r.SyncId == TrackerIds.Kitsu);
        Assert.False(signedOut.CanEditStatus);
        Assert.False(signedOut.CanEditProgress);
        Assert.False(signedOut.CanEditScore);
    }

    [Fact]
    public async Task Open_links_appear_for_linked_services_without_a_track()
    {
        var fake = new FakeService(
            [Track(TrackerIds.AniList, "From the phone")],
            [new FakeTracker(TrackerIds.MangaUpdates, "MangaUpdates", signedIn: false)]);
        var links = new FakeLinkSource(
            new TrackerWebLink(TrackerIds.MyAnimeList, "MyAnimeList", "https://myanimelist.net/manga/2488"),
            new TrackerWebLink(TrackerIds.AniList, "AniList", "https://anilist.co/manga/30013"),
            new TrackerWebLink(TrackerIds.MangaUpdates, "MangaUpdates", "https://www.mangaupdates.com/series/8kzzzqx"));
        var vm = new TrackingViewModel(41, fake, links, new InlineUi());
        await vm.LoadAsync("Page title");

        var mal = vm.OpenLinks.Single(r => r.TrackerId == TrackerIds.MyAnimeList);
        Assert.Equal("https://myanimelist.net/manga/2488", mal.Url);
        Assert.Equal("https://www.mangaupdates.com/series/8kzzzqx", vm.Links.Single(r => r.TrackerId == TrackerIds.MangaUpdates).Url);
        Assert.DoesNotContain(vm.OpenLinks, r => r.TrackerId == TrackerIds.AniList);
    }

    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public async Task Every_tracker_is_listed_once(bool signedIn)
    {
        var fake = new FakeService(
            [Track(TrackerIds.AniList, "From the phone")],
            [new FakeTracker(TrackerIds.Kitsu, "Kitsu", signedIn: false), new FakeTracker(TrackerIds.MangaUpdates, "MangaUpdates", signedIn)]);
        var links = new FakeLinkSource(
            new TrackerWebLink(TrackerIds.MyAnimeList, "MyAnimeList", "https://myanimelist.net/manga/2488"),
            new TrackerWebLink(TrackerIds.AniList, "AniList", "https://anilist.co/manga/30013"),
            new TrackerWebLink(TrackerIds.MangaUpdates, "MangaUpdates", "https://www.mangaupdates.com/series/8kzzzqx"));
        var vm = new TrackingViewModel(41, fake, links, new InlineUi());
        await vm.LoadAsync("Page title");

        var listed = vm.Rows.Select(r => r.SyncId).Concat(vm.Links.Select(l => l.TrackerId)).Concat(vm.OpenLinks.Select(l => l.TrackerId));
        Assert.Equal([TrackerIds.MyAnimeList, TrackerIds.AniList, TrackerIds.Kitsu, TrackerIds.MangaUpdates], listed.Order());
    }

    [Fact]
    public async Task Removing_a_track_reveals_the_open_link_for_that_service()
    {
        var fake = new FakeService(
            [Track(TrackerIds.MangaUpdates, "Linked earlier", url: "https://www.mangaupdates.com/series/8kzzzqx")],
            [new FakeTracker(TrackerIds.MangaUpdates, "MangaUpdates", signedIn: false)]);
        var links = new FakeLinkSource(new TrackerWebLink(TrackerIds.MangaUpdates, "MangaUpdates", "https://www.mangaupdates.com/series/8kzzzqx"));
        var vm = new TrackingViewModel(41, fake, links, new InlineUi());
        await vm.LoadAsync("Page title");
        Assert.Empty(vm.Links);

        await vm.RemoveAsync(TrackerIds.MangaUpdates);

        Assert.Equal("https://www.mangaupdates.com/series/8kzzzqx", Assert.Single(vm.Links).Url);
        Assert.Empty(vm.OpenLinks);
    }

    [Fact]
    public async Task Open_links_are_listed_beside_a_signed_out_tracker()
    {
        var fake = new FakeService([], [new FakeTracker(TrackerIds.Kitsu, "Kitsu", signedIn: false)]);
        var links = new FakeLinkSource(new TrackerWebLink(TrackerIds.AniList, "AniList", "https://anilist.co/manga/30013"));
        var vm = new TrackingViewModel(41, fake, links, new InlineUi());
        await vm.LoadAsync("Page title");
        var row = Assert.Single(vm.OpenLinks);
        Assert.Equal("https://anilist.co/manga/30013", row.Url);
    }

    private sealed class InlineUi : IUiThread
    {
        public void Post(Action work) => work();
    }

    private sealed class FakeLinkSource(params TrackerWebLink[] seed) : ITrackerLinkSource
    {
        public Task<IReadOnlyList<TrackerWebLink>> GetLinksAsync(long mangaId, CancellationToken ct = default) =>
            Task.FromResult<IReadOnlyList<TrackerWebLink>>([.. seed]);
    }

    private sealed class FakeService(IReadOnlyList<BackupTracking> seed, IReadOnlyList<ITracker> trackers) : ITrackService
    {
        private readonly List<BackupTracking> stored = [.. seed];
        private TaskCompletionSource? saveGate;

        public List<BackupTracking> Saved { get; } = [];
        public List<int> Unbound { get; } = [];
        public IReadOnlyList<BackupTracking> Stored => stored;

        public IReadOnlyList<ITracker> Trackers { get; } = trackers;

        public ITracker? Tracker(int syncId) => Trackers.FirstOrDefault(t => t.Id == syncId);

        public Task<IReadOnlyList<BackupTracking>> GetAsync(long mangaId, CancellationToken ct = default) =>
            Task.FromResult<IReadOnlyList<BackupTracking>>([.. stored]);

        public Task<BackupTracking> BindAsync(long mangaId, ITracker tracker, TrackSearchResult result, double highestRead, CancellationToken ct = default)
        {
            var track = new BackupTracking { SyncId = tracker.Id, Title = result.Title, TrackingUrl = result.Url ?? string.Empty, TotalChapters = result.TotalChapters, Status = 1, LastChapterRead = (float)highestRead };
            stored.RemoveAll(t => t.SyncId == tracker.Id);
            stored.Add(track.Clone());
            return Task.FromResult(track);
        }

        public Task UnbindAsync(long mangaId, int syncId, CancellationToken ct = default)
        {
            Unbound.Add(syncId);
            stored.RemoveAll(t => t.SyncId == syncId);
            return Task.CompletedTask;
        }

        public Task SaveAsync(long mangaId, BackupTracking before, BackupTracking edited, CancellationToken ct = default)
        {
            Saved.Add(edited.Clone());
            var index = stored.FindIndex(t => t.SyncId == edited.SyncId);
            if (index >= 0)
            {
                stored[index] = edited.Clone();
            }
            return saveGate is null ? Task.CompletedTask : saveGate.Task;
        }

        public Task RefreshAsync(long mangaId, CancellationToken ct = default) => Task.CompletedTask;

        public void GateSave() => saveGate = new(TaskCreationOptions.RunContinuationsAsynchronously);

        public void ReleaseSave() => saveGate?.TrySetResult();

        public void FailSave(Exception failure) => saveGate?.TrySetException(failure);
    }

    private sealed class FakeTracker(int id, string name, bool signedIn) : ITracker
    {
        public int Id { get; } = id;

        public string Name { get; } = name;

        public bool SignedIn { get; } = signedIn;

        public IReadOnlyList<TrackStatus> Statuses { get; } =
        [
            new(1, "Reading"),
            new(2, "Completed"),
            new(3, "On hold"),
            new(4, "Dropped"),
            new(5, "Plan to read"),
        ];

        public int ReadingStatus => 1;

        public int CompletedStatus => 2;

        public int PlanStatus => 5;

        public int MaxScore => 10;

        public Task LoginAsync(string username, string password, CancellationToken ct = default) => Task.CompletedTask;

        public void Logout()
        {
        }

        public Task<IReadOnlyList<TrackSearchResult>> SearchAsync(string query, CancellationToken ct = default) =>
            Task.FromResult<IReadOnlyList<TrackSearchResult>>([new TrackSearchResult(9, query + " result", "https://example.test/manga/9", null, 12, "summary")]);

        public Task<BackupTracking> BindAsync(TrackSearchResult result, CancellationToken ct = default) =>
            Task.FromResult(new BackupTracking { SyncId = Id, Title = result.Title, TrackingUrl = result.Url ?? string.Empty, Status = 5 });

        public Task<BackupTracking?> RefreshAsync(BackupTracking track, CancellationToken ct = default) => Task.FromResult<BackupTracking?>(track);

        public Task UpdateAsync(BackupTracking track, CancellationToken ct = default) => Task.CompletedTask;
    }
}

public sealed class BrowserTrackerRowTests
{
    private static BackupTracking Track(float score) =>
        new() { SyncId = TrackerIds.AniList, MediaId = 104, Title = "Yotsuba&!", LastChapterRead = 3, Status = 1, Score = score };

    private static async Task<TrackingViewModel> OpenAsync(string? app, string? session, params BackupTracking[] tracks)
    {
        var tracker = new AniListTracker(new HttpClient(), new Kept(session), app);
        var vm = new TrackingViewModel(1, new Service(tracker, tracks), null, new Ui());
        await vm.LoadAsync("Yotsuba&!");
        return vm;
    }

    private static string Session(string format, int year = 2099, bool ended = false) =>
        $$"""{"App":"1","Token":"t","Refresh":null,"Expires":"{{year}}-01-01T00:00:00+00:00","User":"77","UserName":"reader","ScoreFormat":"{{format}}","Ended":{{(ended ? "true" : "false")}}}""";

    [Theory]
    [InlineData(null, null, "This build can't sign in")]
    [InlineData("1", null, "")]
    [InlineData("1", "ended", "Needs a new sign-in")]
    [InlineData("1", "live", "")]
    public async Task An_unlinked_tracker_says_where_it_stands(string? app, string? session, string state)
    {
        var vm = await OpenAsync(app, session is null ? null : Session("POINT_10", ended: session == "ended"));
        Assert.Equal(state, Assert.Single(vm.Links).State);
    }

    [Fact]
    public async Task A_rating_is_picked_and_shown_in_the_readers_own_format()
    {
        var vm = await OpenAsync("1", Session("POINT_5"), Track(score: 70));
        Assert.Equal("4 ★", Assert.Single(vm.Rows).ScoreText);

        await vm.SetScoreAsync(TrackerIds.AniList, vm.Rows[0].ScoreOptions[^1].Value);

        Assert.Equal("5 ★", vm.Rows[0].ScoreText);
        Assert.Equal(90, vm.Rows[0].Score);
    }

    [Theory]
    [InlineData(null)]
    [InlineData("ended")]
    public async Task A_title_linked_on_the_phone_stays_editable_without_a_sign_in_on_the_pc(string? session)
    {
        var vm = await OpenAsync(null, session is null ? null : Session("POINT_10", ended: true), Track(score: 70));
        var row = Assert.Single(vm.Rows);
        Assert.True(row.CanEditStatus && row.CanEditProgress && row.CanEditScore);
        Assert.Equal(session is null ? "signed out" : "needs a new sign-in", row.Subtitle);
    }

    private sealed class Ui : IUiThread
    {
        public void Post(Action work) => work();
    }

    private sealed class Kept(string? secret) : ITrackerCredentials
    {
        public string? Read(int trackerId) => secret;

        public void Write(int trackerId, string? value) => secret = value;
    }

    private sealed class Service(ITracker tracker, BackupTracking[] tracks) : ITrackService
    {
        public IReadOnlyList<ITracker> Trackers => [tracker];

        public ITracker? Tracker(int syncId) => syncId == tracker.Id ? tracker : null;

        public Task<IReadOnlyList<BackupTracking>> GetAsync(long mangaId, CancellationToken ct = default) => Task.FromResult<IReadOnlyList<BackupTracking>>(tracks);

        public Task<BackupTracking> BindAsync(long mangaId, ITracker to, TrackSearchResult result, double highestRead, CancellationToken ct = default) => throw new NotSupportedException();

        public Task UnbindAsync(long mangaId, int syncId, CancellationToken ct = default) => throw new NotSupportedException();

        public Task SaveAsync(long mangaId, BackupTracking before, BackupTracking edited, CancellationToken ct = default) => Task.CompletedTask;

        public Task RefreshAsync(long mangaId, CancellationToken ct = default) => Task.CompletedTask;
    }
}
