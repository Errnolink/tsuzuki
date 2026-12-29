using System.Net;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Text.Json;
using Google.Protobuf;
using Tsuzuki.Core.Merging.Graph;
using Tsuzuki.Core.Proto;
using Tsuzuki.Core.Storage;
using Tsuzuki.Core.Sync;
using Xunit;
using BackupMessage = Tsuzuki.Core.Proto.Backup;

namespace Tsuzuki.Core.Tests;

/// <summary>
/// The hub's side of the merge exchange (docs/neko-merge/EXCHANGE.md) against a real hub on a
/// real port, restarted between pushes. Every case also runs with the switch off, where the
/// hub must answer as before the contract.
/// </summary>
public sealed class MergeExchangeHubTests : IDisposable
{
    private const long Merged = 6969;
    private const string New = "neko-merge-1";

    internal const string Group = """
        {"backupManga":[
         {"source":6969,"url":"/a","title":"Group","favorite":true,"dateAdded":10,"viewer":1,"version":4,"lastModifiedAt":80,
          "mergedMangaReferences":[
            {"mangaSourceId":6969,"mangaUrl":"/a","chapterSortMode":2,"chapterPriority":-1},
            {"mangaSourceId":1,"mangaUrl":"/a","isInfoManga":true,"getChapterUpdates":true,"downloadChapters":true},
            {"mangaSourceId":2,"mangaUrl":"/b","chapterPriority":1,"getChapterUpdates":true}]},
         {"source":1,"url":"/a","title":"A","thumbnailUrl":"//a.jpg","favorite":false,"version":3,"lastModifiedAt":100,
          "chapters":[{"url":"/1","name":"1","chapterNumber":1,"read":true,"lastPageRead":4,"version":2,"lastModifiedAt":50}],
          "history":[{"url":"/1","lastRead":500,"readDuration":60}]},
         {"source":2,"url":"/b","title":"B","favorite":false,"version":2,"lastModifiedAt":90,
          "chapters":[{"url":"/1","name":"1","chapterNumber":1,"read":true,"lastPageRead":2,"bookmark":true,"version":2,"lastModifiedAt":50}]}]}
        """;

    private const string OldEdit = """
        {"backupManga":[
         {"source":6969,"url":"/a","title":"Hacked","favorite":false,"dateAdded":10,"viewer":1,"version":9,"lastModifiedAt":900,
          "mergedMangaReferences":[
            {"mangaSourceId":6969,"mangaUrl":"/a","chapterSortMode":2,"chapterPriority":-1},
            {"mangaSourceId":1,"mangaUrl":"/a","isInfoManga":true,"getChapterUpdates":true,"downloadChapters":true}]},
         {"source":1,"url":"/a","title":"A","thumbnailUrl":"//a.jpg","favorite":true,"version":8,"lastModifiedAt":900,
          "chapters":[{"url":"/1","name":"1","chapterNumber":1,"read":true,"lastPageRead":9,"version":7,"lastModifiedAt":900}],
          "history":[{"url":"/1","lastRead":900,"readDuration":30}]},
         {"source":2,"url":"/b","title":"B","favorite":false,"version":8,"lastModifiedAt":900,
          "chapters":[{"url":"/1","name":"1","chapterNumber":1,"read":true,"lastPageRead":1,"bookmark":true,"version":7,"lastModifiedAt":900}]}]}
        """;

    private (LibraryDatabase Db, SqliteLibraryStore Store)? _library;
    private SyncHub _hub = null!;
    private HttpClient _client = null!;
    private string _key = "";
    private int _synced;

    public void Dispose()
    {
        _client.Dispose();
        _hub.Dispose();
        _library?.Db.Dispose();
    }

    private void Open(bool on)
    {
        _library ??= TestLib.NewLibrary();
        Start(on);
    }

    private void Start(bool on)
    {
        var (db, store) = _library!.Value;
        _hub = new SyncHub(db, store, preferredPort: 0, mergeExchange: on);
        _hub.StartAsync().GetAwaiter().GetResult();
        _key = _hub.GetPairing().ApiKey;
        _client = new HttpClient { BaseAddress = new Uri($"http://127.0.0.1:{_hub.Status.Port}") };
        _hub.DeviceSynced += (_, _) => _synced++;
    }

    /// <summary>The hub stops and starts again on the same library: a new process, as far as the code is concerned.</summary>
    private void Restart(bool on)
    {
        _client.Dispose();
        _hub.Dispose();
        Start(on);
    }

    private sealed record Answer(HttpStatusCode Status, byte[] Body, long Cursor, bool Changed, bool FullRequested,
        string? Form, string? RequestId, string? Base)
    {
        public BackupMessage Backup => BackupMessage.Parser.ParseFrom(Body);
        public BackupManga? Manga(long source, string url) => Backup.BackupManga.FirstOrDefault(m => m.Source == source && m.Url == url);
        public bool HasManga(long source, string url) => Backup.BackupManga.Any(m => m.Source == source && m.Url == url);
        public int Parents => Backup.BackupManga.Count(m => m.Source == Merged);
    }

    private async Task<Answer> Push(string device, long cursor, BackupMessage body, bool full = false, bool native = false, string? requestId = null)
    {
        using var request = new HttpRequestMessage(HttpMethod.Post, "/api/sync/v2/merge");
        request.Headers.TryAddWithoutValidation("X-API-Token", _key);
        request.Headers.TryAddWithoutValidation("X-Device-ID", device);
        request.Headers.TryAddWithoutValidation("X-Device-Name", device + "-name");
        request.Headers.TryAddWithoutValidation("X-Sync-Cursor", cursor.ToString());
        if (full) request.Headers.TryAddWithoutValidation("X-Sync-Full", "true");
        if (native) request.Headers.TryAddWithoutValidation("X-Sync-Caps", "chapter-delta," + New);
        if (requestId is not null) request.Headers.TryAddWithoutValidation("X-Sync-Request-ID", requestId);
        request.Content = new ByteArrayContent(body.ToByteArray());
        request.Content.Headers.ContentType = new MediaTypeHeaderValue("application/octet-stream");
        using var response = await _client.SendAsync(request);
        var bytes = await response.Content.ReadAsByteArrayAsync();
        string? Header(string name) => response.Headers.TryGetValues(name, out var values) ? values.FirstOrDefault() : null;
        return new Answer(response.StatusCode, bytes, long.Parse(Header("X-Sync-Cursor") ?? "-1"), Header("X-Sync-Changed") == "true",
            Header("X-Sync-Full-Requested") == "true", Header("X-Sync-Form"), Header("X-Sync-Request-ID"), Header("X-Sync-Base"));
    }

