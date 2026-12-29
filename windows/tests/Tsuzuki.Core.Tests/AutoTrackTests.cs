using System.Net;
using System.Net.Sockets;
using System.Text;
using System.Text.Json;
using Tsuzuki.Core.Library;
using Tsuzuki.Core.Proto;
using Tsuzuki.Core.Sources;
using Tsuzuki.Core.Sources.MangaDex;
using Tsuzuki.Core.Storage;
using Tsuzuki.Core.Tracking;
using Xunit;

namespace Tsuzuki.Core.Tests;

[Collection("MangaDexLinkFeed")]
public sealed class AutoTrackTests : IDisposable
{
    private const string Uuid = "58be6aa6-06cb-4ca5-bd20-f1392ce451fb";
    private const string Uuid2 = "c3ea1b9e-5a0b-4e7f-9a4c-2f1d3b5c6a7e";
    private const string Uuid3 = "d4fb2c0f-6b1c-4f80-8b5d-3a2e4c6d7b8f";
    private const string Uuid4 = "0f9a3e51-7c2d-4b6a-9e0f-1a2b3c4d5e6f";
    private const string Uuid5 = "a1b2c3d4-e5f6-4a7b-8c9d-0e1f2a3b4c5d";
    private static readonly long MdSource = MangaDexIds.For("en");

    private readonly (LibraryDatabase Db, SqliteLibraryStore Store) library = TestLib.NewLibrary();
    private readonly Clock clock = new();
    private readonly ViewHandler handler = new();

    public void Dispose() => library.Db.Dispose();

    private MangaDexLinkStore Links => new(library.Db, library.Store);

    private TrackService Service(params ITracker[] trackers) => new(library.Db, library.Store, trackers, clock);

    private AutoTrackLinker Linker(params ITracker[] trackers) =>
        new(library.Store, Service(trackers), Links, new MangaDexClient(new HttpClient(handler)), trackers, clock);

    private async Task<long> AddMangaAsync(string uuid, bool favourite = true, double[]? read = null)
    {
        var id = await library.Store.UpsertFromSourceAsync(MdSource, new SManga("/manga/" + uuid, "Yotsuba&!"));
        if (favourite)
        {
            await library.Store.SetFavoriteAsync(id, true);
        }
        if (read is { Length: > 0 })
        {
            await library.Store.SyncChaptersFromSourceAsync(id,
                read.Select(n => new SChapter("/c/" + n, n.ToString(System.Globalization.CultureInfo.InvariantCulture)) { ChapterNumber = n }).ToList());
            foreach (var chapter in await library.Store.GetChaptersAsync(id))
            {
                if (read.Contains(chapter.ChapterNumber))
                {
                    await library.Store.SetChapterProgressAsync(chapter.ChapterId, 0, true);
                }
            }
        }
        return id;
    }

    private async Task StoreLinksAsync(string uuid, string rating, params (string Service, string Id)[] links)
    {
        await Links.StoreAsync(uuid, rating, links.Select(l => new KeyValuePair<string, string>(l.Service, l.Id)), clock.GetUtcNow());
    }

    private static BackupTracking? SingleTrack(IReadOnlyList<BackupTracking> tracks, int syncId) => tracks.FirstOrDefault(t => t.SyncId == syncId);

    [Fact]
    public async Task Links_parse_from_a_view_with_tracker_ids_and_store_exactly_those_ids()
    {
        var response = await ParseAsync(View(rating: "safe", links: """{"al":"30013","mal":"2488","mu":"8kzzzqx"}"""));
        var attributes = response.Data!.Attributes!;
        Assert.Equal(
            new Dictionary<string, string> { ["al"] = "30013", ["mal"] = "2488", ["mu"] = "8kzzzqx" },
            attributes.Links);

        await Links.StoreAsync(Uuid, attributes.ContentRating, attributes.Links, clock.GetUtcNow());
        var stored = await Links.GetAsync(Uuid);
        Assert.NotNull(stored);
        Assert.Equal("safe", stored.ContentRating);
        Assert.Equal(["al", "mal", "mu"], stored.Links.Select(l => l.Service).ToArray());
        Assert.Equal("30013", stored.Links.First(l => l.Service == "al").ExternalId);
        Assert.Equal("2488", stored.Links.First(l => l.Service == "mal").ExternalId);
        Assert.Equal("8kzzzqx", stored.Links.First(l => l.Service == "mu").ExternalId);
    }

    [Fact]
    public async Task An_empty_links_array_and_a_missing_links_key_store_no_ids()
    {
        var empty = await ParseAsync(View(rating: "safe", links: "[]"));
        Assert.NotNull(empty.Data!.Attributes!.Links);
        await Links.StoreAsync(Uuid, empty.Data.Attributes.ContentRating, empty.Data.Attributes.Links, clock.GetUtcNow());
        Assert.Empty((await Links.GetAsync(Uuid))!.Links);

        var absent = await ParseAsync(View(rating: "safe", links: null));
        Assert.Null(absent.Data!.Attributes!.Links);
        await Links.StoreAsync(Uuid, absent.Data.Attributes.ContentRating, absent.Data.Attributes.Links, clock.GetUtcNow());
        Assert.Empty((await Links.GetAsync(Uuid))!.Links);
    }

    [Fact]
    public async Task A_refresh_replaces_the_stored_ids()
    {
        await StoreLinksAsync(Uuid, "safe", ("mu", "8kzzzqx"), ("al", "30013"));
        await StoreLinksAsync(Uuid, "safe", ("mu", "97103"));
        var stored = await Links.GetAsync(Uuid);
        var link = Assert.Single(stored!.Links);
        Assert.Equal(("mu", "97103"), (link.Service, link.ExternalId));
    }

    [Fact]
    public async Task A_title_details_fetch_publishes_links_into_the_local_store()
    {
        var response = await ParseAsync(View(rating: "safe", links: """{"kt":"promise-cinderella"}"""));
        var stored = new TaskCompletionSource();
        MangaDexLinkFeed.Register(async (uuid, attributes) =>
        {
            if (uuid != Uuid)
            {
                return;
            }
            await Links.StoreAsync(uuid, attributes.ContentRating, attributes.Links, clock.GetUtcNow());
            stored.TrySetResult();
        });
        try
        {
            MangaDexMapper.CreateFull(response.Data!, null, "en", MangaDexCoverQuality.Original);
            await stored.Task.WaitAsync(TimeSpan.FromSeconds(5));
        }
        finally
        {
            MangaDexLinkFeed.Clear();
        }
        var links = await Links.GetAsync(Uuid);
        Assert.Equal("promise-cinderella", links!.Links.Single().ExternalId);
    }

    [Fact]
    public async Task A_linked_title_binds_once_and_a_second_run_does_not_look_it_up_again()
    {
        var id = await AddMangaAsync(Uuid);
        await StoreLinksAsync(Uuid, "safe", ("mu", "8kzzzqx"));
        var tracker = new FakeTracker();
        var linker = Linker(tracker);

        await linker.LinkTitleAsync(id);
        await linker.LinkTitleAsync(id);

        var track = SingleTrack(await library.Store.GetTrackingAsync(id), TrackerIds.MangaUpdates);
        Assert.NotNull(track);
        Assert.Equal(4242, track.MediaId);
        Assert.Equal(1, tracker.LookedUp.Count);
        Assert.Equal(["8kzzzqx"], tracker.LookedUp);
    }

