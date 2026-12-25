using Google.Protobuf;
using Tsuzuki.Core.Backup;
using Tsuzuki.Core.Library;
using Tsuzuki.Core.Proto;
using Tsuzuki.Core.Sources;
using Tsuzuki.Core.Storage;
using Xunit;

namespace Tsuzuki.Core.Tests;

public sealed class MergeUpdateTests : IDisposable
{
    private readonly MergeStoreRig rig = new();
    private bool downloads;

    public void Dispose() => rig.Dispose();

    private string Folder => Path.Combine(rig.Folder, "backups");

    private static Task Stay(long from, long to) => Task.CompletedTask;

    private MergeUpdate Update(IBackupService? backups = null, MergeStoreRig? on = null) =>
        new((on ?? rig).Db, (on ?? rig).Merges, backups ?? (on ?? rig).Backups, new LocalFolderTarget(Folder), () => downloads);

    private static async Task Fill(MergeStoreRig rig, int merges, bool doubtful = false, bool gone = false)
    {
        var backup = new Proto.Backup();
        backup.BackupManga.Add(TestLib.Manga(1001, "/plain", "Plain", version: 1, modified: 100));
        void Add(string url, string title, bool twoInfos, bool kept)
        {
            foreach (var source in new long[] { 1001, 2002 })
            {
                var part = TestLib.Manga(source, url, title + " at " + source, version: 1, modified: 100);
                part.Favorite = false;
                part.Chapters.Add(TestLib.Chapter("/1", "Ch. 1", 1, read: source == 1001, page: 3, version: 1, modified: 100));
                backup.BackupManga.Add(part);
            }
            var parent = TestLib.Manga(6969, url, title, version: 1, modified: 100);
            parent.Favorite = kept;
            parent.MergedMangaReferences.Add(new BackupMergedMangaReference { MangaSourceId = 6969, MangaUrl = url, MergeUrl = url, ChapterPriority = -1 });
            parent.MergedMangaReferences.Add(new BackupMergedMangaReference { MangaSourceId = 1001, MangaUrl = url, MergeUrl = url, IsInfoManga = true });
            parent.MergedMangaReferences.Add(new BackupMergedMangaReference { MangaSourceId = 2002, MangaUrl = url, MergeUrl = url, IsInfoManga = twoInfos, ChapterPriority = 1 });
            backup.BackupManga.Add(parent);
        }
        for (var i = 0; i < merges; i++) Add("/t/" + i, "Title " + i, false, true);
        if (doubtful) Add("/t/doubt", "Doubtful", true, true);
        if (gone) Add("/t/gone", "Gone", false, false);
        await rig.Backups.RestoreAsync(new MemoryStream(backup.ToByteArray()));
    }

    [Fact]
    public async Task All_old_titles_are_updated_and_those_that_can_not_be_are_counted()
    {
        await Fill(rig, 4, doubtful: true, gone: true);
        var update = Update();
        var seen = new List<MergeUpdateProgress?>();
        update.Changed += () => seen.Add(update.Progress);
        Assert.Equal(5, await update.LeftAsync());

        var result = await update.RunAsync(Stay);

        Assert.Equal(new MergeUpdateResult(MergeUpdateOutcome.Done, 4, 1), result);
        Assert.Equal([.. Enumerable.Range(0, 6).Select(done => new MergeUpdateProgress(done, 5)), null], seen);
        Assert.Equal(1, await update.LeftAsync());
        Assert.Equal(6, (await rig.Store.GetLibraryAsync()).Count);
        await rig.CheckSound();
        Assert.Equal(new MergeUpdateResult(MergeUpdateOutcome.Done, 0, 1), await update.RunAsync(Stay));
    }

    [Fact]
    public async Task The_backup_it_makes_is_whole_and_no_clean_up_deletes_it()
    {
        await Fill(rig, 2);
        await Update().RunAsync(Stay);
        var file = Assert.Single(Directory.GetFiles(Folder));
        var target = new LocalFolderTarget(Folder);
        await rig.Backups.CreateAsync(target);
        await target.PruneAsync(0);
        Assert.Equal(file, Assert.Single(Directory.GetFiles(Folder)));
        using var fresh = new MergeStoreRig();
        await using (var stream = File.OpenRead(file)) await fresh.Backups.RestoreAsync(stream);
        Assert.Equal(2, (await fresh.Merges.OldTitlesAsync()).Count);
        Assert.Equal(["Plain", "Title 0", "Title 1"], (await fresh.Store.GetLibraryAsync()).Select(e => e.Title));
    }