    [Fact]
    public async Task ASyncKeepsTheLibraryBusyUntilItIsAnswered()
    {
        Open(on: true);
        var db = _library!.Value.Db;
        using var hold = new ManualResetEventSlim();
        var held = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var writing = Task.Run(() => db.WriteAsync(_ => { held.SetResult(); hold.Wait(); return 0; }));
        await held.Task;
        var push = Push("phone", 0, TestLib.Backup(TestLib.Manga(1001, "/a", "Alpha")), full: true, native: true);
        for (var i = 0; i < 200 && !db.Activity.Busy; i++) await Task.Delay(20);
        Assert.True(db.Activity.Busy);
        hold.Set();
        Assert.Equal(HttpStatusCode.OK, (await push).Status);
        await writing;
        await db.Activity.WhenIdleAsync().WaitAsync(TimeSpan.FromSeconds(20));
    }

    private async Task<Answer> Snapshot(bool native)
    {
        using var request = new HttpRequestMessage(HttpMethod.Get, "/api/sync/v2/snapshot");
        request.Headers.TryAddWithoutValidation("X-API-Token", _key);
        if (native) request.Headers.TryAddWithoutValidation("X-Sync-Caps", New);
        using var response = await _client.SendAsync(request);
        return new Answer(response.StatusCode, await response.Content.ReadAsByteArrayAsync(), 0, false, false,
            response.Headers.TryGetValues("X-Sync-Form", out var form) ? form.FirstOrDefault() : null, null, null);
    }

    private static BackupMessage Legacy(string json) =>
        BackupMessage.Parser.ParseFrom(MergeGraphBooks.FromText(json).Write());

    /// <summary>The native form of the group, as a new phone sends it: the projection without its parent, the manifest with `native` and `generation`.</summary>
    private static BackupMessage Native(long generation, string? originsRole = null, string extraOrigin = "", string text = Group)
    {
        var title = MergeConverter.Convert(MergeGraphBooks.FromText(text)).Titles[0];
        var tree = title.ToTree();
        var origins = tree["origins"]!.AsList().ToList();
        if (originsRole is not null) origins[1] = WithRole(origins[1], originsRole);
        if (extraOrigin.Length > 0) origins.Add(WithRole(JsonTree.Map()
            .Put("key", JsonTree.Map().Put("source", JsonTree.Of(3)).Put("url", JsonTree.Of("/c"))).Put("role", JsonTree.Of("")), "attached"));
        title = LibraryTitle.FromTree(tree.Put("origins", JsonTree.List(origins)));
        var records = MergeForms.NativeRecords(title, generation);
        var backup = new BackupMessage();
        backup.BackupManga.AddRange(records.Select(r => BackupManga.Parser.ParseFrom(r.Write())));
        return backup;
    }

    private static JsonTree WithRole(JsonTree origin, string role)
    {
        var copy = JsonTree.Map();
        foreach (var entry in origin.Entries) copy.Put(entry.Key, entry.Key == "role" ? JsonTree.Of(role) : entry.Value);
        return copy;
    }

    private static BackupChapter Chapter(string url, int page, bool bookmark = false, int version = 9, long modified = 900)
    {
        var chapter = TestLib.Chapter(url, read: true, page: page, version: version, modified: modified);
        chapter.Bookmark = bookmark;
        return chapter;
    }

    private static BackupMessage WithChapters(BackupMessage backup, long source, string url, params BackupChapter[] chapters)
    {
        var manga = backup.BackupManga.First(m => m.Source == source && m.Url == url);
        manga.Chapters.Clear();
        manga.Chapters.AddRange(chapters);
        return backup;
    }


    private async Task<long> Seq()
    {
        var db = _library!.Value.Db;
        return await db.ReadAsync(connection => db.GetSeq(connection));
    }

    private async Task<long> Count(string table)
    {
        var db = _library!.Value.Db;
        await db.WriteAsync(connection => { MergeState.Ensure(connection); return 0; });
        return await db.ReadAsync(connection => connection.Scalar<long>("SELECT COUNT(*) FROM " + table));
    }

    private async Task<BackupMessage> Stored()
    {
        var (db, store) = _library!.Value;
        var (backup, wire, _, _) = new SyncEngine(db, store).Snapshot();
        return backup ?? BackupMessage.Parser.ParseFrom(wire!);
    }

    private static void ProgressIs(BackupMessage stored, long source, string url, int page, bool bookmark, long lastRead, long duration)
    {
        var manga = stored.BackupManga.Single(m => m.Source == source && m.Url == url);
        var chapter = manga.Chapters.Single(c => c.Url == "/1");
        Assert.Equal((page, bookmark, true), ((int)chapter.LastPageRead, chapter.Bookmark, chapter.Read));
        if (lastRead == 0)
        {
            Assert.Empty(manga.History);
            return;
        }
        var history = manga.History.Single(h => h.Url == "/1");
        Assert.Equal((lastRead, duration), (history.LastRead, history.ReadDuration));
    }

    /// <summary>The contract's C2: a record without the field is a favourite.</summary>
    private static bool Favourite(BackupManga manga) => !manga.HasFavorite || manga.Favorite;

    private static JsonTree Manifest(BackupManga owner)
    {
        var (_, manifest) = MergeManifest.Detach(owner.Memo.ToByteArray());
        return manifest ?? throw new InvalidOperationException("the owner carries no manifest");
    }


    [Theory]
    [InlineData(true)]
    [InlineData(false)]
    public async Task CapabilityIsAnnouncedOnlyWithTheSwitch(bool on)
    {
        Open(on);
        using var request = new HttpRequestMessage(HttpMethod.Get, "/api/sync/v2/capabilities");
        request.Headers.TryAddWithoutValidation("X-API-Token", _key);
        using var response = await _client.SendAsync(request);
        response.EnsureSuccessStatusCode();
        using var json = await response.Content.ReadFromJsonAsync<JsonDocument>();
        var caps = json!.RootElement.GetProperty("caps").EnumerateArray().Select(c => c.GetString()).ToList();
        Assert.Equal(on, caps.Contains(New));
        Assert.Contains("chapter-delta", caps);
    }

    [Fact]
    public async Task ARemovedMergeWithNoPartsDoesNotAskForEverythingForever()
    {
        Open(true);
        // What an undone merge can leave on the phone: its title, out of the library, with no parts.
        var emptied = Legacy(Group);
        foreach (var part in emptied.BackupManga.Where(m => m.Source != Merged).ToList()) emptied.BackupManga.Remove(part);
        var leftover = Assert.Single(emptied.BackupManga);
        leftover.Favorite = false;
        leftover.MergedMangaReferences.Clear();
        var first = await Push("new", 0, TestLib.Backup(TestLib.Manga(1001, "/plain", "Plain")), full: true, native: true, requestId: "new:1");

        // A small upload can miss the parts. A full one has nothing left to send.
        var small = await Push("new", first.Cursor, emptied, native: true, requestId: "new:2");
        Assert.Equal(HttpStatusCode.OK, small.Status);
        Assert.True(small.FullRequested);
        var full = await Push("new", small.Cursor, emptied, full: true, native: true, requestId: "new:3");
        Assert.Equal(HttpStatusCode.OK, full.Status);
        Assert.False(full.FullRequested);
        Assert.Equal(1, await Count("sync_stage"));
    }

