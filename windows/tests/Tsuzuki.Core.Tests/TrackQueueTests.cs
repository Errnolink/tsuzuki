using System.Net;
using Google.Protobuf;
using Tsuzuki.Core.Proto;
using Tsuzuki.Core.Storage;
using Tsuzuki.Core.Sync;
using Tsuzuki.Core.Tracking;
using Xunit;

namespace Tsuzuki.Core.Tests;

public sealed class TrackQueueTests : IDisposable
{
    private const long MdSource = 2499283573021220255;
    private const string MangaUrl = "/manga/58be6aa6-06cb-4ca5-bd20-f1392ce451fb";

    private readonly (LibraryDatabase Db, SqliteLibraryStore Store) library = TestLib.NewLibrary();
    private readonly SyncHub hub;
    private readonly HttpClient client;
    private readonly Site site = new();
    private readonly AutoClock clock = new() { Held = true };

    public TrackQueueTests()
    {
        hub = new SyncHub(library.Db, library.Store, preferredPort: 0);
        hub.StartAsync().GetAwaiter().GetResult();
        client = new HttpClient { BaseAddress = new Uri($"http://127.0.0.1:{hub.Status.Port}") };
    }

    public void Dispose()
    {
        client.Dispose();
        hub.Dispose();
        library.Db.Dispose();
    }

    private TrackService Service => field ??= new(library.Db, library.Store, [site], clock);

    private async Task<BackupMessageReply> SyncAsync(BackupManga manga, long cursor, bool full)
    {
        using var request = new HttpRequestMessage(HttpMethod.Post, "/api/sync/v2/merge");
        request.Headers.TryAddWithoutValidation("X-API-Token", hub.GetPairing().ApiKey);
        request.Headers.TryAddWithoutValidation("X-Device-ID", "phone");
        request.Headers.TryAddWithoutValidation("X-Device-Name", "Phone");
        request.Headers.TryAddWithoutValidation("X-Sync-Cursor", cursor.ToString());
        if (full) request.Headers.TryAddWithoutValidation("X-Sync-Full", "true");
        request.Content = new ByteArrayContent(TestLib.Backup(manga).ToByteArray());
        request.Content.Headers.ContentType = new System.Net.Http.Headers.MediaTypeHeaderValue("application/octet-stream");
        using var response = await client.SendAsync(request);
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        return new(response.Headers.TryGetValues("X-Sync-Cursor", out var next) ? long.Parse(next.First()) : cursor);
    }

    private static BackupManga Tracked(long version, long modified, BackupTracking track)
    {
        var manga = TestLib.Manga(MdSource, MangaUrl, "Yotsuba", version: (int)version, modified: modified);
        manga.Favorite = true;
        manga.Tracking.Add(track);
        return manga;
    }

    private static BackupTracking Track(float chapter, float score = 0, int status = 1) =>
        new() { SyncId = TrackerIds.AniList, MediaId = 104, LibraryId = 7, Title = "Yotsuba&!", LastChapterRead = chapter, Score = score, Status = status };

    private async Task<long> LinkedAsync(BackupTracking track)
    {
        await SyncAsync(Tracked(1, 1000, track), 0, full: true);
        return (await library.Store.FindMangaIdAsync(MdSource, MangaUrl))!.Value;
    }

    private async Task<BackupTracking> StoredAsync(long id) => Assert.Single(await library.Store.GetTrackingAsync(id));

    [Fact]
    public async Task A_change_that_waited_never_lowers_what_the_phone_sent_meanwhile()
    {
        var id = await LinkedAsync(Track(3));
        site.Offline = true;
        await Service.ChapterReadAsync(id, 5);
        site.Offline = false;
        site.Entry = Track(9, score: 80);
        clock.Advance(TimeSpan.FromHours(1));

        await Service.DrainAsync();

        Assert.Equal(9f, site.Entry.LastChapterRead);
        Assert.Equal(80f, site.Entry.Score);
        Assert.Empty(site.Sent);
        Assert.Equal(0, await Service.PendingAsync());
        Assert.Equal(9f, (await StoredAsync(id)).LastChapterRead);
    }