    [Fact]
    public async Task A_title_without_a_link_binds_nothing_and_is_not_retried_for_thirty_days()
    {
        var id = await AddMangaAsync(Uuid);
        handler.View = View(rating: "safe", links: """{"al":"30013"}""");
        var tracker = new FakeTracker();
        var linker = Linker(tracker);

        await linker.LinkTitleAsync(id);
        Assert.Null(SingleTrack(await library.Store.GetTrackingAsync(id), TrackerIds.MangaUpdates));
        Assert.Empty(tracker.LookedUp);
        Assert.True(await Links.MissedAsync(Uuid, "mu", null, clock.GetUtcNow()));
        Assert.Equal(1, handler.Requests.Count);

        clock.Advance(TimeSpan.FromDays(29));
        await linker.LinkTitleAsync(id);
        Assert.Empty(tracker.LookedUp);
        Assert.Equal(1, handler.Requests.Count);

        clock.Advance(TimeSpan.FromDays(2));
        handler.View = View(rating: "safe", links: """{"al":"30013","mu":"8kzzzqx"}""");
        await linker.LinkTitleAsync(id);
        var track = SingleTrack(await library.Store.GetTrackingAsync(id), TrackerIds.MangaUpdates);
        Assert.NotNull(track);
        Assert.Equal(["8kzzzqx"], tracker.LookedUp);
        Assert.Equal(2, handler.Requests.Count);
    }

    [Fact]
    public async Task A_tracker_entry_that_is_not_found_is_not_looked_up_again_for_thirty_days()
    {
        var id = await AddMangaAsync(Uuid);
        await StoreLinksAsync(Uuid, "safe", ("mu", "8kzzzqx"));
        var tracker = new FakeTracker { Answer = _ => null };
        var linker = Linker(tracker);

        await linker.LinkTitleAsync(id);
        Assert.Null(SingleTrack(await library.Store.GetTrackingAsync(id), TrackerIds.MangaUpdates));
        Assert.Equal(["8kzzzqx"], tracker.LookedUp);

        clock.Advance(TimeSpan.FromDays(1));
        await linker.LinkTitleAsync(id);
        Assert.Equal(["8kzzzqx"], tracker.LookedUp);
        Assert.True(await Links.MissedAsync(Uuid, "mu", "8kzzzqx", clock.GetUtcNow()));
    }

    [Fact]
    public async Task Erotica_titles_are_skipped_without_binding_or_recording_a_miss()
    {
        var id = await AddMangaAsync(Uuid);
        await StoreLinksAsync(Uuid, "erotica", ("mu", "8kzzzqx"));
        var tracker = new FakeTracker();
        var linker = Linker(tracker);

        await linker.LinkTitleAsync(id);

        Assert.Null(SingleTrack(await library.Store.GetTrackingAsync(id), TrackerIds.MangaUpdates));
        Assert.Empty(tracker.LookedUp);
        Assert.False(await Links.MissedAsync(Uuid, "mu", null, clock.GetUtcNow()));
    }

    [Fact]
    public async Task Local_progress_twelve_with_a_remote_twenty_keeps_twenty()
    {
        var id = await AddMangaAsync(Uuid, read: [12]);
        await StoreLinksAsync(Uuid, "safe", ("mu", "8kzzzqx"));
        var tracker = new FakeTracker { RemoteProgress = 20 };

        await Linker(tracker).LinkTitleAsync(id);

        var track = SingleTrack(await library.Store.GetTrackingAsync(id), TrackerIds.MangaUpdates)!;
        Assert.Equal(20f, track.LastChapterRead);
    }

    [Fact]
    public async Task A_remote_five_with_local_progress_twelve_pushes_twelve()
    {
        var id = await AddMangaAsync(Uuid, read: [12]);
        await StoreLinksAsync(Uuid, "safe", ("mu", "8kzzzqx"));
        var tracker = new FakeTracker { RemoteProgress = 5 };
        var service = Service(tracker);
        var linker = new AutoTrackLinker(library.Store, service, Links, new MangaDexClient(new HttpClient(handler)), [tracker], clock);

        await linker.LinkTitleAsync(id);

        var track = SingleTrack(await library.Store.GetTrackingAsync(id), TrackerIds.MangaUpdates)!;
        Assert.Equal(12f, track.LastChapterRead);
        Assert.Equal([12], tracker.Pushed);
    }

    [Fact]
    public async Task A_merged_title_binds_on_the_parent_id()
    {
        var child = await library.Store.UpsertFromSourceAsync(MangaDexIds.For("ja"), new SManga("/manga/" + Uuid, "Yotsuba"));
        var parent = await library.Store.UpsertFromSourceAsync(LibraryRefresher.MergedSourceId, new SManga("/manga/agg", "Merged Yotsuba"));
        await library.Store.SetFavoriteAsync(parent, true);
        await library.Db.WriteAsync(connection => connection.ExecuteNonQuery(
            "INSERT OR IGNORE INTO merged_ref(parent_id, child_source, child_url, is_info, priority) VALUES ($p, $s, $u, 1, 0)",
            ("$p", (object)parent), ("$s", (object)MangaDexIds.For("ja")), ("$u", "/manga/" + Uuid)));
        await StoreLinksAsync(Uuid, "safe", ("mu", "8kzzzqx"));
        var tracker = new FakeTracker();

        await Linker(tracker).LinkTitleAsync(parent);

        var track = SingleTrack(await library.Store.GetTrackingAsync(parent), TrackerIds.MangaUpdates);
        Assert.NotNull(track);
        Assert.Empty(await library.Store.GetTrackingAsync(child));
    }

    [Fact]
    public async Task A_cancelled_backfill_resumes_after_the_stored_cursor()
    {
        var first = await AddMangaAsync(Uuid);
        var second = await AddMangaAsync(Uuid2);
        var third = await AddMangaAsync(Uuid3);
        foreach (var uuid in new[] { Uuid, Uuid2, Uuid3 })
        {
            await StoreLinksAsync(uuid, "safe", ("mu", "8kzzzqx"));
        }
        var tracker = new FakeTracker();

        var started = Linker(tracker);
        Assert.True(await started.BackfillStepAsync());
        Assert.True(await started.BackfillStepAsync());

        var resumed = Linker(tracker);
        Assert.True(await resumed.BackfillStepAsync());
        Assert.False(await resumed.BackfillStepAsync());

        Assert.NotNull(SingleTrack(await library.Store.GetTrackingAsync(first), TrackerIds.MangaUpdates));
        Assert.NotNull(SingleTrack(await library.Store.GetTrackingAsync(second), TrackerIds.MangaUpdates));
        Assert.NotNull(SingleTrack(await library.Store.GetTrackingAsync(third), TrackerIds.MangaUpdates));
        Assert.Equal(3, tracker.LookedUp.Count);
        Assert.Null(await Links.ReadMetaAsync(MangaDexLinkStore.CursorKey));
    }