    [Theory]
    [InlineData(true)]
    [InlineData(false)]
    public async Task NewPhoneClaimsATitleAndNothingMovesAfterARestart(bool on)
    {
        Open(on);
        // A phone sends the new form only to a hub that announced it.
        BackupMessage Upload() => on ? Native(1) : Legacy(Group);
        var first = await Push("new", 0, Upload(), full: true, native: true, requestId: "new:1");
        Assert.Equal(HttpStatusCode.OK, first.Status);
        Assert.Equal(on, first.Form == "native");
        Assert.Equal(on, first.FullRequested);
        Assert.Equal(on ? "new:1" : null, first.RequestId);
        Assert.Equal(on ? "0" : null, first.Base);
        Assert.Equal(on, (await Count("sync_title")) == 1);
        var stored = await Stored();
        Assert.Equal("Group", TestLib.FindManga(stored, Merged, "/a").Title);
        Assert.True(TestLib.HasManga(stored, 1, "/a") && TestLib.HasManga(stored, 2, "/b"));
        ProgressIs(stored, 1, "/a", 4, false, 500, 60);
        ProgressIs(stored, 2, "/b", 2, true, 0, 0);
        var seq = await Seq();

        Restart(on);
        Assert.Equal(on, (await Count("sync_title")) == 1);
        var again = await Push("new", first.Cursor, Upload(), native: true);
        Assert.Equal(on ? "native" : null, again.Form);
        Assert.Equal(seq, await Seq());
        Assert.False(again.Changed);
        Assert.False(again.FullRequested);
    }

    [Fact]
    public async Task ATrackerThatRoseIsKeptTogetherWithNewHistory()
    {
        static string Tracked(int chapter) => Group.Replace("\"viewer\":1,", "\"viewer\":1,\"tracking\":[{\"syncId\":2,\"libraryId\":5,\"mediaId\":77,\"title\":\"Group\",\"lastChapterRead\":" + chapter + "}],", StringComparison.Ordinal);
        Open(true);
        await Push("new", 0, Native(1, text: Tracked(3)), full: true, native: true);
        Assert.Equal(3, TestLib.FindManga(await Stored(), Merged, "/a").Tracking.Single().LastChapterRead);

        var old = Legacy(Tracked(8));
        old.BackupManga.Single(m => m.Source == Merged).History.Add(new BackupHistory { Url = "/1", LastRead = 990, ReadDuration = 5 });
        await Push("old", 0, old, full: true);
        var parent = TestLib.FindManga(await Stored(), Merged, "/a");
        Assert.Equal(990, parent.History.Single().LastRead);
        Assert.Equal(8, parent.Tracking.Single().LastChapterRead);
    }

    [Fact]
    public async Task OldPhoneCannotOverwriteATitleANewPhoneClaimed()
    {
        Open(true);
        var claim = await Push("new", 0, Native(1), full: true, native: true);
        Assert.Equal(0, claim.Parents);
        Assert.Equal(1, Manifest(claim.Manga(1, "/a")!)["generation"]!.AsLong());
        Assert.True(Manifest(claim.Manga(1, "/a")!)["native"]!.AsBool());

        var old = await Push("old", 0, Legacy(OldEdit), full: true);
        Assert.Equal(HttpStatusCode.OK, old.Status);
        Assert.Equal("legacy", old.Form);
        Assert.Equal(1, old.Parents);
        Assert.Equal("Group", old.Manga(Merged, "/a")!.Title);
        Assert.Equal(3, old.Manga(Merged, "/a")!.MergedMangaReferences.Count);
        Assert.False(Favourite(old.Manga(1, "/a")!));

        var stored = await Stored();
        Assert.Equal("Group", TestLib.FindManga(stored, Merged, "/a").Title);
        Assert.True(Favourite(TestLib.FindManga(stored, Merged, "/a")));
        Assert.False(Favourite(TestLib.FindManga(stored, 1, "/a")));
        // The further place, the bookmark and the later time survive; the lower page from the old phone does not win.
        ProgressIs(stored, 1, "/a", 9, false, 900, 60);
        ProgressIs(stored, 2, "/b", 2, true, 0, 0);
        Assert.True(await Count("sync_stage") >= 2);

        var before = await Count("sync_stage");
        var only = await Push("old", old.Cursor, WithChapters(Legacy(Group), 2, "/b", Chapter("/1", 7, bookmark: true, version: 12, modified: 950)));
        Assert.Equal("legacy", only.Form);
        Assert.Equal(before, await Count("sync_stage"));
        ProgressIs(await Stored(), 2, "/b", 7, true, 0, 0);

        Restart(true);
        var full = await Snapshot(native: false);
        Assert.Equal("legacy", full.Form);
        Assert.Equal(1, full.Parents);
        Assert.False(Favourite(full.Manga(2, "/b")!));
    }

    [Fact]
    public async Task NewPhoneReceivesTheOldGroupsInNativeForm()
    {
        Open(true);
        var old = await Push("old", 0, Legacy(Group), full: true);
        Assert.Equal("legacy", old.Form);
        Assert.Equal(0, await Count("sync_title"));

        var native = await Push("new", 0, new BackupMessage(), full: true, native: true);
        Assert.Equal("native", native.Form);
        Assert.Equal(0, native.Parents);
        var owner = native.Manga(1, "/a")!;
        Assert.Equal("Group", owner.Title);
        Assert.True(Favourite(owner));
        Assert.Equal(0, Manifest(owner)["generation"]!.AsLong());
        Assert.True(Manifest(owner)["native"]!.AsBool());
        Assert.False(Favourite(native.Manga(2, "/b")!));
        Assert.Empty(native.Manga(2, "/b")!.MergedMangaReferences);
        Assert.Equal("legacy", (await Snapshot(native: false)).Form);
        Assert.Equal(0, (await Snapshot(native: true)).Parents);

        // A chapter read on the PC's rows reaches a native partner as a delta without a parent.
        var stored = await Stored();
        var moved = WithChapters(Legacy(Group), 2, "/b", Chapter("/1", 6, bookmark: true, version: 5, modified: 700));
        await Push("old", old.Cursor, moved);
        var delta = await Push("new2", native.Cursor, new BackupMessage(), native: true);
        Assert.Equal("native", delta.Form);
        Assert.Equal(0, delta.Parents);
        Assert.True(delta.HasManga(1, "/a") && delta.HasManga(2, "/b"));
        ProgressIs(delta.Backup, 2, "/b", 6, true, 0, 0);
        var legacyDelta = await Push("old2", old.Cursor, new BackupMessage());
        Assert.Equal("legacy", legacyDelta.Form);
        Assert.Equal(1, legacyDelta.Parents);
        ProgressIs(legacyDelta.Backup, 2, "/b", 6, true, 0, 0);
    }

