using System.Net;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using Google.Protobuf;
using Microsoft.Data.Sqlite;
using Tsuzuki.Core.Sources;
using Tsuzuki.Core.Proto;
using Tsuzuki.Core.Storage;
using Tsuzuki.Core.Sync;
using Xunit;
using BackupMessage = Tsuzuki.Core.Proto.Backup;

namespace Tsuzuki.Core.Tests;

/// <summary>
/// Chapter-delta capability (R1+R4): capped devices receive only the chapters that
/// moved since their cursor plus the parent manga payload, and the quiet category
/// floor is dropped; uncapped requests keep the whole-manga expansion byte-for-byte.
/// </summary>
public class ChapterDeltaTests : IDisposable
{
    private const long MdSource = 2499283573021220255;

    private readonly (LibraryDatabase Db, SqliteLibraryStore Store) _library;
    private readonly SyncHub _hub;
    private readonly HttpClient _client;
    private readonly string _key;

    public ChapterDeltaTests()
    {
        _library = TestLib.NewLibrary();
        _hub = new SyncHub(_library.Db, _library.Store, preferredPort: 0);
        _hub.StartAsync().GetAwaiter().GetResult();
        _key = _hub.GetPairing().ApiKey;
        _client = new HttpClient { BaseAddress = new Uri($"http://127.0.0.1:{_hub.Status.Port}") };
    }

    public void Dispose()
    {
        _client.Dispose();
        _hub.Dispose();
        _library.Db.Dispose();
    }

    private HttpRequestMessage Merge(object body, string device, long cursor, bool full = false, string? caps = null)
    {
        var bytes = body switch
        {
            BackupMessage backup => backup.ToByteArray(),
            byte[] raw => raw,
            _ => Array.Empty<byte>(),
        };
        var request = new HttpRequestMessage(HttpMethod.Post, "/api/sync/v2/merge");
        request.Headers.TryAddWithoutValidation("X-API-Token", _key);
        request.Headers.TryAddWithoutValidation("X-Device-ID", device);
        request.Headers.TryAddWithoutValidation("X-Device-Name", device + "-name");
        request.Headers.TryAddWithoutValidation("X-Sync-Cursor", cursor.ToString());
        if (full) request.Headers.TryAddWithoutValidation("X-Sync-Full", "true");
        if (caps != null) request.Headers.TryAddWithoutValidation("X-Sync-Caps", caps);
        request.Content = new ByteArrayContent(bytes);
        request.Content.Headers.ContentType = new MediaTypeHeaderValue("application/octet-stream");
        return request;
    }

    private BackupManga ThreeChapterManga(int version = 5, long modified = 1000) =>
        TestLib.Manga(MdSource, "/manga/abc", "One", version: version, modified: modified,
            TestLib.Chapter("/chapter/1", number: 1, version: 5, modified: 100),
            TestLib.Chapter("/chapter/2", number: 2, version: 5, modified: 100),
            TestLib.Chapter("/chapter/3", number: 3, version: 5, modified: 100));

    private async Task SeedAsync()
    {
        var response = await _client.SendAsync(Merge(TestLib.Backup(ThreeChapterManga())
            .WithCategories(TestLib.Category("Reading", 3, 0, version: 2, modified: 900)), "A", 0, full: true));
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
    }

    private async Task DeleteLastCategory()
    {
        using var request = Merge(new BackupMessage(), "other", 1);
        request.Headers.Add("X-Sync-Deleted-Categories", "3");
        using var deleted = await _client.SendAsync(request);
        deleted.EnsureSuccessStatusCode();
    }

    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public async Task Last_category_deletion_is_authoritative_for_a_synced_phone_only(bool full)
    {
        await SeedAsync();
        await DeleteLastCategory();
        using var first = await _client.SendAsync(Merge(new BackupMessage(), "new", 0, caps: "chapter-delta"));
        Assert.False(first.Headers.Contains("X-Sync-Categories"));
        using var response = await _client.SendAsync(Merge(new BackupMessage(), "A", 1, full, "chapter-delta"));
        Assert.Equal("true", Assert.Single(response.Headers.GetValues("X-Sync-Categories")));
        Assert.Empty(BackupMessage.Parser.ParseFrom(await response.Content.ReadAsByteArrayAsync()).BackupCategories);
        Assert.Single(await _library.Store.GetLibraryAsync());
        using var idle = await _client.SendAsync(Merge(new BackupMessage(), "A", 2, caps: "chapter-delta"));
        Assert.False(idle.Headers.Contains("X-Sync-Categories"));
        await _hub.RemoveDeviceAsync("A");
        using var reset = await _client.SendAsync(Merge(new BackupMessage(), "A", 0, caps: "chapter-delta"));
        Assert.False(reset.Headers.Contains("X-Sync-Categories"));
    }