    [Theory]
    [InlineData(null)]
    [InlineData("/plain")]
    [InlineData("/t/1")]
    [InlineData("damaged")]
    public async Task Without_a_whole_backup_nothing_is_changed(string? lacks)
    {
        await Fill(rig, 2);
        var rows = await rig.Rows();
        var update = Update(new Faulty(rig.Backups, lacks));
        Assert.Equal(MergeUpdateOutcome.NoBackup, (await update.RunAsync(Stay)).Outcome);
        Assert.Equal(rows, await rig.Rows());
        Assert.Equal(2, await update.LeftAsync());
        Assert.Null(update.Progress);
        Assert.Empty(Directory.Exists(Folder) ? Directory.GetFiles(Folder) : []);
        Assert.Equal(2, (await Update().RunAsync(Stay)).Updated);
    }

    [Fact]
    public async Task Queued_downloads_go_first()
    {
        await Fill(rig, 2);
        downloads = true;
        var update = Update();
        Assert.Equal(MergeUpdateOutcome.DownloadsQueued, (await update.RunAsync(Stay)).Outcome);
        Assert.False(Directory.Exists(Folder));
        downloads = false;
        Assert.Equal(2, (await update.RunAsync(Stay)).Updated);
    }

    [Fact]
    public async Task It_waits_for_a_busy_library_before_the_backup_and_between_two_titles()
    {
        await Fill(rig, 3);
        var update = Update();
        var first = rig.Db.Activity.Enter();
        IDisposable? second = null;
        var between = new TaskCompletionSource();
        var run = update.RunAsync((_, _) =>
        {
            if (second is null)
            {
                second = rig.Db.Activity.Enter();
                between.SetResult();
            }
            return Task.CompletedTask;
        });
        await Task.Delay(200);
        Assert.False(Directory.Exists(Folder));
        first.Dispose();
        await between.Task.WaitAsync(TimeSpan.FromSeconds(20));
        await Task.Delay(200);
        Assert.Equal((1, 3), (update.Progress!.Done, update.Progress.Total));
        Assert.Equal(2, await update.LeftAsync());
        second!.Dispose();
        Assert.Equal(3, (await run).Updated);
    }

    [Fact]
    public async Task Asked_twice_it_runs_once_and_a_stopped_run_goes_on_when_asked_again()
    {
        await Fill(rig, 4);
        var update = Update();
        var reached = new TaskCompletionSource();
        var go = new TaskCompletionSource();
        var run = update.RunAsync(async (_, _) =>
        {
            reached.TrySetResult();
            await go.Task;
        });
        await reached.Task.WaitAsync(TimeSpan.FromSeconds(20));
        Assert.Equal(MergeUpdateOutcome.AlreadyRunning, (await update.RunAsync(Stay)).Outcome);
        var stopping = update.StopAsync();
        go.SetResult();
        await stopping;
        Assert.Equal(new MergeUpdateResult(MergeUpdateOutcome.Stopped, 1), await run);
        Assert.Equal(3, await update.LeftAsync());
        Assert.Equal(3, (await update.RunAsync(Stay)).Updated);
    }

    [Fact]
    public async Task A_run_that_breaks_off_says_how_far_it_came()
    {
        await Fill(rig, 3);
        var moved = 0;
        var result = await Update().RunAsync((_, _) => ++moved == 2 ? throw new IOException("crash") : Task.CompletedTask);
        Assert.Equal(MergeUpdateOutcome.Unfinished, result.Outcome);
        Assert.IsType<IOException>(result.Error);
        Assert.Equal(1, await Update().LeftAsync());
        Assert.Equal(1, (await Update().RunAsync(Stay)).Updated);
    }

    [Fact]
    public async Task A_restore_and_a_library_check_keep_the_library_busy()
    {
        var opened = new TaskCompletionSource();
        var go = new TaskCompletionSource();
        var restore = rig.Backups.RestoreAsync(new Slow(opened, go));
        await opened.Task;
        Assert.True(rig.Db.Activity.Busy);
        var idle = rig.Db.Activity.WhenIdleAsync();
        Assert.False(idle.IsCompleted);
        go.SetResult();
        await restore;
        await idle.WaitAsync(TimeSpan.FromSeconds(20));

        var asked = new TaskCompletionSource();
        var answer = new TaskCompletionSource();
        await rig.Store.SetFavoriteAsync(await rig.Store.UpsertFromSourceAsync(11, new SManga("/t", "Alpha")), true);
        var check = new LibraryRefresher(rig.Store, new SourceRegistry([new Held(asked, answer)], _ => null), rig.Db.Activity).RefreshLibraryAsync();
        await asked.Task.WaitAsync(TimeSpan.FromSeconds(20));
        Assert.True(rig.Db.Activity.Busy);
        answer.SetResult();
        await check;
        Assert.False(rig.Db.Activity.Busy);
    }