    [Fact]
    public async Task StaleGenerationNeverReattachesWhatWasDetached()
    {
        Open(true);
        var claim = await Push("new", 0, Native(1), full: true, native: true);
        var detached = await Push("new", claim.Cursor, Native(2, originsRole: "detached"), native: true);
        Assert.True(detached.FullRequested);
        var stored = await Stored();
        Assert.Equal(2, TestLib.FindManga(stored, Merged, "/a").MergedMangaReferences.Count);
        ProgressIs(stored, 2, "/b", 2, true, 0, 0);

        // An older full, built before the detach, with new reading on the detached origin.
        var stale = await Push("new", 0, WithChapters(Native(1), 2, "/b", Chapter("/1", 8, bookmark: true, version: 20, modified: 990)),
            full: true, native: true);
        stored = await Stored();
        Assert.Equal(2, TestLib.FindManga(stored, Merged, "/a").MergedMangaReferences.Count);
        Assert.Equal(2, Manifest(TestLib.FindManga(stored, 1, "/a"))["generation"]!.AsLong());
        ProgressIs(stored, 2, "/b", 8, true, 0, 0);
        Assert.False(stale.FullRequested);
        Assert.Equal(2, stale.Manga(1, "/a") is { } m ? Manifest(m)["generation"]!.AsLong() : -1);
    }

    [Fact]
    public async Task SameGenerationWithDifferentTopologyEndsTheSameOnBothSides()
    {
        Open(true);
        var first = await Push("one", 0, Native(2), full: true, native: true);
        var other = await Push("two", 0, Native(2, extraOrigin: "yes"), full: true, native: true);
        var held = await Stored();
        var manifest = Manifest(TestLib.FindManga(held, 1, "/a"));
        Assert.Equal("peer", manifest["title"]!["review"]!.AsList().Single().AsText());
        Assert.Contains(manifest["title"]!["conflicts"]!.AsList(), c => c["field"]!.AsText() == "peer:title");
        var before = await Seq();
        var again = await Push("two", other.Cursor, Native(2, extraOrigin: "yes"), native: true);
        Assert.Equal(before, await Seq());
        Assert.False(again.Changed);
        // The device that came second is told what the hub holds now.
        Assert.Equal(manifest.ToString(), Manifest(other.Manga(1, "/a")!).ToString());
        var stored = await Stored();
        ProgressIs(stored, 1, "/a", 4, false, 500, 60);
        ProgressIs(stored, 2, "/b", 2, true, 0, 0);
    }

    [Fact]
    public async Task Retrying_a_delta_after_restart_returns_the_original_answer_without_notifying_twice()
    {
        Open(true);
        var joined = await Push("phone", 0, TestLib.Backup(TestLib.Manga(1, "/a", version: 1)), full: true, native: true);
        await Push("other", 0, TestLib.Backup(TestLib.Manga(2, "/b", version: 1)));
        var delta = await Push("phone", joined.Cursor, TestLib.Backup(), native: true, requestId: "phone:7");
        Assert.True(delta.HasManga(2, "/b"));
        await Push("other", 0, TestLib.Backup(TestLib.Manga(3, "/c", version: 1)));
        var notifications = _synced;
        Restart(true);
        var again = await Push("phone", joined.Cursor, TestLib.Backup(), native: true, requestId: "phone:7");

        Assert.Equal(delta.Body, again.Body);
        Assert.Equal(delta.Cursor, again.Cursor);
        Assert.Equal(notifications, _synced);
    }

    [Fact]
    public async Task A_repeated_request_id_with_a_different_body_is_not_answered_from_memory()
    {
        Open(true);
        var first = await Push("phone", 0, TestLib.Backup(), full: true, native: true, requestId: "phone:7");
        var second = await Push("phone", first.Cursor, TestLib.Backup(TestLib.Manga(1, "/a", "Alpha", version: 1)), native: true, requestId: "phone:7");

        Assert.True(TestLib.HasManga(await Stored(), 1, "/a"));
        Assert.True(second.Cursor > first.Cursor);
    }

    [Fact]
    public async Task UnpairedDevicePairsAgainWithAFullAndTheClaimsStay()
    {
        Open(true);
        var claim = await Push("new", 0, Native(1), full: true, native: true, requestId: "new:1");
        Assert.Equal(1, await Count("sync_answer"));
        await _hub.RemoveDeviceAsync("new");
        Assert.Equal(0, await Count("sync_answer"));
        Assert.Equal(1, await Count("sync_title"));
        Restart(true);
        var again = await Push("new", 0, Native(1), full: true, native: true, requestId: "new:2");
        Assert.Equal(HttpStatusCode.OK, again.Status);
        Assert.Equal("native", again.Form);
        Assert.Equal("new:2", again.RequestId);
        Assert.Equal(0, again.Parents);
        Assert.Equal(claim.Cursor == again.Cursor ? claim.Body : again.Body, again.Body);
    }

    [Theory]
    [InlineData(true)]
    [InlineData(false)]
    public async Task ARepeatedRequestIsAnsweredOnce(bool on)
    {
        Open(on);
        var first = await Push("new", 0, Native(1), full: true, native: true, requestId: "new:7");
        var synced = _synced;
        var seq = await Seq();
        Restart(on);
        var again = await Push("new", 0, Native(1), full: true, native: true, requestId: "new:7");
        Assert.Equal(first.Body, again.Body);
        Assert.Equal((first.Cursor, first.Changed, first.FullRequested), (again.Cursor, again.Changed, again.FullRequested));
        Assert.Equal(on ? "new:7" : null, again.RequestId);
        Assert.Equal(on ? "0" : null, again.Base);
        Assert.Equal(seq, await Seq());
        Assert.Equal(on ? synced : synced + 1, _synced);
        Assert.Equal(on ? 1 : 0, await Count("sync_answer"));
    }

    [Fact]
    public async Task WithTheSwitchOffTheHubAnswersAsToday()
    {
        Open(false);
        var old = await Push("old", 0, Legacy(Group), full: true);
        Assert.Null(old.Form);
        Assert.Null(old.RequestId);
        Assert.Null(old.Base);
        var stored = await Stored();
        Assert.Equal(1, stored.BackupManga.Count(m => m.Source == Merged));

        // A native upload is a plain upload of listing records: no claim, no fence, the store keeps them as they came.
        var native = await Push("new", 0, Native(1), full: true, native: true, requestId: "new:1");
        Assert.Null(native.Form);
        Assert.Equal(0, await Count("sync_title"));
        Assert.Equal(0, await Count("sync_stage"));
        Assert.Equal(0, await Count("sync_answer"));
        Assert.Null((await Snapshot(native: true)).Form);
        var edit = await Push("old2", 0, Legacy(OldEdit), full: true);
        Assert.Equal("Hacked", edit.Manga(Merged, "/a")!.Title);
    }