    [Fact]
    public async Task A_second_empty_delta_with_a_category_deletion_is_not_the_same_request()
    {
        await SeedAsync();
        using var first = Merge(new BackupMessage(), "A", 1, caps: "chapter-delta");
        first.Headers.Add("X-Sync-Request-ID", "A:7");
        using var response = await _client.SendAsync(first);
        response.EnsureSuccessStatusCode();
        using var remove = Merge(new BackupMessage(), "A", 1, caps: "chapter-delta");
        remove.Headers.Add("X-Sync-Request-ID", "A:7");
        remove.Headers.Add("X-Sync-Deleted-Categories", "3");
        using var second = await _client.SendAsync(remove);
        second.EnsureSuccessStatusCode();
        Assert.Empty(await _library.Store.GetCategoriesAsync());
    }

    [Fact]
    public async Task Replayed_empty_delta_remembers_its_category_authority()
    {
        await SeedAsync();
        await DeleteLastCategory();
        async Task<HttpResponseMessage> Request()
        {
            using var request = Merge(new BackupMessage(), "A", 1, caps: "chapter-delta");
            request.Headers.Add("X-Sync-Request-ID", "A:deletion");
            return await _client.SendAsync(request);
        }
        using var first = await Request();
        Assert.Equal("true", Assert.Single(first.Headers.GetValues("X-Sync-Categories")));
        await _library.Store.CreateCategoryAsync("New");
        using var retry = await Request();
        Assert.Equal("true", Assert.Single(retry.Headers.GetValues("X-Sync-Categories")));
        Assert.Equal(await first.Content.ReadAsByteArrayAsync(), await retry.Content.ReadAsByteArrayAsync());
        Assert.Equal(first.Headers.GetValues("X-Sync-Cursor"), retry.Headers.GetValues("X-Sync-Cursor"));
    }

    [Fact]
    public async Task A_phone_ahead_of_an_older_pc_library_is_not_told_to_clear_its_categories()
    {
        await SeedAsync();
        await DeleteLastCategory();
        using var behind = await _client.SendAsync(Merge(new BackupMessage(), "A", 50, caps: "chapter-delta"));
        Assert.Equal("true", Assert.Single(behind.Headers.GetValues("X-Sync-Full-Requested")));
        Assert.False(behind.Headers.Contains("X-Sync-Categories"));
    }

    [Fact]
    public async Task A_fresh_empty_hub_never_instructs_the_phone_to_delete_categories()
    {
        using var fresh = await _client.SendAsync(Merge(new BackupMessage(), "A", 0, true, "chapter-delta"));
        Assert.False(fresh.Headers.Contains("X-Sync-Categories"));
        using var stale = await _client.SendAsync(Merge(new BackupMessage(), "A", 100, false, "chapter-delta"));
        Assert.False(stale.Headers.Contains("X-Sync-Categories"));
    }

    [Fact]
    public async Task A_phone_that_never_shared_categories_does_not_receive_an_authoritative_empty_list()
    {
        await SeedAsync();
        using var joined = await _client.SendAsync(Merge(TestLib.Backup(), "reader", 0, caps: "chapter-delta"));
        await DeleteLastCategory();
        using var after = await _client.SendAsync(Merge(TestLib.Backup(), "reader", 1, caps: "chapter-delta"));
        Assert.False(after.Headers.Contains("X-Sync-Categories"));
        Assert.Empty(BackupMessage.Parser.ParseFrom(await after.Content.ReadAsByteArrayAsync()).BackupCategories);
    }

