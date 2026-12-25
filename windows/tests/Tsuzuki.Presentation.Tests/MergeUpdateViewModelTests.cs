using Google.Protobuf;
using Tsuzuki.Core.Backup;
using Tsuzuki.Core.Library;
using Tsuzuki.Core.Proto;
using Tsuzuki.Core.Sources;
using Tsuzuki.Core.Storage;
using Xunit;

namespace Tsuzuki.Presentation.Tests;

public sealed class MergeUpdateViewModelTests : IDisposable
{
    private readonly DirectoryInfo folder = Directory.CreateTempSubdirectory("tsuzuki-merge-update");
    private readonly LibraryDatabase db;
    private readonly SqliteLibraryStore store;
    private bool downloads;
    private string backups;

    public MergeUpdateViewModelTests()
    {
        backups = Path.Combine(folder.FullName, "backups");
        db = new LibraryDatabase(Path.Combine(folder.FullName, "library.db"));
        db.Initialise();
        store = new SqliteLibraryStore(db, _ => true);
    }

    public void Dispose()
    {
        db.Dispose();
        Microsoft.Data.Sqlite.SqliteConnection.ClearAllPools();
        folder.Delete(true);
    }

    private string Settings => Path.Combine(folder.FullName, "settings.json");

    private MergeUpdateViewModel Started(Func<long, long, Task>? move = null) =>
        new(new MergeUpdate(db, new MergeStore(db, store), new BackupService(db, store), new LocalFolderTarget(backups), () => downloads),
            store, AppSettings.Load(Settings), move ?? ((_, _) => Task.CompletedTask));

    private async Task<long> Title(long source, string url, bool favourite)
    {
        var id = await store.UpsertFromSourceAsync(source, new SManga(url, "Title " + url));
        await store.SyncChaptersFromSourceAsync(id, [new SChapter(url + "/1", "One") { ChapterNumber = 1 }]);
        if (favourite) await store.SetFavoriteAsync(id, true);
        return id;
    }

    private async Task Merge(int count, string prefix = "/m")
    {
        var old = new Tsuzuki.Core.Proto.Backup();
        for (var i = 0; i < count; i++)
        {
            var url = prefix + i;
            await Title(11, url, true);
            await Title(22, url, false);
            var parent = new BackupManga { Source = 6969, Url = url, Title = "Title " + url, Favorite = true };
            foreach (var (source, priority) in new[] { (6969L, -1), (11L, 0), (22L, 0) })
                parent.MergedMangaReferences.Add(new BackupMergedMangaReference
                {
                    MangaSourceId = source, MangaUrl = url, MergeUrl = url, ChapterPriority = priority,
                    IsInfoManga = source == 11, GetChapterUpdates = source != 6969, DownloadChapters = source != 6969,
                });
            old.BackupManga.Add(parent);
        }
        await new BackupService(db, store).RestoreAsync(new MemoryStream(old.ToByteArray()));
    }

    [Fact]
    public async Task Without_old_merged_titles_it_never_asks()
    {
        Assert.False(await Started().ShouldAskAsync());
        await Title(11, "/plain", true);
        Assert.False(await Started().ShouldAskAsync());
        Assert.Null(await Started().RowAsync());
        await Merge(1);
        Assert.False(await Started().ShouldAskAsync());
        Assert.Equal("1 title", await Started().RowAsync());
    }

    [Fact]
    public async Task A_library_that_arrives_after_an_empty_first_start_is_asked_about()
    {
        Assert.False(await Started().ShouldAskAsync());
        await Merge(1);
        Assert.True(await Started().ShouldAskAsync());
    }

    [Fact]
    public async Task Not_now_is_remembered_and_the_row_stays()
    {
        await Merge(2);
        var first = Started();
        Assert.True(await first.ShouldAskAsync());
        first.Decline();
        Assert.False(await Started().ShouldAskAsync());
        Assert.Equal("2 titles", await Started().RowAsync());
        Assert.Equal("2 merged titles updated", (await Started().RunAsync()).Notice!.Title);
        Assert.Null(await Started().RowAsync());
        Assert.False(await Started().ShouldAskAsync());
    }

    [Fact]
    public async Task A_run_that_was_cut_off_is_asked_about_again_even_after_not_now()
    {
        await Merge(3);
        Started().Decline();
        var moved = 0;
        var (notice, error) = await Started((_, _) => ++moved == 2 ? throw new IOException("cut off") : Task.CompletedTask).RunAsync();
        Assert.True(notice!.Failed);
        Assert.IsType<IOException>(error);
        Assert.True(await Started().ShouldAskAsync());
        await Started().RunAsync();
        Assert.False(await Started().ShouldAskAsync());
    }

    [Theory]
    [InlineData(true)]
    [InlineData(false)]
    public async Task Refused_for_downloads_or_a_backup_nothing_changes_and_the_answer_stays(bool queued)
    {
        await Merge(2);
        downloads = queued;
        if (!queued) File.WriteAllText(backups, "in the way");
        Assert.True((await Started().RunAsync()).Notice!.Failed);
        Assert.True(await Started().ShouldAskAsync());
        Started().Decline();
        Assert.True((await Started().RunAsync()).Notice!.Failed);
        Assert.False(await Started().ShouldAskAsync());
        Assert.Equal("2 titles", await Started().RowAsync());
    }

    [Fact]
    public async Task While_it_runs_the_row_counts_and_a_second_answer_does_nothing()
    {
        await Merge(3);
        var reached = new TaskCompletionSource();
        var go = new TaskCompletionSource();
        var moved = 0;
        var view = Started(async (_, _) =>
        {
            if (++moved == 2)
            {
                reached.SetResult();
                await go.Task;
            }
        });
        var run = view.RunAsync();
        await reached.Task.WaitAsync(TimeSpan.FromSeconds(20));
        Assert.True(view.Running);
        Assert.Equal("1 of 3", await view.RowAsync());
        Assert.False(await view.ShouldAskAsync());
        Assert.Null((await view.RunAsync()).Notice);
        view.Decline();
        go.SetResult();
        Assert.Equal("3 merged titles updated", (await run).Notice!.Title);
        Assert.False(view.Running);
    }

    [Theory]
    [InlineData(1, 0, "1 merged title updated")]
    [InlineData(93, 0, "93 merged titles updated")]
    [InlineData(90, 3, "90 updated. 3 stay as they were.")]
    [InlineData(90, 1, "90 updated. 1 stays as it was.")]
    public void The_notice_counts_what_was_updated_and_what_stayed(int updated, int kept, string shown) =>
        Assert.Equal(shown, MergeUpdateViewModel.NoticeFor(new(MergeUpdateOutcome.Done, updated, kept))!.Title);
}