    private static readonly (long Uid, string Name)[] Shelves = [(11, "Reading"), (12, "Later")];

    private static BackupMessage Shelved(BackupMessage backup, long source, params long[] orders)
    {
        backup.BackupCategories.AddRange(Shelves.Select((shelf, order) => new BackupCategory { Name = shelf.Name, Uid = shelf.Uid, Order = order, Version = 1 }));
        backup.BackupManga.Single(m => m.Source == source && m.Url == "/a").Categories.Add(orders);
        return backup;
    }

    private static BackupMessage Changed(int version, bool favourite, long shelf, int chapter = 3, string? extraOrigin = null, string? role = null, long generation = 1)
    {
        var text = Group.Replace("\"title\":\"Group\",\"favorite\":true", "\"title\":\"Group\",\"favorite\":" + (favourite ? "true" : "false")
                + ",\"tracking\":[{\"syncId\":2,\"libraryId\":5,\"mediaId\":77,\"title\":\"Group\",\"lastChapterRead\":" + chapter + "}]", StringComparison.Ordinal)
            .Replace("\"version\":4", "\"version\":" + version, StringComparison.Ordinal);
        var backup = Native(generation, role, extraOrigin ?? "", text);
        backup.BackupManga.Single(m => m.Source == 1).Version = version;
        return Shelved(backup, 1, shelf);
    }

    private static string? Shelf(Answer answer, long source, string url)
    {
        var order = Assert.Single(answer.Manga(source, url)!.Categories);
        return answer.Backup.BackupCategories.Single(c => c.Order == order).Name;
    }

    [Theory]
    [InlineData(true, 0, false, 0)]
    [InlineData(false, 0, true, 0)]
    [InlineData(true, 0, true, 1)]
    [InlineData(true, 1, true, 0)]
    [InlineData(true, 1, false, 0)]
    public async Task ACategoryOrFavouriteChangedAtTheSameGenerationArrives(bool before, long shelfBefore, bool after, long shelfAfter)
    {
        Open(true);
        var one = await Push("one", 0, Changed(4, before, shelfBefore), full: true, native: true);
        var two = await Push("two", 0, new BackupMessage(), full: true, native: true);
        Assert.Equal((before, Shelves[shelfBefore].Name), (Favourite(two.Manga(1, "/a")!), Shelf(two, 1, "/a")));

        await Push("one", one.Cursor, Changed(5, after, shelfAfter), native: true);
        var delta = await Push("two", two.Cursor, new BackupMessage(), native: true);
        Assert.Equal((after, Shelves[shelfAfter].Name), (Favourite(delta.Manga(1, "/a")!), Shelf(delta, 1, "/a")));
        Assert.Null(Manifest(delta.Manga(1, "/a")!)["title"]!["conflicts"]);
        Assert.Null(Manifest(delta.Manga(1, "/a")!)["title"]!["review"]);
        Assert.Equal(1, Manifest(delta.Manga(1, "/a")!)["generation"]!.AsLong());

        Restart(true);
        foreach (var legacy in new[] { await Push("old", 0, new BackupMessage(), full: true), await Push("old2", two.Cursor, new BackupMessage()) })
            Assert.Equal((after, Shelves[shelfAfter].Name), (Favourite(legacy.Manga(Merged, "/a")!), Shelf(legacy, Merged, "/a")));
    }

    [Fact]
    public async Task AnOlderStateAtTheSameGenerationTakesNothingBackAndItsSenderIsTold()
    {
        Open(true);
        await Push("one", 0, Changed(8, true, 1, chapter: 6), full: true, native: true);
        var seen = await Push("two", 0, new BackupMessage(), full: true, native: true);
        var answer = await Push("two", seen.Cursor, Changed(5, false, 0, chapter: 9), native: true);
        var owner = answer.Manga(1, "/a")!;
        Assert.Equal((true, "Later", 9f), (Favourite(owner), Shelf(answer, 1, "/a"), owner.Tracking.Single().LastChapterRead));
        var stored = TestLib.FindManga(await Stored(), Merged, "/a");
        Assert.Equal((true, 9f), (Favourite(stored), stored.Tracking.Single().LastChapterRead));
    }

    [Theory]
    [InlineData("detached", "")]
    [InlineData(null, "yes")]
    public async Task TwoTopologiesAtTheSameGenerationTakeTheNewerStateWhicheverWins(string? role, string extra)
    {
        async Task<(string Origins, bool Favourite, string? Shelf, float Chapter)> After(params BackupMessage[] uploads)
        {
            Open(true);
            var device = 0;
            foreach (var upload in uploads) await Push("phone" + device++, 0, upload, full: true, native: true);
            var last = await Push("reader", 0, new BackupMessage(), full: true, native: true);
            var owner = last.Manga(1, "/a")!;
            var title = Manifest(owner)["title"]!;
            Assert.Equal("peer:title", Assert.Single(title["conflicts"]!.AsList())["field"]!.AsText());
            Dispose();
            _library = null;
            return (string.Join(' ', title["origins"]!.AsList().Select(o => o["key"]!["source"]!.AsLong() + ":" + o["role"]!.AsText()).Order()),
                Favourite(owner), Shelf(last, 1, "/a"), owner.Tracking.Single().LastChapterRead);
        }

        var first = await After(Changed(4, true, 0, chapter: 9, generation: 2), Changed(6, false, 1, generation: 2, role: role, extraOrigin: extra));
        var second = await After(Changed(6, false, 1, generation: 2, role: role, extraOrigin: extra), Changed(4, true, 0, chapter: 9, generation: 2));
        Assert.Equal(first, second);
        Assert.Equal((false, "Later", 9f), (first.Favourite, first.Shelf, first.Chapter));
        Open(true);
    }

    [Fact]
    public async Task AFavouriteChangedOnThePcReachesANewPhoneAndAnOlderUploadDoesNotUndoIt()
    {
        Open(true);
        var claim = await Push("one", 0, Changed(4, true, 0), full: true, native: true);
        var store = _library!.Value.Store;
        await store.SetFavoriteAsync((await store.FindMangaIdAsync(Merged, "/a"))!.Value, false);
        var delta = await Push("one", claim.Cursor, new BackupMessage(), native: true);
        Assert.False(Favourite(delta.Manga(1, "/a")!));
        Assert.Null(Manifest(delta.Manga(1, "/a")!)["title"]!["review"]);
        Assert.Equal(5, Manifest(delta.Manga(1, "/a")!)["title"]!["wrapper"]!["header"]!["version"]!.AsLong());
        var again = await Push("two", 0, Changed(4, true, 0), full: true, native: true);
        Assert.False(Favourite(again.Manga(1, "/a")!));
    }

