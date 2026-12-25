using Tsuzuki.Core.Proto;
using Tsuzuki.Core.Storage;
using Tsuzuki.Core.Sync;
using Xunit;
using BackupMessage = Tsuzuki.Core.Proto.Backup;

namespace Tsuzuki.Core.Tests;

/// <summary>What the hub keeps when the PC and a phone both read before they met again.</summary>
public class ReadApartTests : IDisposable
{
    private const long Source = 2499283573021220255;
    private const string Url = "/manga/abc";

    private readonly (LibraryDatabase Db, SqliteLibraryStore Store) _library = TestLib.NewLibrary();
    private readonly SyncEngine _engine;
    private long _cursor;

    public ReadApartTests() => _engine = new SyncEngine(_library.Db, _library.Store);

    public void Dispose() => _library.Db.Dispose();

    private static BackupManga Title(int version, params BackupChapter[] chapters) =>
        TestLib.Manga(Source, Url, "One", version, 1000, chapters);

    private static BackupChapter Chapter(int number, int page = 0, bool read = false, int version = 1, long modified = 100) =>
        TestLib.Chapter($"/chapter/{number}", number: number, page: page, read: read, version: version, modified: modified);

    private async Task<BackupMessage> Sync(BackupManga title, bool full = false, long? since = null, string device = "phone")
    {
        var result = await _engine.Merge(device, "Phone", TestLib.Backup(title), _cursor, full, [], null, chapterDelta: true, changedSince: since);
        _cursor = result.Cursor;
        return TestLib.BackupOf(result);
    }

    private Task Meet() => Sync(Title(1, Chapter(1), Chapter(2)), full: true);

    private async Task ReadOnPc(int number, int page, bool read = false)
    {
        var id = await _library.Db.ReadAsync(db => db.Scalar<long>("SELECT id FROM chapter WHERE url = $u", ("$u", $"/chapter/{number}")));
        await _library.Store.SetChapterProgressAsync(id, page, read);
    }

    private Task<(long Page, bool Read, bool Bookmark, long LastReadAt)> OnPc(int number) => _library.Db.ReadAsync(db =>
    {
        var row = db.Query("SELECT last_page_read, read, bookmark, last_read_at FROM chapter WHERE url = $u", ("$u", $"/chapter/{number}")).Single();
        return (row.Long("last_page_read"), row.Bool("read"), row.Bool("bookmark"), row.Long("last_read_at"));
    });

    private static BackupChapter Answer(BackupMessage response, int number) =>
        TestLib.FindManga(response, Source, Url).Chapters.Single(c => c.Url == $"/chapter/{number}");

    [Theory]
    [InlineData(8, 9, 21)]
    [InlineData(21, 2, 8)]
    public async Task TheFurtherPageWinsHoweverManyEditsLedToTheOther(int phonePage, int phoneVersion, int pcPage)
    {
        await Meet();
        await ReadOnPc(1, pcPage);
        await ReadOnPc(1, pcPage);
        await ReadOnPc(1, pcPage);

        var answer = await Sync(Title(phoneVersion, Chapter(1, phonePage, version: phoneVersion, modified: 5000)));

        Assert.Equal(21, (await OnPc(1)).Page);
        Assert.Equal(21, Answer(answer, 1).LastPageRead);
        Assert.True(Answer(answer, 1).Version >= phoneVersion, "the phone ignores what looks older than its own");
    }

    [Fact]
    public async Task FinishedBeatsAHigherPageThatIsNotTheEnd()
    {
        await Meet();
        await ReadOnPc(1, 18, read: true);

        var answer = await Sync(Title(30, Chapter(1, 40, version: 30, modified: 5000)));

        Assert.True((await OnPc(1)).Read);
        Assert.True(Answer(answer, 1).Read);
    }

    [Fact]
    public async Task ABookmarkSetWhileTheOtherSideReadOnIsKept()
    {
        await Meet();
        await ReadOnPc(1, 21);
        var marked = Chapter(1, version: 9, modified: 5000);
        marked.Bookmark = true;

        await Sync(Title(9, marked));

        var kept = await OnPc(1);
        Assert.Equal((21, true), (kept.Page, kept.Bookmark));
    }

    [Fact]
    public async Task GoingBackAfterTheOtherSideWasSeenIsNoConflict()
    {
        await Meet();
        await ReadOnPc(1, 21);
        await Sync(Title(1));

        await Sync(Title(9, Chapter(1, 3, version: 9, modified: 5000)));

        Assert.Equal(3, (await OnPc(1)).Page);
    }

    [Fact]
    public async Task AFullUploadCountsOnlyWhatThePhoneSaysItChanged()
    {
        await Meet();
        await Sync(Title(2, Chapter(1, 22, read: true, version: 2, modified: 200), Chapter(2, version: 1)));
        var id = await _library.Db.ReadAsync(db => db.Scalar<long>("SELECT id FROM chapter WHERE url = '/chapter/1'"));
        await _library.Store.SetChaptersReadAsync([id], false);
        await ReadOnPc(2, 21);

        var answer = await Sync(Title(9,
            Chapter(1, 22, read: true, version: 2, modified: 200),
            Chapter(2, 8, version: 9, modified: 5000)), full: true, since: 4000);

        Assert.False((await OnPc(1)).Read, "marked as unread on the PC, untouched on the phone");
        Assert.Equal(21, (await OnPc(2)).Page);
        Assert.Equal(21, Answer(answer, 2).LastPageRead);
    }

    [Theory]
    [InlineData(1)]
    [InlineData(40)]
    public async Task BothReadingHistoriesSurvive(int phoneVersion)
    {
        await Meet();
        await ReadOnPc(1, 5);
        await ReadOnPc(1, 6);
        var title = Title(phoneVersion, Chapter(2, 9, version: 9, modified: 5000));
        title.History.Add(new BackupHistory { Url = "/chapter/2", LastRead = 1_700_000_000_000 });

        var answer = await Sync(title);

        Assert.Equal(1_700_000_000_000, (await OnPc(2)).LastReadAt);
        Assert.Equal(["/chapter/1", "/chapter/2"], TestLib.FindManga(answer, Source, Url).History.Select(h => h.Url).Order());
    }

    [Fact]
    public async Task AnAnswerThatGotLostIsGivenAgain()
    {
        await Meet();
        await ReadOnPc(1, 21);
        var before = _cursor;
        var upload = Title(9, Chapter(1, 8, version: 9, modified: 5000));
        await Sync(upload);

        _cursor = before;
        var again = await Sync(upload);

        Assert.Equal(21, Answer(again, 1).LastPageRead);
        Assert.Equal(21, (await OnPc(1)).Page);
    }

    [Fact]
    public async Task ATitleMovedToAnotherCategoryNamesItToACappedPhone()
    {
        await Meet();
        await Sync(Title(1));
        var weekend = await _library.Store.CreateCategoryAsync("Weekend");
        await Sync(Title(1));
        var id = await _library.Db.ReadAsync(db => db.Scalar<long>("SELECT id FROM manga"));
        await _library.Store.SetMangaCategoriesAsync(id, [weekend.Uid]);

        var answer = await Sync(Title(1));

        var order = Assert.Single(TestLib.FindManga(answer, Source, Url).Categories);
        Assert.Equal("Weekend", answer.BackupCategories.Single(c => c.Order == order).Name);
    }
}