    [Fact]
    public async Task A_title_removed_during_the_run_is_not_bound_and_is_not_counted()
    {
        var first = await AddMangaAsync(Uuid);
        var removed = await AddMangaAsync(Uuid2);
        var third = await AddMangaAsync(Uuid3);
        foreach (var uuid in new[] { Uuid, Uuid2, Uuid3 })
        {
            await StoreLinksAsync(uuid, "safe", ("mu", "8kzzzqx"));
        }
        var tracker = new FakeTracker();
        var linker = Linker(tracker);
        Assert.True(await linker.BackfillStepAsync());
        await library.Store.SetFavoriteAsync(removed, false);

        while (await linker.BackfillStepAsync())
        {
        }

        Assert.NotNull(SingleTrack(await library.Store.GetTrackingAsync(first), TrackerIds.MangaUpdates));
        Assert.Empty(await library.Store.GetTrackingAsync(removed));
        Assert.NotNull(SingleTrack(await library.Store.GetTrackingAsync(third), TrackerIds.MangaUpdates));
        Assert.Equal(2, tracker.LookedUp.Count);
        Assert.Empty(tracker.Pushed);
        Assert.Equal("Linked 2 titles to MangaUpdates. 0 have no link.", await Links.ReadMetaAsync(MangaDexLinkStore.SummaryKey));
    }

    [Fact]
    public async Task A_title_merged_into_another_during_the_run_is_not_bound_and_is_not_counted()
    {
        var first = await AddMangaAsync(Uuid);
        var hidden = await AddMangaAsync(Uuid2);
        var third = await AddMangaAsync(Uuid3);
        foreach (var uuid in new[] { Uuid, Uuid2, Uuid3 })
        {
            await StoreLinksAsync(uuid, "safe", ("mu", "8kzzzqx"));
        }
        var tracker = new FakeTracker();
        var linker = Linker(tracker);
        Assert.True(await linker.BackfillStepAsync());
        var parent = await library.Store.UpsertFromSourceAsync(LibraryRefresher.MergedSourceId, new SManga("/manga/agg", "Merged Yotsuba"));
        await library.Store.SetFavoriteAsync(parent, true);
        await library.Db.WriteAsync(connection => connection.ExecuteNonQuery(
            "INSERT OR IGNORE INTO merged_ref(parent_id, child_source, child_url, is_info, priority) VALUES ($p, $s, $u, 1, 0)",
            ("$p", (object)parent), ("$s", (object)MdSource), ("$u", "/manga/" + Uuid2)));

        while (await linker.BackfillStepAsync())
        {
        }

        Assert.NotNull(SingleTrack(await library.Store.GetTrackingAsync(first), TrackerIds.MangaUpdates));
        Assert.Empty(await library.Store.GetTrackingAsync(hidden));
        Assert.NotNull(SingleTrack(await library.Store.GetTrackingAsync(third), TrackerIds.MangaUpdates));
        Assert.Equal(2, tracker.LookedUp.Count);
        Assert.Empty(tracker.Pushed);
        Assert.Equal("Linked 2 titles to MangaUpdates. 0 have no link.", await Links.ReadMetaAsync(MangaDexLinkStore.SummaryKey));
    }

    [Fact]
    public async Task A_completed_backfill_writes_the_summary_sentence()
    {
        var linked = await AddMangaAsync(Uuid);
        await AddMangaAsync(Uuid2);
        await StoreLinksAsync(Uuid, "safe", ("mu", "8kzzzqx"));
        handler.View = View(rating: "safe", links: """{"al":"30013"}""");
        var tracker = new FakeTracker();
        var linker = Linker(tracker);
        while (await linker.BackfillStepAsync())
        {
        }

        Assert.Equal("Linked 1 titles to MangaUpdates. 1 have no link.", await Links.ReadMetaAsync(MangaDexLinkStore.SummaryKey));
        Assert.NotNull(SingleTrack(await library.Store.GetTrackingAsync(linked), TrackerIds.MangaUpdates));
    }

    [Fact]
    public async Task The_setting_gate_stops_triggers_and_the_backfill()
    {
        var id = await AddMangaAsync(Uuid);
        await StoreLinksAsync(Uuid, "safe", ("mu", "8kzzzqx"));
        var tracker = new FakeTracker();
        var linker = Linker(tracker);
        linker.Enabled = false;

        await linker.LinkTitleAsync(id);
        Assert.False(await linker.BackfillStepAsync());

        Assert.Null(SingleTrack(await library.Store.GetTrackingAsync(id), TrackerIds.MangaUpdates));
        Assert.Empty(tracker.LookedUp);
        Assert.Null(await Links.ReadMetaAsync(MangaDexLinkStore.CursorKey));
        Assert.False(await Links.MissedAsync(Uuid, "mu", null, clock.GetUtcNow()));
    }

    [Fact]
    public async Task Open_links_list_every_linked_service_with_its_canonical_url()
    {
        var id = await AddMangaAsync(Uuid);
        await StoreLinksAsync(Uuid, "safe", ("mu", "97103"), ("al", "30013"), ("kt", "promise-cinderella"));

        var rows = await Linker().OpenLinksAsync(id);

        Assert.Equal(
        [
            ("Kitsu", "https://kitsu.app/manga/promise-cinderella"),
            ("MangaUpdates", "https://www.mangaupdates.com/series.html?id=97103"),
            ("AniList", "https://anilist.co/manga/30013"),
        ], rows.Select(r => (r.TrackerName, r.Url)).ToArray());
        Assert.Equal([TrackerIds.Kitsu, TrackerIds.MangaUpdates, TrackerIds.AniList], rows.Select(r => r.TrackerId).ToArray());
    }

    [Fact]
    public async Task A_sign_in_backfill_covers_the_library_through_the_feed_and_triggers()
    {
        var id = await AddMangaAsync(Uuid);
        handler.View = View(rating: "safe", links: """{"mu":"8kzzzqx"}""");
        var tracker = new FakeTracker();
        var linker = Linker(tracker);
        linker.Listen();
        try
        {
            await MangaDexLinkFeed.PublishAsync(Uuid, (await ParseAsync(handler.View)).Data!.Attributes!);
        }
        finally
        {
            MangaDexLinkFeed.Clear();
        }

        Assert.NotNull(SingleTrack(await library.Store.GetTrackingAsync(id), TrackerIds.MangaUpdates));
        Assert.Equal(["8kzzzqx"], tracker.LookedUp);
    }

    private static TrackSearchResult Found() => new(4242, "Yotsuba&!", null, null, 0, null);

    /// <summary>A run that waits at a title has not moved its cursor past it.</summary>
    private async Task AssertTheRunHasNotMoved()
    {
        Assert.True(await Links.ReadMetaAsync(MangaDexLinkStore.CursorKey) is null or "0", "the cursor moved past a title that was not checked");
    }