    [Fact]
    public async Task ATitleOfOneListingTravelsWithoutAManifestAndNeverGetsAMergedTitle()
    {
        Open(true);
        var plain = Legacy("""{"backupManga":[{"source":4,"url":"/solo","title":"Solo","version":2}]}""");
        await Push("old", 0, plain, full: true);
        var full = await Push("one", 0, new BackupMessage(), full: true, native: true);
        Assert.Null(MergeManifest.Detach(full.Manga(4, "/solo")!.Memo.ToByteArray()).Manifest);
        await Push("one", full.Cursor, full.Backup, native: true);
        Assert.Equal(0, await Count("sync_title"));
        Assert.DoesNotContain((await Stored()).BackupManga, m => m.Source == Merged);
    }

    [Fact]
    public async Task ACategoryTheHubDoesNotKnowYetArrivesTogetherWithItsTitle()
    {
        Open(true);
        var one = await Push("one", 0, Changed(4, true, 0), full: true, native: true);
        var upload = Changed(5, true, 0);
        upload.BackupCategories.Add(new BackupCategory { Name = "New", Uid = 13, Order = 2, Version = 1 });
        var owner = upload.BackupManga.Single(m => m.Source == 1);
        owner.Categories.Clear();
        owner.Categories.Add(2);
        await Push("one", one.Cursor, upload, native: true);
        var other = await Push("two", 0, new BackupMessage(), full: true, native: true);
        Assert.Equal("New", Shelf(other, 1, "/a"));
    }

    private async Task<long> OpenConverted(string text = Group)
    {
        await OpenMergeStore(text);
        return await ConvertOnly();
    }

    private async Task OpenMergeStore(string text)
    {
        var folder = Path.Combine(TestLib.TempRoot, Guid.NewGuid().ToString("N"));
        Directory.CreateDirectory(folder);
        var db = new LibraryDatabase(Path.Combine(folder, "library.db"), true);
        db.Initialise();
        await db.SetMetaAsync("local_device_id", "pc-test");
        var store = new SqliteLibraryStore(db, _ => true);
        _library = (db, store);
        if (text.Length > 0) await new Tsuzuki.Core.Backup.BackupService(db, store).RestoreAsync(new MemoryStream(Legacy(text).ToByteArray()));
        Open(true);
    }

    private async Task<long> ConvertOnly()
    {
        var (db, store) = _library!.Value;
        var made = await new Tsuzuki.Core.Backup.BackupService(db, store)
            .CreateAsync(new Tsuzuki.Core.Backup.LocalFolderTarget(Path.Combine(Path.GetDirectoryName(db.Path)!, "backups", Guid.NewGuid().ToString("N"))));
        var merges = new MergeStore(db, store);
        var result = await merges.ConvertAsync(Assert.Single(await merges.CandidatesAsync()), await VerifiedBackup.ReadAsync(made.Location));
        Assert.Equal((ConversionOutcome.Done, ""), (result.Outcome, result.Reason));
        return result.MangaId;
    }

    [Fact]
    public async Task ATitleANewPhoneClaimedKeepsItsGenerationWhenItIsConvertedAndPutBack()
    {
        await OpenMergeStore("");
        await Push("new", 0, Changed(4, true, 1, generation: 5), full: true, native: true);
        var store = _library!.Value.Store;
        await store.SetFavoriteAsync((await store.FindMangaIdAsync(Merged, "/a"))!.Value, false);
        var id = await ConvertOnly();
        Assert.Equal(0, await Merges());
        async Task Check()
        {
            var full = await Push("other", 0, new BackupMessage(), full: true, native: true);
            var owner = full.Manga(1, "/a")!;
            Assert.Equal((5L, false, "Later", 0), (Manifest(owner)["generation"]!.AsLong(), Favourite(owner), Shelf(full, 1, "/a"), full.Parents));
            Assert.Null(Manifest(owner)["title"]!["review"]);
        }
        await Check();
        await Push("late", 0, Native(4, originsRole: "detached"), full: true, native: true);
        Assert.Equal("1:primary 2:attached", await Listings(id));
        var backups = new Tsuzuki.Core.Backup.BackupService(_library!.Value.Db, store);
        var made = await backups.CreateAsync(new Tsuzuki.Core.Backup.LocalFolderTarget(Path.Combine(Path.GetDirectoryName(_library!.Value.Db.Path)!, "backups")));
        Assert.Equal(ConversionOutcome.Done, (await new MergeStore(_library!.Value.Db, store).RevertAsync(id, await VerifiedBackup.ReadAsync(made.Location))).Outcome);
        await Check();
    }

    private Task<long> Merges() => _library!.Value.Db.ReadAsync(db => db.Scalar<long>("SELECT COUNT(*) FROM manga WHERE source = 6969"));

    private Task<string> Listings(long id) => _library!.Value.Db.ReadAsync(db => string.Join(' ',
        db.Query("SELECT source, role FROM merge_origin WHERE manga_id = $id ORDER BY source", ("$id", id)).Select(row => row.Long("source") + ":" + row.Text("role"))));

    [Fact]
    public async Task APartOfAConvertedTitleLeadsToItsOldRecord()
    {
        await OpenConverted();
        var (db, store) = _library!.Value;
        foreach (var part in new[] { "1|/a", "2|/b" })
            Assert.Equal("6969|/a", await db.ReadAsync(connection => MergeForms.ParentOfPart(connection, store.Items, part)));
        Assert.Null(await db.ReadAsync(connection => MergeForms.ParentOfPart(connection, store.Items, "3|/c")));
    }

    [Fact]
    public async Task AConvertedTitleGoesOutInTheFormOfItsPartner()
    {
        var id = await OpenConverted();
        var native = await Push("new", 0, new BackupMessage(), full: true, native: true);
        Assert.Equal(0, native.Parents);
        var owner = native.Manga(1, "/a")!;
        Assert.Equal(("Group", true, 1L), (owner.Title, Favourite(owner), Manifest(owner)["generation"]!.AsLong()));
        Assert.Null(Manifest(owner)["title"]!["review"]);
        var old = await Push("old", 0, new BackupMessage(), full: true);
        Assert.Equal(1, old.Parents);

        var store = _library!.Value.Store;
        await store.SetChaptersReadAsync([(await store.GetChaptersAsync(id)).First(c => c.Source == 2).ChapterId], false);
        var delta = await Push("new", native.Cursor, new BackupMessage(), native: true);
        Assert.Equal(0, delta.Parents);
        Assert.False(delta.Manga(2, "/b")!.Chapters.Single().Read);
        Assert.Equal("Group", delta.Manga(1, "/a")!.Title);
        await store.SetFavoriteAsync(id, false);
        delta = await Push("new", delta.Cursor, new BackupMessage(), native: true);
        Assert.False(Favourite(delta.Manga(1, "/a")!));
        Assert.Null(Manifest(delta.Manga(1, "/a")!)["title"]!["review"]);
        var legacy = await Push("old", old.Cursor, new BackupMessage());
        Assert.False(Favourite(legacy.Manga(Merged, "/a")!));
        Assert.Equal(3, legacy.Manga(Merged, "/a")!.MergedMangaReferences.Count);
    }