    [Fact]
    public async Task Phone_edits_and_new_categories_survive_a_concurrent_deletion()
    {
        await SeedAsync();
        await DeleteLastCategory();
        var changed = TestLib.Backup().WithCategories(TestLib.Category("Edited", 3, 0, 3, 5000), TestLib.Category("New", 4, 1, 1, 5000));
        using var response = await _client.SendAsync(Merge(changed, "A", 1, caps: "chapter-delta"));
        var categories = BackupMessage.Parser.ParseFrom(await response.Content.ReadAsByteArrayAsync()).BackupCategories;
        Assert.Equal(["Edited", "New"], categories.Select(c => c.Name));
        Assert.Equal("true", Assert.Single(response.Headers.GetValues("X-Sync-Categories")));
    }

    [Fact]
    public async Task CapabilitiesAdvertiseChapterDelta()
    {
        using var request = new HttpRequestMessage(HttpMethod.Get, "/api/sync/v2/capabilities");
        request.Headers.TryAddWithoutValidation("X-API-Token", _key);
        using var response = await _client.SendAsync(request);
        Assert.Contains("chapter-delta", response.Headers.GetValues("X-Sync-Caps").Single().Split(','));
        var body = await response.Content.ReadFromJsonAsync<Dictionary<string, System.Text.Json.JsonElement>>();
        Assert.Contains(body!["caps"].EnumerateArray(), cap => cap.GetString() == "chapter-delta");
    }

    private async Task<long> VersionAsync(string query)
    {
        using var request = new HttpRequestMessage(HttpMethod.Get, "/api/sync/v2/version" + query);
        request.Headers.TryAddWithoutValidation("X-API-Token", _key);
        using var response = await _client.SendAsync(request);
        var body = await response.Content.ReadFromJsonAsync<Dictionary<string, long>>();
        return body!["seq"];
    }

    [Fact]
    public async Task VersionWaitAnswersAsSoonAsAMergeLands()
    {
        await SeedAsync();
        var seq = await VersionAsync("");
        var watch = System.Diagnostics.Stopwatch.StartNew();
        var waiting = VersionAsync($"?since={seq}&wait=20");
        await Task.Delay(300);
        Assert.False(waiting.IsCompleted);

        var changed = TestLib.Backup(ThreeChapterManga(version: 5, modified: 100));
        var manga = TestLib.FindManga(changed, MdSource, "/manga/abc");
        manga.Chapters.Clear();
        manga.Chapters.Add(TestLib.Chapter("/chapter/2", number: 2, version: 6, modified: 5000));
        await _client.SendAsync(Merge(changed, "A", seq));

        Assert.True(await waiting > seq);
        Assert.True(watch.Elapsed < TimeSpan.FromSeconds(5));
    }

    [Fact]
    public async Task VersionWaitReturnsTheSameSeqWhenNothingChanges()
    {
        await SeedAsync();
        var seq = await VersionAsync("");
        var watch = System.Diagnostics.Stopwatch.StartNew();
        Assert.Equal(seq, await VersionAsync($"?since={seq}&wait=1"));
        Assert.True(watch.Elapsed >= TimeSpan.FromMilliseconds(900));
    }

    [Fact]
    public async Task VersionWaitWakesImmediatelyWhenAReadTransitionLands()
    {
        await SeedAsync();
        var mangaId = (await _library.Store.GetLibraryAsync()).Single().MangaId;
        var chapter = (await _library.Store.GetChaptersAsync(mangaId)).OrderBy(c => c.ChapterNumber).First();
        var seq = await VersionAsync("");
        var waiting = VersionAsync($"?since={seq}&wait=25");
        await Task.Delay(300);
        Assert.False(waiting.IsCompleted);

        var watch = System.Diagnostics.Stopwatch.StartNew();
        await _library.Store.SetChapterProgressAsync(chapter.ChapterId, 5, read: true);
        await Task.Delay(200);
        await _library.Store.SetChapterProgressAsync(chapter.ChapterId, 6, read: true);

        Assert.True(await waiting > seq);
        Assert.True(watch.Elapsed < TimeSpan.FromSeconds(2.5),
            $"waiter woke after {watch.Elapsed.TotalSeconds:F1}s; a debounced read flag would hold it past 3s");
    }

