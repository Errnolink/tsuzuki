using Tsuzuki.Core.Proto;
using Tsuzuki.Core.Storage;
using Tsuzuki.Core.Sync;
using Tsuzuki.Core.Tracking;
using Xunit;
using BackupMessage = Tsuzuki.Core.Proto.Backup;

namespace Tsuzuki.Core.Tests;

/// <summary>Which tracker links are left when the PC and a phone both changed a title before they met again.</summary>
public sealed class TrackerMergeTests : IDisposable
{
    private const long Source = 2499283573021220255;
    private const string Url = "/manga/abc";
    private const int Behind = 2;
    private const int Ahead = 40;

    private readonly (LibraryDatabase Db, SqliteLibraryStore Store) _library = TestLib.NewLibrary();
    private readonly SyncEngine _engine;
    private readonly TrackService _tracking;
    private long _cursor;

    public TrackerMergeTests()
    {
        _engine = new SyncEngine(_library.Db, _library.Store);
        _tracking = new TrackService(_library.Db, _library.Store, []);
    }

    public void Dispose() => _library.Db.Dispose();

    private static BackupTracking Link(int tracker, long remote, float chapter = 0) =>
        new() { SyncId = tracker, MediaId = remote, Title = "One", LastChapterRead = chapter };

    private static BackupManga Title(int version, params BackupTracking[] links)
    {
        var manga = TestLib.Manga(Source, Url, "One", version, version == 1 ? 1000 : 5000,
            TestLib.Chapter("/chapter/1", number: 1, version: 1, modified: 100));
        manga.Tracking.AddRange(links);
        return manga;
    }

    private async Task<BackupMessage> Sync(BackupManga title, bool full = false)
    {
        var result = await _engine.Merge("phone", "Phone", TestLib.Backup(title), _cursor, full, [], null, chapterDelta: true);
        _cursor = result.Cursor;
        return TestLib.BackupOf(result);
    }

    private async Task<long> Id() => (await _library.Store.FindMangaIdAsync(Source, Url))!.Value;

    private async Task LinkOnPc(int tracker, long remote, float chapter = 0) =>
        await _tracking.BindAsync(await Id(), new Site(tracker, chapter), new TrackSearchResult(remote, "One", null, null, 0, null), 0, TestContext.Current.CancellationToken);

    private async Task UnlinkOnPc(int tracker) => await _tracking.UnbindAsync(await Id(), tracker, TestContext.Current.CancellationToken);

    private async Task ReadOnPc() => await _library.Store.EditTrackingAsync(await Id(), _ => true, TestContext.Current.CancellationToken);

    private async Task<string[]> OnPc() => Names(await _library.Store.GetTrackingAsync(await Id(), TestContext.Current.CancellationToken));

    private static string[] InAnswer(BackupMessage answer) => Names(TestLib.FindManga(answer, Source, Url).Tracking);

    private static string[] Names(IEnumerable<BackupTracking> links) =>
        links.Select(t => $"{t.SyncId}:{t.MediaId}@{t.LastChapterRead}").Order().ToArray();

    [Theory]
    [InlineData(Behind)]
    [InlineData(Ahead)]
    public async Task NewLinksFromBothSidesAreKept(int phoneVersion)
    {
        await Sync(Title(1), full: true);
        await LinkOnPc(TrackerIds.AniList, 104, 7);

        var answer = await Sync(Title(phoneVersion, Link(TrackerIds.Kitsu, 55, 12)));

        string[] both = ["2:104@7", "3:55@12"];
        Assert.Equal(both, await OnPc());
        Assert.Equal(both, InAnswer(answer));
    }

    [Theory]
    [InlineData(Behind)]
    [InlineData(Ahead)]
    public async Task ALinkTakenOffOnThePcStaysOffWhileOthersAreKept(int phoneVersion)
    {
        await Sync(Title(1, Link(TrackerIds.AniList, 104, 7)), full: true);
        await UnlinkOnPc(TrackerIds.AniList);

        await Sync(Title(phoneVersion, Link(TrackerIds.AniList, 104, 8), Link(TrackerIds.Kitsu, 55, 12)));

        Assert.Equal(["3:55@12"], await OnPc());
    }

    [Fact]
    public async Task ALinkTakenOffOnThePcStaysOffWhenThePhoneReadsOnLater()
    {
        await Sync(Title(1, Link(TrackerIds.AniList, 104, 7)), full: true);
        await UnlinkOnPc(TrackerIds.AniList);
        await Sync(Title(1, Link(TrackerIds.AniList, 104, 7)));

        await Sync(Title(Ahead, Link(TrackerIds.AniList, 104, 8)));
        await Sync(Title(Ahead, Link(TrackerIds.AniList, 104, 8)), full: true);

        Assert.Empty(await OnPc());
    }