    private static HttpRequestException NoConnection() => new("An error occurred while sending the request.", new SocketException((int)SocketError.ConnectionRefused));

    [Fact]
    public async Task A_title_the_tracker_cannot_reach_keeps_the_run_at_that_title()
    {
        var id = await AddMangaAsync(Uuid);
        await StoreLinksAsync(Uuid, "safe", ("mu", "8kzzzqx"));
        var down = true;
        var tracker = new FakeTracker
        {
            Lookup = (_, _) => down ? throw NoConnection() : Task.FromResult<TrackSearchResult?>(Found()),
        };
        var linker = Linker(tracker);

        Assert.True(await linker.BackfillStepAsync());
        await AssertTheRunHasNotMoved();

        down = false;
        clock.Advance(TimeSpan.FromSeconds(16));
        Assert.True(await linker.BackfillStepAsync());
        Assert.NotNull(SingleTrack(await library.Store.GetTrackingAsync(id), TrackerIds.MangaUpdates));
        Assert.Equal(["8kzzzqx", "8kzzzqx"], tracker.LookedUp);
    }

    [Fact]
    public async Task A_pause_the_site_asked_for_keeps_the_run_at_that_title_until_it_is_over()
    {
        var id = await AddMangaAsync(Uuid);
        await StoreLinksAsync(Uuid, "safe", ("mu", "8kzzzqx"));
        var paused = true;
        var until = clock.GetUtcNow().AddMinutes(5);
        var tracker = new FakeTracker
        {
            Lookup = (_, _) => paused
                ? throw new SiteBusyException("MangaUpdates asked for a pause. Tsuzuki tries again later.", until)
                : Task.FromResult<TrackSearchResult?>(Found()),
        };
        var linker = Linker(tracker);

        Assert.True(await linker.BackfillStepAsync());
        await AssertTheRunHasNotMoved();

        clock.Advance(TimeSpan.FromMinutes(4));
        Assert.True(await linker.BackfillStepAsync());
        Assert.Equal(1, tracker.LookedUp.Count);

        paused = false;
        clock.Advance(TimeSpan.FromMinutes(2));
        Assert.True(await linker.BackfillStepAsync());
        Assert.NotNull(SingleTrack(await library.Store.GetTrackingAsync(id), TrackerIds.MangaUpdates));
        Assert.Equal(2, tracker.LookedUp.Count);
    }

    [Fact]
    public async Task A_title_that_fails_alone_is_tried_three_times_then_counted_as_not_checked()
    {
        var first = await AddMangaAsync(Uuid);
        var second = await AddMangaAsync(Uuid2);
        await StoreLinksAsync(Uuid, "safe", ("mu", "8kzzzqx"));
        await StoreLinksAsync(Uuid2, "safe", ("mu", "97103"));
        var tracker = new FakeTracker
        {
            Lookup = (externalId, _) => externalId == "8kzzzqx"
                ? throw new HttpRequestException("MangaUpdates returned 404 for /series/8kzzzqx.json", null, HttpStatusCode.NotFound)
                : Task.FromResult<TrackSearchResult?>(Found()),
        };
        var linker = Linker(tracker);

        for (var round = 0; round < 2; round++)
        {
            Assert.True(await linker.BackfillStepAsync());
            await AssertTheRunHasNotMoved();
            clock.Advance(TimeSpan.FromMinutes(1));
        }
        Assert.True(await linker.BackfillStepAsync());
        Assert.Equal(first, long.Parse(await Links.ReadMetaAsync(MangaDexLinkStore.CursorKey) ?? string.Empty, System.Globalization.CultureInfo.InvariantCulture));
        while (await linker.BackfillStepAsync())
        {
        }

        Assert.Equal(["8kzzzqx", "8kzzzqx", "8kzzzqx", "97103"], tracker.LookedUp);
        Assert.Null(SingleTrack(await library.Store.GetTrackingAsync(first), TrackerIds.MangaUpdates));
        Assert.NotNull(SingleTrack(await library.Store.GetTrackingAsync(second), TrackerIds.MangaUpdates));
        Assert.Equal("Linked 1 titles to MangaUpdates. 0 have no link. 1 could not be checked.", await Links.ReadMetaAsync(MangaDexLinkStore.SummaryKey));
    }

    [Fact]
    public async Task A_title_with_no_answer_twelve_times_is_counted_and_the_run_goes_on()
    {
        var first = await AddMangaAsync(Uuid);
        var second = await AddMangaAsync(Uuid2);
        await StoreLinksAsync(Uuid, "safe", ("mu", "8kzzzqx"));
        await StoreLinksAsync(Uuid2, "safe", ("mu", "97103"));
        var tracker = new FakeTracker
        {
            Lookup = (externalId, _) => externalId == "8kzzzqx" ? throw NoConnection() : Task.FromResult<TrackSearchResult?>(Found()),
        };
        var linker = Linker(tracker);

        for (var round = 0; round < 11; round++)
        {
            Assert.True(await linker.BackfillStepAsync());
            await AssertTheRunHasNotMoved();
            clock.Advance(TimeSpan.FromMinutes(6));
        }
        Assert.True(await linker.BackfillStepAsync());
        Assert.Equal(first, long.Parse(await Links.ReadMetaAsync(MangaDexLinkStore.CursorKey) ?? string.Empty, System.Globalization.CultureInfo.InvariantCulture));
        while (await linker.BackfillStepAsync())
        {
        }

        Assert.Equal(12, tracker.LookedUp.Count(externalId => externalId == "8kzzzqx"));
        Assert.Equal(["97103"], tracker.LookedUp.Skip(12));
        Assert.NotNull(SingleTrack(await library.Store.GetTrackingAsync(second), TrackerIds.MangaUpdates));
        Assert.Equal("Linked 1 titles to MangaUpdates. 0 have no link. 1 could not be checked.", await Links.ReadMetaAsync(MangaDexLinkStore.SummaryKey));
    }

    [Fact]
    public async Task A_tracker_that_needs_a_new_sign_in_does_not_stop_the_other_trackers_of_the_title()
    {
        var id = await AddMangaAsync(Uuid);
        await StoreLinksAsync(Uuid, "safe", ("mu", "8kzzzqx"), ("al", "30013"));
        var ended = new FakeTracker { Lookup = (_, _) => throw new TrackerSignInException("MangaUpdates needs a new sign-in.") };
        var aniList = new FakeTracker { Id = TrackerIds.AniList };
        var service = Service(ended, aniList);
        var linker = new AutoTrackLinker(library.Store, service, Links, new MangaDexClient(new HttpClient(handler)), [ended, aniList], clock);
        var asked = new List<int>();
        service.SignInNeeded += (_, tracker) => asked.Add(tracker.Id);

        await linker.LinkTitleAsync(id);

        Assert.Equal(["8kzzzqx"], ended.LookedUp);
        Assert.Equal(["30013"], aniList.LookedUp);
        Assert.Null(SingleTrack(await library.Store.GetTrackingAsync(id), TrackerIds.MangaUpdates));
        Assert.NotNull(SingleTrack(await library.Store.GetTrackingAsync(id), TrackerIds.AniList));
        Assert.Equal([TrackerIds.MangaUpdates], asked);
    }