    [Theory]
    [InlineData(true)]
    [InlineData(false)]
    public async Task AnOldPhoneNeverMakesTheOldMergedTitleBesideAConvertedOne(bool full)
    {
        var id = await OpenConverted();
        var cursor = full ? 0 : (await Push("old", 0, new BackupMessage(), full: true)).Cursor;
        var answer = await Push("old", cursor, Legacy(OldEdit), full: full);
        Assert.Equal(0, await Merges());
        var entry = Assert.Single(await _library!.Value.Store.GetLibraryAsync());
        Assert.Equal((id, "Group", true), (entry.MangaId, entry.Title, entry.IsMerged));
        Assert.Equal("1:primary 2:attached", await Listings(id));
        var stored = await Stored();
        ProgressIs(stored, 1, "/a", 9, false, 900, 60);
        ProgressIs(stored, 2, "/b", full ? 2 : 1, true, 0, 0);
        Assert.True(await Count("sync_stage") > 0);

        var moved = Legacy(OldEdit.Replace("\"url\":\"/a\",\"title\":\"Hacked\"", "\"url\":\"/other\",\"title\":\"Hacked\"", StringComparison.Ordinal));
        await Push("old", answer.Cursor, moved, full: full);
        Assert.Equal(0, await Merges());
        Assert.Single(await _library!.Value.Store.GetLibraryAsync());

        Restart(true);
        var again = await Push("old", 0, new BackupMessage(), full: true);
        Assert.Equal(("Group", 1), (again.Manga(Merged, "/a")!.Title, again.Parents));
    }

    [Fact]
    public async Task ANewPhonesEditOfAConvertedTitleIsFollowed()
    {
        var id = await OpenConverted();
        var full = await Push("new", 0, new BackupMessage(), full: true, native: true);
        var added = Native(2, extraOrigin: "yes");
        added.BackupManga.Add(new BackupManga { Source = 3, Url = "/c", Title = "C", Favorite = false, Version = 1 });
        await Push("new", full.Cursor, added, native: true);
        Assert.Equal("1:primary 2:attached 3:attached", await Listings(id));
        Assert.Equal(4, TestLib.FindManga(await Stored(), Merged, "/a").MergedMangaReferences.Count);

        await Push("old", 0, Legacy(OldEdit), full: true);
        await Push("late", 0, Native(1), full: true, native: true);
        Assert.Equal("1:primary 2:attached 3:attached", await Listings(id));

        await Push("new", full.Cursor, Native(3, originsRole: "detached"), native: true);
        Assert.Equal("1:primary 2:detached 3:detached", await Listings(id));
        var other = await Push("other", 0, new BackupMessage(), full: true, native: true);
        Assert.Equal(3, Manifest(other.Manga(1, "/a")!)["generation"]!.AsLong());
        Assert.True(other.HasManga(2, "/b") && other.HasManga(3, "/c"));
        Assert.Equal(0, await Merges());
        Assert.Null(Manifest(other.Manga(1, "/a")!)["title"]!["conflicts"]);
        Assert.Equal(0, await Count("merge_conflict"));
    }

    [Fact]
    public async Task ANewMainSourceFromANewPhoneTakesTheTitleWithIt()
    {
        var id = await OpenConverted();
        var full = await Push("new", 0, new BackupMessage(), full: true, native: true);
        var title = MergeConverter.Convert(MergeGraphBooks.FromText(Group)).Titles[0];
        title = title with { Owner = new(2, "/b"), Origins = [title.Origins[1] with { Role = OriginRole.Primary }, title.Origins[0] with { Role = OriginRole.Attached }] };
        var upload = new BackupMessage();
        upload.BackupManga.AddRange(MergeForms.NativeRecords(title, 2).Select(r => BackupManga.Parser.ParseFrom(r.Write())));
        await Push("new", full.Cursor, upload, native: true);

        var entry = Assert.Single(await _library!.Value.Store.GetLibraryAsync());
        Assert.Equal(("Group", 2L, true), (entry.Title, entry.Source, entry.IsMerged));
        Assert.Equal("1:attached 2:primary", await Listings(entry.MangaId));
        var other = await Push("other", 0, new BackupMessage(), full: true, native: true);
        Assert.Equal((2L, "Group"), (Manifest(other.Manga(2, "/b")!)["generation"]!.AsLong(), other.Manga(2, "/b")!.Title));
        Assert.Equal("A", other.Manga(1, "/a")!.Title);
        ProgressIs(await Stored(), 1, "/a", 4, false, 500, 60);
        Assert.Equal(0, await Merges());
        Assert.NotEqual(id, entry.MangaId);
    }

    [Fact]
    public async Task ATitleTakenApartByANewPhoneStaysApartWhenAnOldOneSyncs()
    {
        var id = await OpenConverted();
        var full = await Push("new", 0, new BackupMessage(), full: true, native: true);
        var title = MergeConverter.Convert(MergeGraphBooks.FromText(Group)).Titles[0];
        title = title with { Origins = [title.Origins[0]], Wrapper = null };
        var owner = Native(1).BackupManga.Single(m => m.Source == 1);
        var record = MergeGraphBooks.FromText(Group).Messages("backupManga").Single(m => m.Whole("source") == 1);
        owner = BackupManga.Parser.ParseFrom(record.Set("title", "Group").Set("favorite", true).Set("version", 9L).Set("memo", MergeForms.NativeMemo(title, 2, [])).Write());
        await Push("new", full.Cursor, new BackupMessage { BackupManga = { owner } }, native: true);
        Assert.Equal(0, await Count("merge_title"));
        await Push("old", 0, Legacy(OldEdit), full: true);
        var entry = Assert.Single(await _library!.Value.Store.GetLibraryAsync());
        Assert.Equal((id, false), (entry.MangaId, entry.IsMerged));
        var retired = TestLib.FindManga(await Stored(), Merged, "/a");
        Assert.False(Favourite(retired));
        Assert.Empty(retired.MergedMangaReferences);
    }