    [Fact]
    public async Task CappedPullCarriesOnlyTheChangedChapter()
    {
        await SeedAsync();
        await _client.SendAsync(Merge(new BackupMessage(), "B", 0));

        var changed = TestLib.Backup(ThreeChapterManga(version: 5, modified: 100));
        var manga = TestLib.FindManga(changed, MdSource, "/manga/abc");
        manga.Chapters.Clear();
        manga.Chapters.Add(TestLib.Chapter("/chapter/2", number: 2, version: 6, modified: 5000));
        await _client.SendAsync(Merge(changed, "A", 1));

        var capped = await _client.SendAsync(Merge(new BackupMessage(), "B", 1, caps: "chapter-delta"));
        Assert.Equal("true", capped.Headers.GetValues("X-Sync-Changed").Single());
        var body = BackupMessage.Parser.ParseFrom(await capped.Content.ReadAsByteArrayAsync());
        var pulled = TestLib.FindManga(body, MdSource, "/manga/abc");
        Assert.Single(pulled.Chapters);
        Assert.Equal(6, pulled.Chapters.Single(c => c.Url == "/chapter/2").Version);
    }

    [Fact]
    public async Task UncappedPullKeepsTheWholeMangaExpansion()
    {
        await SeedAsync();
        await _client.SendAsync(Merge(new BackupMessage(), "B", 0));

        var changed = TestLib.Backup(ThreeChapterManga(version: 5, modified: 100));
        var manga = TestLib.FindManga(changed, MdSource, "/manga/abc");
        manga.Chapters.Clear();
        manga.Chapters.Add(TestLib.Chapter("/chapter/2", number: 2, version: 6, modified: 5000));
        await _client.SendAsync(Merge(changed, "A", 1));

        var uncapped = await _client.SendAsync(Merge(new BackupMessage(), "B", 1));
        var body = BackupMessage.Parser.ParseFrom(await uncapped.Content.ReadAsByteArrayAsync());
        Assert.Equal(3, TestLib.FindManga(body, MdSource, "/manga/abc").Chapters.Count);
    }

    [Fact]
    public async Task CappedMangaOnlyChangeShipsAnEmptyChapterList()
    {
        await SeedAsync();
        await _client.SendAsync(Merge(new BackupMessage(), "B", 0));
        await _client.SendAsync(Merge(TestLib.Backup(ThreeChapterManga(version: 6, modified: 5000)), "A", 1));

        var capped = await _client.SendAsync(Merge(new BackupMessage(), "B", 1, caps: "chapter-delta"));
        var body = BackupMessage.Parser.ParseFrom(await capped.Content.ReadAsByteArrayAsync());
        var pulled = TestLib.FindManga(body, MdSource, "/manga/abc");
        Assert.Empty(pulled.Chapters);
        Assert.Equal(6, pulled.Version);
    }

    [Fact]
    public async Task CappedDeltaShipsCategoriesWithTitlesAndOnActivityButNotWhenIdle()
    {
        await SeedAsync();
        var register = await _client.SendAsync(Merge(new BackupMessage(), "B", 0));
        var cursorB = long.Parse(register.Headers.GetValues("X-Sync-Cursor").Single());

        var changed = TestLib.Backup(ThreeChapterManga(version: 5, modified: 100));
        var manga = TestLib.FindManga(changed, MdSource, "/manga/abc");
        manga.Chapters.Clear();
        manga.Chapters.Add(TestLib.Chapter("/chapter/2", number: 2, version: 6, modified: 5000));
        await _client.SendAsync(Merge(changed, "A", 1));

        var titled = await _client.SendAsync(Merge(new BackupMessage(), "B", cursorB, caps: "chapter-delta"));
        Assert.Equal("true", titled.Headers.GetValues("X-Sync-Changed").Single());
        var titledBody = BackupMessage.Parser.ParseFrom(await titled.Content.ReadAsByteArrayAsync());
        Assert.Equal("Reading", Assert.Single(titledBody.BackupCategories).Name);
        Assert.Equal("2", titled.Headers.GetValues("X-Sync-Cursor").Single());
        cursorB = 2;

        var idle = await _client.SendAsync(Merge(new BackupMessage(), "B", cursorB, caps: "chapter-delta"));
        Assert.Equal("false", idle.Headers.GetValues("X-Sync-Changed").Single());
        Assert.Empty(await idle.Content.ReadAsByteArrayAsync());

        var renamed = TestLib.Category("Reading renamed", 3, 0, version: 3, modified: 6000);
        await _client.SendAsync(Merge(TestLib.Backup().WithCategories(renamed), "A", 2));

        var active = await _client.SendAsync(Merge(new BackupMessage(), "B", cursorB, caps: "chapter-delta"));
        Assert.Equal("true", active.Headers.GetValues("X-Sync-Changed").Single());
        var activeBody = BackupMessage.Parser.ParseFrom(await active.Content.ReadAsByteArrayAsync());
        Assert.Single(activeBody.BackupCategories);
        Assert.Equal("Reading renamed", activeBody.BackupCategories.Single().Name);
    }