    [Fact]
    public async Task A_bad_answer_from_one_tracker_does_not_stop_the_other_trackers_of_the_title()
    {
        var id = await AddMangaAsync(Uuid);
        await StoreLinksAsync(Uuid, "safe", ("mu", "8kzzzqx"), ("al", "30013"));
        var mangaUpdates = new FakeTracker { Bind = _ => throw new JsonException("MangaUpdates sent an answer Tsuzuki can't read.") };
        var aniList = new FakeTracker { Id = TrackerIds.AniList };
        var linker = Linker(mangaUpdates, aniList);

        await linker.LinkTitleAsync(id);

        Assert.Null(SingleTrack(await library.Store.GetTrackingAsync(id), TrackerIds.MangaUpdates));
        Assert.NotNull(SingleTrack(await library.Store.GetTrackingAsync(id), TrackerIds.AniList));
        Assert.Equal(["30013"], aniList.LookedUp);
    }

    [Fact]
    public async Task A_link_removed_by_hand_does_not_come_back_through_the_library_change()
    {
        var id = await AddMangaAsync(Uuid);
        await StoreLinksAsync(Uuid, "safe", ("mu", "8kzzzqx"));
        var tracker = new FakeTracker();
        var service = Service(tracker);
        var linker = new AutoTrackLinker(library.Store, service, Links, new MangaDexClient(new HttpClient(handler)), [tracker], clock);
        await linker.LinkTitleAsync(id);
        Assert.NotNull(SingleTrack(await library.Store.GetTrackingAsync(id), TrackerIds.MangaUpdates));

        Task? again = null;
        EventHandler<LibraryChangedEventArgs> onChange = (_, e) =>
        {
            if (!e.IsProgressOnly)
            {
                again = linker.LinkTitleAsync(id);
            }
        };
        library.Store.Changed += onChange;
        try
        {
            await service.UnbindAsync(id, TrackerIds.MangaUpdates);
            Assert.NotNull(again);
            await again;
        }
        finally
        {
            library.Store.Changed -= onChange;
        }

        Assert.Null(SingleTrack(await library.Store.GetTrackingAsync(id), TrackerIds.MangaUpdates));
    }

    [Fact]
    public async Task A_link_made_by_hand_ends_the_memory_of_a_removal_by_hand()
    {
        var id = await AddMangaAsync(Uuid);
        await StoreLinksAsync(Uuid, "safe", ("mu", "8kzzzqx"));
        var tracker = new FakeTracker();
        var service = Service(tracker);
        var linker = new AutoTrackLinker(library.Store, service, Links, new MangaDexClient(new HttpClient(handler)), [tracker], clock);
        await linker.LinkTitleAsync(id);
        await service.UnbindAsync(id, TrackerIds.MangaUpdates);
        Assert.Empty(await library.Store.GetTrackingAsync(id));

        await service.BindAsync(id, tracker, Found(), 0);
        await library.Store.EditTrackingAsync(id, tracks => { tracks.Clear(); return true; });
        await linker.LinkTitleAsync(id);

        Assert.NotNull(SingleTrack(await library.Store.GetTrackingAsync(id), TrackerIds.MangaUpdates));
        Assert.Equal(["8kzzzqx", "8kzzzqx"], tracker.LookedUp);
    }

    [Fact]
    public async Task The_change_raised_by_an_undo_does_not_link_the_title_again()
    {
        var id = await AddMangaAsync(Uuid);
        await StoreLinksAsync(Uuid, "safe", ("mu", "8kzzzqx"));
        var lookups = 0;
        var secondLookup = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var releaseLookup = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var tracker = new FakeTracker
        {
            Lookup = async (_, _) =>
            {
                if (Interlocked.Increment(ref lookups) != 1)
                {
                    secondLookup.TrySetResult();
                    await releaseLookup.Task;
                }
                return Found();
            },
        };
        var linker = Linker(tracker);
        await linker.LinkTitleAsync(id);
        Assert.NotNull(SingleTrack(await library.Store.GetTrackingAsync(id), TrackerIds.MangaUpdates));

        var hold = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var holding = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        Task? holdingWrite = null;
        Task? again = null;
        EventHandler<LibraryChangedEventArgs> onChange = (_, e) =>
        {
            if (e.IsProgressOnly)
            {
                return;
            }
            // Undo's next write waits behind this one, so the change is answered before Undo has stored anything.
            holdingWrite = library.Db.WriteAsync(_ => { holding.TrySetResult(); hold.Task.Wait(); return 0; });
            again = linker.LinkTitleAsync(id);
        };
        library.Store.Changed += onChange;
        try
        {
            var undo = linker.UndoAsync(id, TrackerIds.MangaUpdates);
            await holding.Task.WaitAsync(TimeSpan.FromSeconds(10));
            await Task.WhenAny(secondLookup.Task, again ?? Task.CompletedTask).WaitAsync(TimeSpan.FromSeconds(10));
            hold.TrySetResult();
            releaseLookup.TrySetResult();
            await undo;
            if (holdingWrite is not null)
            {
                await holdingWrite;
            }
            if (again is not null)
            {
                await again;
            }
        }
        finally
        {
            library.Store.Changed -= onChange;
        }

        Assert.Null(SingleTrack(await library.Store.GetTrackingAsync(id), TrackerIds.MangaUpdates));
        Assert.Equal(1, tracker.LookedUp.Count);
    }

    [Fact]
    public async Task A_link_removed_by_hand_stays_removed_after_thirty_days_and_a_new_link()
    {
        var id = await AddMangaAsync(Uuid);
        await StoreLinksAsync(Uuid, "safe", ("mu", "8kzzzqx"));
        var tracker = new FakeTracker();
        var linker = Linker(tracker);
        await linker.LinkTitleAsync(id);

        await linker.UndoAsync(id, TrackerIds.MangaUpdates);
        Assert.Null(SingleTrack(await library.Store.GetTrackingAsync(id), TrackerIds.MangaUpdates));

        await StoreLinksAsync(Uuid, "safe", ("mu", "97103"));
        clock.Advance(TimeSpan.FromDays(31));
        handler.View = View(rating: "safe", links: """{"mu":"97103"}""");
        await linker.LinkTitleAsync(id);

        Assert.Null(SingleTrack(await library.Store.GetTrackingAsync(id), TrackerIds.MangaUpdates));
        Assert.Equal(["8kzzzqx"], tracker.LookedUp);
    }