    [Fact]
    public async Task APairedOldPhoneRefusesAnEditOfAConvertedTitleAndANewOneTakesIt()
    {
        var id = await OpenConverted();
        var (db, store) = _library!.Value;
        var merges = new SqliteMergeEditor(db, store);
        var third = await store.UpsertFromSourceAsync(3, new Tsuzuki.Core.Sources.SManga("/c", "C"));
        var second = new Tsuzuki.Core.Library.MergedRef(2, "/b", false, 1);
        await Push("old", 0, new BackupMessage(), full: true);
        var rows = await Listings(id);
        foreach (var edit in new Func<Task>[]
        {
            () => merges.MergeAsync(id, third), () => merges.SetInfoSourceAsync(id, second), () => merges.ReorderAsync(id, [second]),
            () => merges.SetUpdatesAsync(id, second, false), () => merges.SetDownloadsAsync(id, second, true), () => merges.UnmergeAsync(id),
        })
            Assert.Contains("old-name", (await Assert.ThrowsAsync<InvalidOperationException>(edit)).Message);
        Assert.Equal(rows, await Listings(id));
        Assert.Equal(1, await Count("merge_title WHERE generation = 1"));

        await _hub.RemoveDeviceAsync("old");
        var phone = await Push("new", 0, new BackupMessage(), full: true, native: true);
        await merges.MergeAsync(id, third);
        var delta = await Push("new", phone.Cursor, new BackupMessage(), native: true);
        var title = Manifest(delta.Manga(1, "/a")!);
        Assert.Equal((2L, 3), (title["generation"]!.AsLong(), title["title"]!["origins"]!.AsList().Count));
        Assert.True(delta.HasManga(3, "/c"));

        await merges.RemoveAsync(id, second);
        delta = await Push("new", delta.Cursor, new BackupMessage(), native: true);
        Assert.Equal("detached", Manifest(delta.Manga(1, "/a")!)["title"]!["origins"]!.AsList().Single(o => o["key"]!["source"]!.AsLong() == 2)["role"]!.AsText());
        var again = await Push("new", delta.Cursor, Native(1), native: true);
        Assert.Equal("1:primary 2:detached 3:attached", await Listings(id));
        Assert.Equal(3, Manifest(again.Manga(1, "/a")!)["generation"]!.AsLong());

        await merges.UnmergeAsync(id);
        delta = await Push("new", again.Cursor, new BackupMessage(), native: true);
        title = Manifest(delta.Manga(1, "/a")!);
        Assert.Equal((4L, 1), (title["generation"]!.AsLong(), title["title"]!["origins"]!.AsList().Count));
        Assert.True(Favourite(delta.Manga(3, "/c")!));
        await Push("new", delta.Cursor, Native(3), native: true);
        await Push("older", 0, Legacy(OldEdit), full: true);
        Assert.Equal(["A", "C"], (await store.GetLibraryAsync()).Select(e => e.Title).Order());
        Assert.DoesNotContain(await store.GetLibraryAsync(), e => e.IsMerged);
    }

    [Fact]
    public async Task ATitleMergedAgainOnThePcReachesANewPhoneAfterItWasTakenApart()
    {
        var id = await OpenConverted();
        var (db, store) = _library!.Value;
        var merges = new SqliteMergeEditor(db, store);
        var phone = await Push("new", 0, new BackupMessage(), full: true, native: true);
        await merges.UnmergeAsync(id);
        var other = (await store.FindMangaIdAsync(2, "/b"))!.Value;
        await store.SetFavoriteAsync(other, false);
        await merges.MergeAsync(id, other);
        async Task Check()
        {
            var delta = await Push("new", phone.Cursor, new BackupMessage(), native: true);
            var title = Manifest(delta.Manga(1, "/a")!);
            Assert.Equal((3L, 2, 0), (title["generation"]!.AsLong(), title["title"]!["origins"]!.AsList().Count, delta.Parents));
        }
        await Check();
    }

    private async Task<(SqliteLibraryStore Store, SqliteMergeEditor Merges, long First, long Second)> OpenTwoTitles()
    {
        await OpenMergeStore("");
        var (db, store) = _library!.Value;
        var first = await store.UpsertFromSourceAsync(1, new Tsuzuki.Core.Sources.SManga("/a", "A"));
        var second = await store.UpsertFromSourceAsync(2, new Tsuzuki.Core.Sources.SManga("/b", "B"));
        foreach (var id in new[] { first, second }) await store.SetFavoriteAsync(id, true);
        return (store, new SqliteMergeEditor(db, store), first, second);
    }

    [Fact]
    public async Task ATitleMadeOnThePcReachesANewPhoneAndStaysWhenThePhoneComesWithItsOlderState()
    {
        var (store, merges, first, second) = await OpenTwoTitles();
        var phone = await Push("new", 0, new BackupMessage(), full: true, native: true);
        await merges.MergeAsync(first, second);
        var delta = await Push("new", phone.Cursor, new BackupMessage(), native: true);
        var title = Manifest(delta.Manga(1, "/a")!);
        Assert.Equal((1L, 2, 0), (title["generation"]!.AsLong(), title["title"]!["origins"]!.AsList().Count, delta.Parents));

        var before = new BackupMessage { BackupManga = { phone.Manga(1, "/a")!, phone.Manga(2, "/b")! } };
        await Push("late", 0, before, full: true, native: true);
        Assert.Equal((first, true), Assert.Single((await store.GetLibraryAsync()).Select(e => (e.MangaId, e.IsMerged))));

        await merges.UnmergeAsync(first);
        delta = await Push("new", delta.Cursor, new BackupMessage(), native: true);
        title = Manifest(delta.Manga(1, "/a")!);
        Assert.Equal((2L, 1, 0), (title["generation"]!.AsLong(), title["title"]!["origins"]!.AsList().Count, delta.Parents));
        Assert.True(Favourite(delta.Manga(1, "/a")!) && Favourite(delta.Manga(2, "/b")!));
        Assert.Equal(0, await Merges());
    }

    [Fact]
    public async Task APhoneKnownToBeOlderHoldsAMergeBackUntilItIsUpdated()
    {
        var (store, merges, first, second) = await OpenTwoTitles();
        await Push("old", 0, new BackupMessage(), full: true);
        var error = await Assert.ThrowsAsync<InvalidOperationException>(() => merges.MergeAsync(first, second));
        Assert.Equal("old-name still has an older Tsuzuki that can't follow this change. Update it and sync once, or remove it under Devices.", error.Message);
        Assert.Equal(0, await Merges() + await Count("merge_title") + await Count("merge_origin"));
        Assert.Equal(2, (await store.GetLibraryAsync()).Count);
        await Push("old", 0, new BackupMessage(), full: true, native: true);
        Assert.Equal(first, await merges.MergeAsync(first, second));
    }

    [Fact]
    public async Task APhoneThatNeverSyncedWithThisVersionDoesNotHoldAMergeBack()
    {
        var (store, merges, first, second) = await OpenTwoTitles();
        await _library!.Value.Db.WriteAsync(db => { new ItemStore(_library!.Value.Db).UpsertDevice(db, "old", "old-name", 0, 2, 1); return 0; });
        Assert.Equal(first, await merges.MergeAsync(first, second));
        await merges.UnmergeAsync(first);
        Assert.Equal(2, (await store.GetLibraryAsync()).Count);
        Assert.Equal(first, await merges.MergeAsync(first, second));

        var answer = await Push("old", 0, new BackupMessage(), full: true);
        var parent = answer.Manga(Merged, "/a")!;
        Assert.Equal((1, true, 3), (answer.Parents, Favourite(parent), parent.MergedMangaReferences.Count));
        Assert.Contains("old-name", (await Assert.ThrowsAsync<InvalidOperationException>(() => merges.UnmergeAsync(first))).Message);
    }
}