    [Fact]
    public async Task CappedConflictReturnsTheServerWonChapter()
    {
        await SeedAsync();
        var register = await _client.SendAsync(Merge(new BackupMessage(), "B", 0));
        var cursor = long.Parse(register.Headers.GetValues("X-Sync-Cursor").Single());

        var stale = TestLib.Backup(ThreeChapterManga(version: 5, modified: 100));
        var manga = TestLib.FindManga(stale, MdSource, "/manga/abc");
        manga.Chapters.Clear();
        manga.Chapters.Add(TestLib.Chapter("/chapter/2", number: 2, version: 3, modified: 9000));
        var conflict = await _client.SendAsync(Merge(stale, "B", cursor, caps: "chapter-delta"));

        // the server keeps its newer chapter and returns it to the stale uploader
        Assert.Equal("true", conflict.Headers.GetValues("X-Sync-Changed").Single());
        var body = BackupMessage.Parser.ParseFrom(await conflict.Content.ReadAsByteArrayAsync());
        Assert.True(TestLib.HasManga(body, MdSource, "/manga/abc"));
        var pulled = TestLib.FindManga(body, MdSource, "/manga/abc");
        Assert.Equal(5, pulled.Chapters.Single(c => c.Url == "/chapter/2").Version);
    }

    [Fact]
    public async Task PcSourceRefreshInsertReachesTheNextPhoneDelta()
    {
        await SeedAsync();
        var register = await _client.SendAsync(Merge(new BackupMessage(), "B", 0));
        var cursor = long.Parse(register.Headers.GetValues("X-Sync-Cursor").Single());

        var mangaId = await _library.Db.ReadAsync(
            db => db.Scalar<long>("SELECT id FROM manga WHERE source = $s AND url = $u",
                ("$s", MdSource), ("$u", "/manga/abc")));
        await _library.Store.SyncChaptersFromSourceAsync(mangaId, new[]
        {
            new SChapter("/chapter/1", "Chapter") { ChapterNumber = 1 },
            new SChapter("/chapter/4", "Chapter") { ChapterNumber = 4 },
        });

        var capped = await _client.SendAsync(Merge(new BackupMessage(), "B", cursor, caps: "chapter-delta"));
        Assert.Equal("true", capped.Headers.GetValues("X-Sync-Changed").Single());
        var body = BackupMessage.Parser.ParseFrom(await capped.Content.ReadAsByteArrayAsync());
        var pulled = TestLib.FindManga(body, MdSource, "/manga/abc");
        var chapter = Assert.Single(pulled.Chapters);
        Assert.Equal("/chapter/4", chapter.Url);
        Assert.True(chapter.Version > 0);
    }

    [Fact]
    public async Task PcSourceRefreshMetadataChangeReachesTheNextPhoneDelta()
    {
        await SeedAsync();
        var register = await _client.SendAsync(Merge(new BackupMessage(), "B", 0));
        var cursor = long.Parse(register.Headers.GetValues("X-Sync-Cursor").Single());

        var mangaId = await _library.Db.ReadAsync(
            db => db.Scalar<long>("SELECT id FROM manga WHERE source = $s AND url = $u",
                ("$s", MdSource), ("$u", "/manga/abc")));
        await _library.Store.SyncChaptersFromSourceAsync(mangaId, new[]
        {
            new SChapter("/chapter/1", "Chapter") { ChapterNumber = 1 },
            new SChapter("/chapter/2", "Renamed by scanlator") { ChapterNumber = 2 },
        });

        var capped = await _client.SendAsync(Merge(new BackupMessage(), "B", cursor, caps: "chapter-delta"));
        Assert.Equal("true", capped.Headers.GetValues("X-Sync-Changed").Single());
        var body = BackupMessage.Parser.ParseFrom(await capped.Content.ReadAsByteArrayAsync());
        var pulled = TestLib.FindManga(body, MdSource, "/manga/abc");
        var chapter = pulled.Chapters.Single(c => c.Url == "/chapter/2");
        Assert.Equal("Renamed by scanlator", chapter.Name);
        Assert.True(chapter.Version > 5);
    }