    [Fact]
    public async Task Signing_in_to_a_second_tracker_during_a_run_links_the_titles_before_the_cursor()
    {
        var first = await AddMangaAsync(Uuid);
        var second = await AddMangaAsync(Uuid2);
        await StoreLinksAsync(Uuid, "safe", ("mu", "8kzzzqx"), ("al", "30013"));
        await StoreLinksAsync(Uuid2, "safe", ("mu", "8kzzzqx"), ("al", "30013"));
        var mangaUpdates = new FakeTracker();
        var aniList = new FakeTracker { Id = TrackerIds.AniList, SignedIn = false };
        var linker = Linker(mangaUpdates, aniList);

        Assert.True(await linker.BackfillStepAsync());
        Assert.True(await linker.BackfillStepAsync());
        aniList.SignedIn = true;
        while (await linker.BackfillStepAsync())
        {
        }

        Assert.Equal(["30013", "30013"], aniList.LookedUp);
        Assert.NotNull(SingleTrack(await library.Store.GetTrackingAsync(first), TrackerIds.AniList));
        Assert.NotNull(SingleTrack(await library.Store.GetTrackingAsync(second), TrackerIds.AniList));
        Assert.Equal("Linked 2 titles to MangaUpdates and AniList. 0 have no link.", await Links.ReadMetaAsync(MangaDexLinkStore.SummaryKey));
    }

    [Fact]
    public async Task A_failed_notification_does_not_undo_the_bind_or_skip_the_next_tracker()
    {
        var id = await AddMangaAsync(Uuid);
        await StoreLinksAsync(Uuid, "safe", ("mu", "8kzzzqx"), ("al", "30013"));
        var linker = Linker(new FakeTracker(), new FakeTracker { Id = TrackerIds.AniList });
        linker.Bound += (_, _) => throw new System.Runtime.InteropServices.COMException("Window closed");
        var messages = 0;
        linker.Bound += (_, _) => messages++;

        await linker.LinkTitleAsync(id);

        Assert.Equal(2, messages);
        Assert.NotNull(SingleTrack(await library.Store.GetTrackingAsync(id), TrackerIds.AniList));
        Assert.NotNull(SingleTrack(await library.Store.GetTrackingAsync(id), TrackerIds.MangaUpdates));
    }

    [Fact]
    public async Task Two_requests_for_one_title_look_it_up_and_bind_it_once()
    {
        var id = await AddMangaAsync(Uuid);
        await StoreLinksAsync(Uuid, "safe", ("mu", "8kzzzqx"), ("al", "30013"));
        var release = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var secondLookup = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var lookups = 0;
        var mangaUpdates = new FakeTracker
        {
            Lookup = async (_, _) =>
            {
                if (Interlocked.Increment(ref lookups) == 1)
                {
                    await release.Task;
                }
                else
                {
                    secondLookup.TrySetResult();
                }
                return Found();
            },
        };
        var aniList = new FakeTracker { Id = TrackerIds.AniList };
        var linker = Linker(mangaUpdates, aniList);
        var messages = 0;
        linker.Bound += (_, _) => messages++;

        var one = linker.LinkTitleAsync(id);
        var two = linker.LinkTitleAsync(id);
        await Task.WhenAny(secondLookup.Task, Task.Delay(TimeSpan.FromSeconds(1)));
        release.TrySetResult();
        await Task.WhenAll(one, two);

        Assert.Equal(1, mangaUpdates.LookedUp.Count);
        Assert.Equal(1, aniList.LookedUp.Count);
        Assert.Equal(2, messages);
    }

    [Fact]
    public async Task The_change_raised_by_the_linker_s_own_bind_does_not_link_the_title_twice()
    {
        var id = await AddMangaAsync(Uuid);
        await StoreLinksAsync(Uuid, "safe", ("mu", "8kzzzqx"), ("al", "30013"));
        var secondLookup = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var aniListLookups = 0;
        var mangaUpdates = new FakeTracker();
        var aniList = new FakeTracker
        {
            Id = TrackerIds.AniList,
            Lookup = async (_, _) =>
            {
                if (Interlocked.Increment(ref aniListLookups) == 1)
                {
                    // The first lookup waits until a second one has started, as it can while two linkings overlap.
                    await Task.WhenAny(secondLookup.Task, Task.Delay(TimeSpan.FromSeconds(1)));
                }
                else
                {
                    secondLookup.TrySetResult();
                }
                return Found();
            },
        };
        var linker = Linker(mangaUpdates, aniList);
        var messages = 0;
        linker.Bound += (_, _) => messages++;
        var started = new List<Task>();
        EventHandler<LibraryChangedEventArgs> onChange = (_, e) =>
        {
            if (!e.IsProgressOnly)
            {
                lock (started)
                {
                    started.Add(linker.LinkTitleAsync(id));
                }
            }
        };
        library.Store.Changed += onChange;
        try
        {
            await linker.LinkTitleAsync(id);
            Task[] again;
            lock (started)
            {
                again = [.. started];
            }
            await Task.WhenAll(again);
        }
        finally
        {
            library.Store.Changed -= onChange;
        }

        Assert.Equal(1, aniListLookups);
        Assert.Equal(2, messages);
    }

    [Fact]
    public async Task Titles_asked_for_at_once_are_linked_one_at_a_time()
    {
        var uuids = new[] { Uuid, Uuid2, Uuid3, Uuid4, Uuid5 };
        var ids = new long[uuids.Length];
        foreach (var (uuid, index) in uuids.Select((uuid, index) => (uuid, index)))
        {
            ids[index] = await AddMangaAsync(uuid);
            await StoreLinksAsync(uuid, "safe", ("mu", "8kzzzqx"));
        }
        var release = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var allIn = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var count = new object();
        var inFlight = 0;
        var mostInFlight = 0;
        var tracker = new FakeTracker
        {
            Lookup = async (_, _) =>
            {
                lock (count)
                {
                    mostInFlight = Math.Max(mostInFlight, ++inFlight);
                    if (inFlight == uuids.Length)
                    {
                        allIn.TrySetResult();
                    }
                }
                await release.Task;
                lock (count)
                {
                    inFlight--;
                }
                return Found();
            },
        };
        var linker = Linker(tracker);

        var tasks = ids.Select(id => linker.LinkTitleAsync(id)).ToArray();
        await Task.WhenAny(allIn.Task, Task.Delay(TimeSpan.FromSeconds(2)));
        release.TrySetResult();
        await Task.WhenAll(tasks);

        Assert.Equal(1, mostInFlight);
        Assert.Equal(5, tracker.LookedUp.Count);
    }

    [Fact]
    public async Task Titles_put_in_line_are_linked_one_a_step_and_never_twice()
    {
        var first = await AddMangaAsync(Uuid);
        var second = await AddMangaAsync(Uuid2);
        await StoreLinksAsync(Uuid, "safe", ("mu", "8kzzzqx"));
        await StoreLinksAsync(Uuid2, "safe", ("mu", "97103"));
        var tracker = new FakeTracker();
        var linker = Linker(tracker);
        var raised = 0;
        linker.Queued += (_, _) => raised++;

        Assert.True(linker.Queue([first, second, first]));
        Assert.False(linker.Queue([first]));
        Assert.Equal(1, raised);

        Assert.True(await linker.BackfillStepAsync());
        Assert.Equal(["8kzzzqx"], tracker.LookedUp);
        Assert.False(await linker.BackfillStepAsync());
        Assert.Equal(["8kzzzqx", "97103"], tracker.LookedUp);
        Assert.False(linker.HasQueuedTitles);
        Assert.Null(await Links.ReadMetaAsync(MangaDexLinkStore.CursorKey));
    }