    [Fact]
    public async Task A_chapter_the_phone_already_sent_is_not_sent_again_by_the_pc()
    {
        var id = await LinkedAsync(Track(3));
        site.Entry = Track(5);

        await Service.ChapterReadAsync(id, 5);

        Assert.Empty(site.Sent);
        Assert.Equal(0, await Service.PendingAsync());
    }

    [Fact]
    public async Task An_answer_lost_on_the_way_back_does_not_send_the_change_twice()
    {
        var id = await LinkedAsync(Track(3));
        site.Entry = Track(3);
        site.LoseNextAnswer = true;

        await Service.ChapterReadAsync(id, 4);
        clock.Advance(TimeSpan.FromHours(1));
        await Service.DrainAsync();

        Assert.Equal([4f], site.Sent.Select(t => t.LastChapterRead));
        Assert.Equal(0, await Service.PendingAsync());
    }

    [Fact]
    public async Task A_chapter_finished_while_the_one_before_is_being_sent_is_sent_too()
    {
        var id = await LinkedAsync(Track(3));
        site.Entry = Track(3);
        site.Hold = new TaskCompletionSource();

        var first = Service.ChapterReadAsync(id, 4);
        await site.Reached.Task.WaitAsync(TimeSpan.FromSeconds(10));
        await Service.ChapterReadAsync(id, 5);
        site.Hold.SetResult();
        await first;

        Assert.Equal(5f, site.Entry.LastChapterRead);
        Assert.Equal(0, await Service.PendingAsync());
    }

    [Fact]
    public async Task A_rating_changed_on_the_phone_survives_an_older_page_saving_the_status()
    {
        var id = await LinkedAsync(Track(3, score: 50));
        site.Entry = Track(3, score: 50);
        var shown = await StoredAsync(id);
        await library.Store.EditTrackingAsync(id, tracks =>
        {
            tracks[0].Score = 90;
            tracks[0].Private = true;
            return true;
        });
        site.Entry.Score = 90;

        var edited = shown.Clone();
        edited.Status = 3;
        await Service.SaveAsync(id, shown, edited);

        var stored = await StoredAsync(id);
        Assert.Equal((3, 90f, true), (stored.Status, stored.Score, stored.Private));
        Assert.Equal((3, 90f), (site.Entry.Status, site.Entry.Score));
    }

    [Fact]
    public async Task A_rating_given_offline_is_not_undone_by_opening_the_title_later()
    {
        var id = await LinkedAsync(Track(3, score: 50));
        site.Entry = Track(3, score: 50);
        var shown = await StoredAsync(id);
        var edited = shown.Clone();
        edited.Score = 90;
        site.Offline = true;
        await Service.SaveAsync(id, shown, edited);
        site.Offline = false;

        await Service.RefreshAsync(id);
        Assert.Equal(90f, (await StoredAsync(id)).Score);
        clock.Advance(TimeSpan.FromHours(1));
        await Service.DrainAsync();

        Assert.Equal(90f, site.Entry.Score);
    }

    [Fact]
    public async Task A_chapter_set_back_by_hand_reaches_the_site()
    {
        var id = await LinkedAsync(Track(9));
        site.Entry = Track(9);
        var shown = await StoredAsync(id);
        var edited = shown.Clone();
        edited.LastChapterRead = 4;

        await Service.SaveAsync(id, shown, edited);

        Assert.Equal(4f, site.Entry.LastChapterRead);
        Assert.Equal(4f, (await StoredAsync(id)).LastChapterRead);
    }

    [Fact]
    public async Task Removing_a_rating_by_hand_reaches_the_site()
    {
        var id = await LinkedAsync(Track(3, score: 50));
        site.Entry = Track(3, score: 50);
        var shown = await StoredAsync(id);
        var edited = shown.Clone();
        edited.Score = 0;

        await Service.SaveAsync(id, shown, edited);

        Assert.Equal(0f, site.Entry.Score);
    }

    [Fact]
    public async Task Changes_waiting_for_one_account_are_not_sent_to_another()
    {
        var id = await LinkedAsync(Track(3));
        site.Entry = Track(3);
        site.Offline = true;
        await Service.ChapterReadAsync(id, 5);
        site.Offline = false;
        clock.Advance(TimeSpan.FromHours(1));

        site.Account = "somebody else";
        await Service.DrainAsync();
        Assert.Empty(site.Sent);

        site.Account = "reader";
        await Service.DrainAsync();
        Assert.Equal([5f], site.Sent.Select(t => t.LastChapterRead));
    }