    [Fact]
    public async Task CappedAndUncappedAppliesConvergeToTheSameStoreState()
    {
        await SeedAsync();
        await _client.SendAsync(Merge(new BackupMessage(), "B", 0));
        await _client.SendAsync(Merge(new BackupMessage(), "C", 0));

        var changed = TestLib.Backup(ThreeChapterManga(version: 5, modified: 100));
        var manga = TestLib.FindManga(changed, MdSource, "/manga/abc");
        manga.Chapters.Clear();
        manga.Chapters.Add(TestLib.Chapter("/chapter/2", number: 2, version: 6, modified: 5000, read: true, page: 4));
        await _client.SendAsync(Merge(changed, "A", 1));

        var capped = BackupMessage.Parser.ParseFrom(
            await (await _client.SendAsync(Merge(new BackupMessage(), "B", 1, caps: "chapter-delta"))).Content.ReadAsByteArrayAsync());
        var uncapped = BackupMessage.Parser.ParseFrom(
            await (await _client.SendAsync(Merge(new BackupMessage(), "C", 1))).Content.ReadAsByteArrayAsync());

        // two fresh phone stores pull the same change, one capped, one uncapped
        var (phoneCappedDb, _) = TestLib.NewLibrary();
        var (phoneUncappedDb, _) = TestLib.NewLibrary();
        var cappedEngine = new SyncEngine(phoneCappedDb);
        var uncappedEngine = new SyncEngine(phoneUncappedDb);
        await cappedEngine.Restore(uncappedSnapshotSeed());
        await uncappedEngine.Restore(uncappedSnapshotSeed());
        await cappedEngine.Restore(capped);
        await uncappedEngine.Restore(uncapped);

        // the capped phone also keeps a local-only chapter the hub never saw
        var localOnly = TestLib.Backup(ThreeChapterManga(version: 5, modified: 100));
        var localManga = TestLib.FindManga(localOnly, MdSource, "/manga/abc");
        localManga.Chapters.Clear();
        localManga.Chapters.Add(TestLib.Chapter("/chapter/local", number: 99, version: 1, modified: 7));
        await cappedEngine.Restore(localOnly);

        using var cappedConn = phoneCappedDb.Open();
        using var uncappedConn = phoneUncappedDb.Open();
        static List<string> StoreItems(LibraryDatabase db, SqliteConnection conn)
        {
            return new ItemStore(db).AllItems(conn)
                .Where(i => i.Kind != SyncKind.Field)
                .Select(i => $"{i.Kind}|{i.Key}|{Convert.ToHexString(i.Payload.ToArray())}|{i.Version}|{i.ModifiedAt}")
                .OrderBy(x => x, StringComparer.Ordinal)
                .ToList();
        }
        var cappedItems = StoreItems(phoneCappedDb, cappedConn);
        var uncappedItems = StoreItems(phoneUncappedDb, uncappedConn);

        // both phones carry the same synced state; the capped phone additionally
        // keeps its local-only chapter that the hub never saw
        Assert.Equal(uncappedItems.Count + 1, cappedItems.Count);
        foreach (var item in uncappedItems)
        {
            Assert.Contains(item, cappedItems);
        }
        Assert.Contains(cappedItems, x => x.Contains("/chapter/local|", StringComparison.Ordinal));
        phoneCappedDb.Dispose();
        phoneUncappedDb.Dispose();
    }

    private BackupMessage uncappedSnapshotSeed()
    {
        // a fresh phone that already received the full store BEFORE the change: manga
        // with all three chapters at version 5, the category, no progress
        return TestLib.Backup(ThreeChapterManga())
            .WithCategories(TestLib.Category("Reading", 3, 0, version: 2, modified: 900));
    }
}