    [Fact]
    public async Task A_title_in_line_that_cannot_be_reached_waits_and_is_linked_afterwards()
    {
        var id = await AddMangaAsync(Uuid);
        await StoreLinksAsync(Uuid, "safe", ("mu", "8kzzzqx"));
        var down = true;
        var tracker = new FakeTracker
        {
            Lookup = (_, _) => down ? throw NoConnection() : Task.FromResult<TrackSearchResult?>(Found()),
        };
        var linker = Linker(tracker);
        Assert.True(linker.Queue([id]));

        Assert.True(await linker.BackfillStepAsync());
        Assert.True(linker.HasQueuedTitles);
        Assert.True(await linker.BackfillStepAsync());
        Assert.Equal(1, tracker.LookedUp.Count);

        down = false;
        clock.Advance(TimeSpan.FromSeconds(16));
        Assert.False(await linker.BackfillStepAsync());
        Assert.Equal(2, tracker.LookedUp.Count);
        Assert.NotNull(SingleTrack(await library.Store.GetTrackingAsync(id), TrackerIds.MangaUpdates));
    }

    [Fact]
    public async Task While_windows_says_there_is_no_connection_a_title_is_never_given_up()
    {
        var id = await AddMangaAsync(Uuid);
        await StoreLinksAsync(Uuid, "safe", ("mu", "8kzzzqx"));
        var tracker = new FakeTracker { Lookup = (_, _) => throw NoConnection() };
        var linker = new AutoTrackLinker(library.Store, Service(tracker), Links, new MangaDexClient(new HttpClient(handler)), [tracker], clock, online: () => false);

        for (var round = 0; round < 15; round++)
        {
            Assert.True(await linker.BackfillStepAsync());
            await AssertTheRunHasNotMoved();
            clock.Advance(TimeSpan.FromMinutes(6));
        }

        Assert.Equal(15, tracker.LookedUp.Count);
    }

    [Fact]
    public async Task Waking_ends_the_wait_for_a_connection_but_keeps_a_pause_the_site_asked_for()
    {
        var id = await AddMangaAsync(Uuid);
        await StoreLinksAsync(Uuid, "safe", ("mu", "8kzzzqx"));
        var tracker = new FakeTracker { Lookup = (_, _) => throw NoConnection() };
        var linker = Linker(tracker);
        Assert.True(await linker.BackfillStepAsync());

        linker.Wake();
        Assert.True(await linker.BackfillStepAsync());
        Assert.Equal(2, tracker.LookedUp.Count);

        var until = clock.GetUtcNow().AddMinutes(5);
        var paused = new FakeTracker
        {
            Lookup = (_, _) => throw new SiteBusyException("MangaUpdates asked for a pause. Tsuzuki tries again later.", until),
        };
        var slow = Linker(paused);
        Assert.True(await slow.BackfillStepAsync());

        slow.Wake();
        Assert.True(await slow.BackfillStepAsync());
        Assert.Equal(1, paused.LookedUp.Count);
    }

    [Fact]
    public async Task A_tracker_that_joins_mid_run_does_not_trap_the_run_at_a_first_title_that_fails()
    {
        var first = await AddMangaAsync(Uuid);
        var second = await AddMangaAsync(Uuid2);
        var third = await AddMangaAsync(Uuid3);
        await StoreLinksAsync(Uuid, "safe", ("mu", "8kzzzqx"), ("al", "30013"));
        await StoreLinksAsync(Uuid2, "safe", ("mu", "8kzzzqx"), ("al", "30014"));
        await StoreLinksAsync(Uuid3, "safe", ("mu", "8kzzzqx"), ("al", "30015"));
        var aniList = new FakeTracker
        {
            Id = TrackerIds.AniList,
            SignedIn = false,
            Lookup = (externalId, _) => externalId == "30013"
                ? throw new HttpRequestException("AniList answered with an error (400).", null, HttpStatusCode.BadRequest)
                : Task.FromResult<TrackSearchResult?>(Found()),
        };
        var linker = Linker(new FakeTracker(), aniList);

        Assert.True(await linker.BackfillStepAsync());
        Assert.True(await linker.BackfillStepAsync());
        aniList.SignedIn = true;
        var steps = 0;
        while (await linker.BackfillStepAsync())
        {
            Assert.True(++steps < 12, "the run never got past its first title");
            clock.Advance(TimeSpan.FromMinutes(1));
        }

        Assert.Equal(["30013", "30013", "30013", "30014", "30015"], aniList.LookedUp);
        Assert.Null(SingleTrack(await library.Store.GetTrackingAsync(first), TrackerIds.AniList));
        Assert.NotNull(SingleTrack(await library.Store.GetTrackingAsync(first), TrackerIds.MangaUpdates));
        Assert.NotNull(SingleTrack(await library.Store.GetTrackingAsync(second), TrackerIds.AniList));
        Assert.NotNull(SingleTrack(await library.Store.GetTrackingAsync(third), TrackerIds.AniList));
        Assert.Equal("Linked 2 titles to MangaUpdates and AniList. 0 have no link. 1 could not be checked.", await Links.ReadMetaAsync(MangaDexLinkStore.SummaryKey));
    }

    [Fact]
    public async Task A_run_that_waits_at_its_first_title_is_still_pending_after_a_restart()
    {
        var first = await AddMangaAsync(Uuid);
        var second = await AddMangaAsync(Uuid2);
        await StoreLinksAsync(Uuid, "safe", ("mu", "8kzzzqx"));
        await StoreLinksAsync(Uuid2, "safe", ("mu", "97103"));
        var tracker = new FakeTracker
        {
            Lookup = (externalId, _) => externalId == "8kzzzqx"
                ? throw new HttpRequestException("MangaUpdates answered with an error (400).", null, HttpStatusCode.BadRequest)
                : Task.FromResult<TrackSearchResult?>(Found()),
        };
        var before = Linker(tracker);
        Assert.True(await before.BackfillStepAsync());
        clock.Advance(TimeSpan.FromMinutes(1));
        Assert.True(await before.BackfillStepAsync());

        var after = Linker(tracker);
        Assert.True(await after.HasPendingBackfillAsync(), "a run that waits at its first title was forgotten");
        clock.Advance(TimeSpan.FromMinutes(1));
        var steps = 0;
        while (await after.BackfillStepAsync())
        {
            Assert.True(++steps < 8, "the run did not end");
            clock.Advance(TimeSpan.FromMinutes(1));
        }

        Assert.Null(SingleTrack(await library.Store.GetTrackingAsync(first), TrackerIds.MangaUpdates));
        Assert.NotNull(SingleTrack(await library.Store.GetTrackingAsync(second), TrackerIds.MangaUpdates));
        Assert.Equal(["8kzzzqx", "8kzzzqx", "8kzzzqx", "8kzzzqx", "8kzzzqx", "97103"], tracker.LookedUp);
        Assert.Equal("Linked 1 titles to MangaUpdates. 0 have no link. 1 could not be checked.", await Links.ReadMetaAsync(MangaDexLinkStore.SummaryKey));
    }