    [Fact]
    public async Task ALinkTakenOffOnThePcMakesNoChangeInEveryFullSync()
    {
        await Sync(Title(1, Link(TrackerIds.AniList, 104, 7)), full: true);
        await UnlinkOnPc(TrackerIds.AniList);
        await Sync(Title(Ahead, Link(TrackerIds.AniList, 104, 8)));
        var before = _cursor;

        await Sync(Title(Ahead, Link(TrackerIds.AniList, 104, 8)), full: true);

        Assert.Equal(before, _cursor);
    }

    [Theory]
    [InlineData(Behind)]
    [InlineData(Ahead)]
    public async Task AnotherEntryPickedOnThePhoneReplacesTheOneTakenOffOnThePc(int phoneVersion)
    {
        await Sync(Title(1, Link(TrackerIds.AniList, 104, 7)), full: true);
        await UnlinkOnPc(TrackerIds.AniList);

        await Sync(Title(phoneVersion, Link(TrackerIds.AniList, 900, 9)));

        Assert.Equal(["2:900@9"], await OnPc());
    }

    [Theory]
    [InlineData(Behind)]
    [InlineData(Ahead)]
    public async Task AnotherEntryPickedOnThePcIsNotUndoneByThePhone(int phoneVersion)
    {
        await Sync(Title(1, Link(TrackerIds.AniList, 104, 7)), full: true);
        await LinkOnPc(TrackerIds.AniList, 900, 9);

        var answer = await Sync(Title(phoneVersion, Link(TrackerIds.AniList, 104, 8)));

        Assert.Equal(["2:900@9"], await OnPc());
        Assert.Equal(["2:900@9"], InAnswer(answer));
    }

    [Fact]
    public async Task ARemovalNotedWithoutItsEntryKeepsTheTrackerOff()
    {
        await Sync(Title(1), full: true);
        await UnlinkOnPc(TrackerIds.AniList);

        await Sync(Title(Ahead, Link(TrackerIds.AniList, 104, 8), Link(TrackerIds.Kitsu, 55, 12)));

        Assert.Equal(["3:55@12"], await OnPc());
    }

    [Fact]
    public async Task ALinkMadeAgainOnThePcIsSharedAgain()
    {
        await Sync(Title(1, Link(TrackerIds.AniList, 104, 7)), full: true);
        await UnlinkOnPc(TrackerIds.AniList);
        await LinkOnPc(TrackerIds.AniList, 104, 7);

        await Sync(Title(Ahead, Link(TrackerIds.AniList, 104, 11)));

        Assert.Equal(["2:104@11"], await OnPc());
    }

    [Theory]
    [InlineData(Behind)]
    [InlineData(Ahead)]
    public async Task ATrackerHasOneEntryPerTitle(int phoneVersion)
    {
        await Sync(Title(1), full: true);
        await LinkOnPc(TrackerIds.AniList, 104, 7);

        await Sync(Title(phoneVersion, Link(TrackerIds.AniList, 900, 9)));

        Assert.Single(await OnPc());
    }

    [Fact]
    public async Task ALinkThatIsMissingOnThePhoneIsKeptWhenThePcChangedTheTitleToo()
    {
        await Sync(Title(1, Link(TrackerIds.AniList, 104, 7)), full: true);
        await ReadOnPc();

        await Sync(Title(Ahead));

        Assert.Equal(["2:104@7"], await OnPc());
    }

    [Fact]
    public async Task ALinkTakenOffOnThePhoneGoesWhenThePcChangedNothing()
    {
        await Sync(Title(1, Link(TrackerIds.AniList, 104, 7)), full: true);

        await Sync(Title(Ahead));

        Assert.Empty(await OnPc());
    }

    [Fact]
    public async Task ABackupBringsBackALinkThatWasTakenOffAndItStays()
    {
        await Sync(Title(1, Link(TrackerIds.AniList, 104, 7)), full: true);
        await UnlinkOnPc(TrackerIds.AniList);
        await _engine.Restore(TestLib.Backup(Title(Ahead, Link(TrackerIds.AniList, 104, 7))));

        await Sync(Title(Ahead + 1, Link(TrackerIds.AniList, 104, 8)));

        Assert.Equal(["2:104@8"], await OnPc());
    }

    private sealed class Site(int id, float progress) : ITracker
    {
        public int Id => id;
        public string Name => TrackerIds.Name(id);
        public bool SignedIn => false;
        public IReadOnlyList<TrackStatus> Statuses { get; } = [new(0, "Reading")];
        public int ReadingStatus => 0;
        public int CompletedStatus => 2;
        public int PlanStatus => 1;
        public int MaxScore => 10;
        public void Logout() => throw new NotSupportedException();
        public Task<IReadOnlyList<TrackSearchResult>> SearchAsync(string query, CancellationToken ct = default) => throw new NotSupportedException();
        public Task<BackupTracking> BindAsync(TrackSearchResult result, CancellationToken ct = default) => Task.FromResult(Link(id, result.RemoteId, progress));
        public Task<BackupTracking?> RefreshAsync(BackupTracking track, CancellationToken ct = default) => throw new NotSupportedException();
        public Task UpdateAsync(BackupTracking track, CancellationToken ct = default) => throw new NotSupportedException();
    }
}