    [Fact]
    public async Task What_the_phone_wrote_while_apart_survives_a_newer_pc_copy()
    {
        var first = await SyncAsync(Tracked(1, 1000, Track(3)), 0, full: true);
        var id = (await library.Store.FindMangaIdAsync(MdSource, MangaUrl))!.Value;
        site.Offline = true;
        await Service.ChapterReadAsync(id, 5);
        await Service.ChapterReadAsync(id, 6);
        await Service.ChapterReadAsync(id, 7);

        var phone = Track(20, score: 80, status: 2);
        phone.Private = true;
        phone.StartedReadingDate = 500;
        phone.FinishedReadingDate = 9_000_000_000_000;
        await SyncAsync(Tracked(2, 2000, phone), first.Cursor, full: false);

        var stored = await StoredAsync(id);
        Assert.Equal((20f, 80f, 2, true), (stored.LastChapterRead, stored.Score, stored.Status, stored.Private));
        Assert.Equal((500L, 9_000_000_000_000L), (stored.StartedReadingDate, stored.FinishedReadingDate));
    }

    [Fact]
    public async Task Fields_the_pc_does_not_know_survive_reading_editing_and_refreshing()
    {
        var known = Track(3);
        var newer = BackupTracking.Parser.ParseFrom([.. known.ToByteArray(), 0xC2, 0x3E, 0x03, 0x61, 0x62, 0x63]);
        var id = await LinkedAsync(newer);
        site.Entry = Track(3);

        await Service.ChapterReadAsync(id, 4);
        var shown = await StoredAsync(id);
        var edited = shown.Clone();
        edited.Score = 70;
        await Service.SaveAsync(id, shown, edited);
        site.Entry.Status = 3;
        await Service.RefreshAsync(id);

        var stored = await StoredAsync(id);
        Assert.Equal(3, stored.Status);
        Assert.True(stored.ToByteArray().AsSpan().IndexOf(new byte[] { 0xC2, 0x3E, 0x03, 0x61, 0x62, 0x63 }) >= 0);
    }

    private sealed record BackupMessageReply(long Cursor);

    private sealed class Site : ITracker
    {
        public BackupTracking Entry { get; set; } = Track(0);
        public List<BackupTracking> Sent { get; } = [];
        public bool Offline { get; set; }
        public bool LoseNextAnswer { get; set; }
        public TaskCompletionSource? Hold { get; set; }
        public TaskCompletionSource Reached { get; } = new();
        public string? Account { get; set; } = "reader";
        public int Id => TrackerIds.AniList;
        public string Name => "AniList";
        public bool SignedIn => true;
        public IReadOnlyList<TrackStatus> Statuses { get; } = [new(1, "Reading"), new(2, "Completed"), new(3, "Paused"), new(5, "Plan to read")];
        public int ReadingStatus => 1;
        public int CompletedStatus => 2;
        public int PlanStatus => 5;
        public int MaxScore => 100;

        public Task LoginAsync(string username, string password, CancellationToken ct = default) => Task.CompletedTask;

        public void Logout()
        {
        }

        public Task<IReadOnlyList<TrackSearchResult>> SearchAsync(string query, CancellationToken ct = default) => throw new NotSupportedException();

        public Task<BackupTracking> BindAsync(TrackSearchResult result, CancellationToken ct = default) => Task.FromResult(Entry.Clone());

        public Task<BackupTracking?> RefreshAsync(BackupTracking track, CancellationToken ct = default)
        {
            if (Offline) throw new HttpRequestException("offline");
            var copy = track.Clone();
            copy.LastChapterRead = Entry.LastChapterRead;
            copy.Score = Entry.Score;
            copy.Status = Entry.Status;
            copy.Private = Entry.Private;
            return Task.FromResult<BackupTracking?>(copy);
        }

        public async Task UpdateAsync(BackupTracking track, CancellationToken ct = default)
        {
            if (Offline) throw new HttpRequestException("offline");
            Reached.TrySetResult();
            if (Hold is { } hold) await hold.Task;
            Sent.Add(track.Clone());
            Entry = track.Clone();
            if (LoseNextAnswer)
            {
                LoseNextAnswer = false;
                throw new HttpRequestException("answer lost");
            }
        }
    }
}