    [Fact]
    public async Task Whoever_shows_a_title_hears_of_it_and_a_long_run_does_not_call_for_every_title()
    {
        await Fill(rig, 12);
        var before = await rig.Merges.OldTitlesAsync();
        var told = new List<IReadOnlyList<long>>();
        rig.Store.Changed += (_, e) => { lock (told) told.Add(e.MangaIds); };
        await Update().RunAsync(Stay);
        var shown = (await rig.Store.GetLibraryAsync()).Where(e => e.IsMerged).Select(e => e.MangaId);
        Assert.Empty(before.Concat(shown).Except(told.SelectMany(ids => ids)));
        Assert.True(told.Count < 12);
    }

    [Fact]
    public async Task Switched_off_there_is_nothing_to_update()
    {
        using var off = new MergeStoreRig(on: false);
        await Fill(off, 2);
        var rows = await off.Rows();
        var update = Update(on: off);
        Assert.Equal(0, await update.LeftAsync());
        Assert.Equal(new MergeUpdateResult(MergeUpdateOutcome.Done), await update.RunAsync(Stay));
        Assert.Equal(rows, await off.Rows());
        Assert.False(Directory.Exists(Folder));
    }

    [Fact]
    public async Task A_title_taken_apart_again_is_not_an_old_merged_title()
    {
        await Fill(rig, 1);
        await new SqliteMergeEditor(rig.Db, rig.Store).UnmergeAsync(Assert.Single(await rig.Merges.OldTitlesAsync()));
        Assert.Equal(0, await Update().LeftAsync());
    }

    private sealed class Faulty(IBackupService real, string? lacks) : IBackupService
    {
        public Task<IReadOnlyList<IBackupTarget>> DiscoverTargetsAsync() => real.DiscoverTargetsAsync();
        public Task<RestoreResult> RestoreAsync(Stream tachibk, CancellationToken ct = default) => real.RestoreAsync(tachibk, ct);

        public async Task<BackupResult> CreateAsync(IBackupTarget target, CancellationToken ct = default)
        {
            if (lacks is null) throw new UnauthorizedAccessException("The folder is read-only.");
            var made = await real.CreateAsync(target, ct);
            byte[] bytes;
            await using (var zip = new System.IO.Compression.GZipStream(File.OpenRead(made.Location), System.IO.Compression.CompressionMode.Decompress))
            {
                var backup = Proto.Backup.Parser.ParseFrom(zip);
                var manga = backup.BackupManga.FirstOrDefault(m => m.Url == lacks && m.Source != 6969);
                if (manga is not null) backup.BackupManga.Remove(manga);
                bytes = backup.ToByteArray();
            }
            if (lacks == "damaged") bytes = bytes[..^5];
            await using (var zip = new System.IO.Compression.GZipStream(File.Create(made.Location), System.IO.Compression.CompressionLevel.Fastest)) zip.Write(bytes);
            return made;
        }
    }

    private sealed class Slow(TaskCompletionSource opened, TaskCompletionSource go) : MemoryStream(new Proto.Backup().ToByteArray())
    {
        public override async Task CopyToAsync(Stream destination, int bufferSize, CancellationToken cancellationToken)
        {
            opened.SetResult();
            await go.Task;
        }
    }

    private sealed class Held(TaskCompletionSource asked, TaskCompletionSource answer) : ISource
    {
        public long Id => 11;
        public string Name => "Eleven";
        public string Lang => "en";
        public bool SupportsLatest => false;

        public Task<IReadOnlyList<FilterSpec>> GetFiltersAsync(CancellationToken ct = default) => throw new NotSupportedException();
        public Task<MangasPage> GetPopularAsync(int page, CancellationToken ct = default) => throw new NotSupportedException();
        public Task<MangasPage> GetLatestAsync(int page, CancellationToken ct = default) => throw new NotSupportedException();
        public Task<MangasPage> SearchAsync(SearchQuery query, int page, CancellationToken ct = default) => throw new NotSupportedException();
        public Task<SManga> GetMangaDetailsAsync(string mangaUrl, CancellationToken ct = default) => throw new NotSupportedException();
        public Task<IReadOnlyList<PageRef>> GetPageListAsync(string chapterUrl, bool refresh = false, CancellationToken ct = default) => throw new NotSupportedException();
        public HttpRequestMessage CreateImageRequest(Uri url) => new(HttpMethod.Get, url);
        public Uri WebUrl(string mangaUrl) => new("https://eleven.test" + mangaUrl);

        public async Task<IReadOnlyList<SChapter>> GetChapterListAsync(string mangaUrl, CancellationToken ct = default)
        {
            asked.TrySetResult();
            await answer.Task;
            return [new SChapter("/1", "One") { ChapterNumber = 1 }];
        }
    }
}