    [Fact]
    public async Task A_fresh_answer_with_the_link_ends_the_thirty_day_wait()
    {
        var id = await AddMangaAsync(Uuid);
        await StoreLinksAsync(Uuid, "safe");
        var tracker = new FakeTracker();
        var linker = Linker(tracker);
        await linker.LinkTitleAsync(id);
        Assert.Empty(tracker.LookedUp);
        Assert.True(await Links.MissedAsync(Uuid, "mu", null, clock.GetUtcNow()));

        await StoreLinksAsync(Uuid, "safe", ("mu", "8kzzzqx"));
        await linker.LinkTitleAsync(id);

        Assert.NotNull(SingleTrack(await library.Store.GetTrackingAsync(id), TrackerIds.MangaUpdates));
        Assert.Equal(["8kzzzqx"], tracker.LookedUp);
    }

    [Fact]
    public async Task A_fresh_answer_with_the_same_entry_does_not_end_the_wait_for_an_entry_the_tracker_lacks()
    {
        var id = await AddMangaAsync(Uuid);
        await StoreLinksAsync(Uuid, "safe", ("mu", "8kzzzqx"));
        var tracker = new FakeTracker { Answer = _ => null };
        var linker = Linker(tracker);
        await linker.LinkTitleAsync(id);
        Assert.Equal(["8kzzzqx"], tracker.LookedUp);

        await StoreLinksAsync(Uuid, "safe", ("al", "30013"), ("mu", "8kzzzqx"));
        await linker.LinkTitleAsync(id);

        Assert.Equal(["8kzzzqx"], tracker.LookedUp);
    }

    [Fact]
    public async Task A_database_from_before_a_miss_remembered_its_entry_still_opens()
    {
        await library.Db.WriteAsync(connection =>
        {
            connection.ExecuteNonQuery("""
                CREATE TABLE mangadex_link_misses(
                    manga_id TEXT NOT NULL,
                    service TEXT NOT NULL,
                    missed_at INTEGER NOT NULL,
                    PRIMARY KEY(manga_id, service));
                """);
            connection.ExecuteNonQuery("INSERT INTO mangadex_link_misses(manga_id, service, missed_at) VALUES ($m, 'mu', $a)",
                ("$m", Uuid), ("$a", clock.GetUtcNow().ToUnixTimeSeconds()));
            return 0;
        });

        Assert.True(await Links.MissedAsync(Uuid, "mu", null, clock.GetUtcNow()));
        Assert.False(await Links.MissedAsync(Uuid, "mu", "8kzzzqx", clock.GetUtcNow()));
        await Links.MissAsync(Uuid, "mu", "8kzzzqx", clock.GetUtcNow());
        Assert.True(await Links.MissedAsync(Uuid, "mu", "8kzzzqx", clock.GetUtcNow()));
        Assert.False(await Links.MissedAsync(Uuid, "mu", null, clock.GetUtcNow()));
    }

    private async Task<MangaResponse> ParseAsync(string body)
    {
        handler.View = body;
        var client = new MangaDexClient(new HttpClient(handler));
        return (await client.GetAsync<MangaResponse>("/manga/" + Uuid))!;
    }

    private static string View(string rating, string? links)
    {
        var builder = new StringBuilder("{\"result\":\"ok\",\"data\":{\"id\":\"");
        builder.Append(Uuid).Append("\",\"attributes\":{\"title\":{\"en\":\"Yotsuba&!\"},\"altTitles\":[],\"description\":{},\"contentRating\":\"")
            .Append(rating).Append("\",\"tags\":[]");
        if (links is not null)
        {
            builder.Append(",\"links\":").Append(links);
        }
        builder.Append("},\"relationships\":[]}}");
        return builder.ToString();
    }

    private sealed class Clock : TimeProvider
    {
        private DateTimeOffset now = new(2025, 11, 6, 12, 0, 0, TimeSpan.Zero);

        public override DateTimeOffset GetUtcNow() => now;

        public void Advance(TimeSpan by) => now += by;
    }

    private sealed class ViewHandler : HttpMessageHandler
    {
        public string View { get; set; } = "{}";

        public List<string> Requests { get; } = [];

        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken)
        {
            Requests.Add(request.RequestUri!.PathAndQuery);
            return Task.FromResult(new HttpResponseMessage(System.Net.HttpStatusCode.OK)
            {
                Content = new StringContent(View, Encoding.UTF8, "application/json"),
            });
        }
    }

    private sealed class FakeTracker : ITracker, ITrackerByIdLookup
    {
        public int Id { get; init; } = TrackerIds.MangaUpdates;

        public string Name => TrackerIds.Name(Id);

        public bool SignedIn { get; set; } = true;

        public IReadOnlyList<TrackStatus> Statuses { get; } = [new(0, "Reading"), new(1, "Wish list")];

        public int ReadingStatus => 0;

        public int CompletedStatus => 2;

        public int PlanStatus => 1;

        public int MaxScore => 10;

        public double RemoteProgress { get; init; }

        public Func<string, TrackSearchResult?>? Answer { get; init; } = _ => new TrackSearchResult(4242, "Yotsuba&!", null, null, 0, null);

        public Func<string, CancellationToken, Task<TrackSearchResult?>>? Lookup { get; init; }

        public Func<TrackSearchResult, Task<BackupTracking>>? Bind { get; init; }

        public List<string> LookedUp { get; } = [];

        public List<int> Pushed { get; } = [];

        public Task LoginAsync(string username, string password, CancellationToken ct = default) => throw new NotSupportedException();

        public void Logout()
        {
        }

        public Task<IReadOnlyList<TrackSearchResult>> SearchAsync(string query, CancellationToken ct = default) =>
            Task.FromResult<IReadOnlyList<TrackSearchResult>>([]);

        public async Task<TrackSearchResult?> FindByIdAsync(string externalId, CancellationToken ct = default)
        {
            LookedUp.Add(externalId);
            return Lookup is { } lookup ? await lookup(externalId, ct) : Answer?.Invoke(externalId);
        }

        public Task<BackupTracking> BindAsync(TrackSearchResult result, CancellationToken ct = default) => Bind is { } bind
            ? bind(result)
            : Task.FromResult(new BackupTracking
            {
                SyncId = Id,
                MediaId = result.RemoteId,
                Title = result.Title,
                LastChapterRead = (float)RemoteProgress,
                Status = ReadingStatus,
            });

        public Task<BackupTracking?> RefreshAsync(BackupTracking track, CancellationToken ct = default)
        {
            var listed = track.Clone();
            listed.LastChapterRead = (float)RemoteProgress;
            return Task.FromResult<BackupTracking?>(listed);
        }

        public Task UpdateAsync(BackupTracking track, CancellationToken ct = default)
        {
            Pushed.Add((int)track.LastChapterRead);
            return Task.CompletedTask;
        }
    }
}
