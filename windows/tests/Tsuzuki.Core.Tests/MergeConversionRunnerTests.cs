using Tsuzuki.Core.Backup;
using Tsuzuki.Core.Merging.Graph;
using Tsuzuki.Core.Proto;
using Tsuzuki.Core.Storage;
using Xunit;

namespace Tsuzuki.Core.Tests;

public sealed class MergeConversionRunnerTests : IDisposable
{
    private readonly MergeStoreRig rig = new();
    private readonly List<(long From, long To)> moves = [];

    public void Dispose() => rig.Dispose();

    private MergeConversionRunner Runner(Func<long, long, Task>? move = null, IBackupTarget? target = null, MergeStoreRig? on = null)
    {
        var side = on ?? rig;
        return new(side.Db, side.Merges, side.Backups, target ?? new LocalFolderTarget(Path.Combine(side.Folder, "backups")),
            move ?? ((from, to) => { moves.Add((from, to)); return Task.CompletedTask; }));
    }

    private static Tsuzuki.Core.Proto.Backup Library(int merges, bool doubtful = false)
    {
        var backup = new Tsuzuki.Core.Proto.Backup();
        void Add(string url, string title, int informing)
        {
            foreach (var source in new long[] { 1001, 2002 })
            {
                var part = TestLib.Manga(source, url, title + " at " + source, version: 1, modified: 100);
                part.Favorite = false;
                part.Chapters.Add(TestLib.Chapter("/1", "Ch. 1", 1, read: source == 1001, page: 3, version: 1, modified: 100));
                backup.BackupManga.Add(part);
            }
            var parent = TestLib.Manga(6969, url, title, version: 1, modified: 100);
            parent.Favorite = true;
            parent.MergedMangaReferences.Add(new BackupMergedMangaReference { MangaSourceId = 6969, MangaUrl = url, MergeUrl = url, ChapterPriority = -1 });
            parent.MergedMangaReferences.Add(new BackupMergedMangaReference { MangaSourceId = 1001, MangaUrl = url, MergeUrl = url, IsInfoManga = true });
            parent.MergedMangaReferences.Add(new BackupMergedMangaReference { MangaSourceId = 2002, MangaUrl = url, MergeUrl = url, IsInfoManga = informing > 1, ChapterPriority = 1 });
            backup.BackupManga.Add(parent);
        }
        for (var i = 0; i < merges; i++) Add("/t/" + i, "Title " + i, 1);
        if (doubtful) Add("/t/0-doubt", "Doubtful", 2);
        return backup;
    }

    private Task Fill(int merges, bool doubtful = false) =>
        rig.Backups.RestoreAsync(new MemoryStream(Google.Protobuf.MessageExtensions.ToByteArray(Library(merges, doubtful))));

    [Fact]
    public async Task Every_old_merged_title_is_converted_and_a_doubtful_one_is_named_with_its_reason()
    {
        await Fill(4, doubtful: true);
        var titles = (await rig.Store.GetLibraryAsync()).Select(e => (e.Title, e.UnreadCount, e.ChapterCount, e.IsMerged)).ToList();

        var report = await Runner().RunAsync();

        Assert.Equal((4, false), (report.Converted, report.Stopped));
        var refused = Assert.Single(report.Refused);
        Assert.Equal(("Doubtful", "review:weakOwner,severalInfo"), (refused.Title, refused.Reason));
        Assert.Equal(refused.MangaId, Assert.Single(await rig.Merges.CandidatesAsync()));
        Assert.Equal(titles, (await rig.Store.GetLibraryAsync()).Select(e => (e.Title, e.UnreadCount, e.ChapterCount, e.IsMerged)));
        Assert.Equal(4, moves.Count);
        Assert.Single(Directory.GetFiles(Path.Combine(rig.Folder, "backups")));
        await rig.CheckSound();
        Assert.Equal(0, (await Runner().RunAsync()).Converted);
    }

    [Fact]
    public async Task A_stopped_run_goes_on_later_where_it_was()
    {
        await Fill(5);
        using var stop = new CancellationTokenSource();
        var first = await Runner((_, _) =>
        {
            moves.Add(default);
            if (moves.Count == 2) stop.Cancel();
            return Task.CompletedTask;
        }).RunAsync(stop.Token);
        Assert.Equal((2, true, 0), (first.Converted, first.Stopped, first.Refused.Count));
        Assert.Equal(3, (await rig.Merges.CandidatesAsync()).Count);
        Assert.Equal(5, (await rig.Store.GetLibraryAsync()).Count);
        var second = await Runner().RunAsync();
        Assert.Equal((3, false), (second.Converted, second.Stopped));
        Assert.Empty(await rig.Merges.CandidatesAsync());
    }

    [Fact]
    public async Task Moves_a_crash_left_open_are_finished_at_the_next_start()
    {
        await Fill(3);
        await Assert.ThrowsAsync<IOException>(() => Runner((_, _) => throw new IOException("crash")).RunAsync());
        Assert.Equal(2, (await rig.Merges.CandidatesAsync()).Count);
        Assert.Equal(1, await rig.Count("SELECT COUNT(*) FROM merge_outbox WHERE done = 0"));

        Assert.Equal(1, await Runner().FinishAsync());
        Assert.Equal(0, await Runner().FinishAsync());
        Assert.Single(moves);
        Assert.Equal((2, 3), ((await Runner().RunAsync()).Converted, moves.Count));
    }

    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public async Task A_crash_between_taking_a_setting_over_and_clearing_the_old_one_loses_nothing(bool afterMove)
    {
        await Fill(1);
        var parent = Assert.Single(await rig.Merges.CandidatesAsync());
        var saved = new Dictionary<long, string> { [parent] = "left to right" };
        var crash = true;
        Task Move(long from, long to)
        {
            if (saved.TryGetValue(from, out var value)) saved[to] = value;
            else saved.Remove(to);
            return crash && !afterMove ? throw new IOException("crash") : Task.CompletedTask;
        }
        Task Forget(long from)
        {
            saved.Remove(from);
            return crash && afterMove ? throw new IOException("crash") : Task.CompletedTask;
        }
        MergeConversionRunner Next() => new(rig.Db, new MergeStore(rig.Db, rig.Store), rig.Backups, new LocalFolderTarget(Path.Combine(rig.Folder, "backups")), Move, Forget);
        await Assert.ThrowsAsync<IOException>(() => Next().RunAsync());
        crash = false;
        Assert.Equal(1, await Next().FinishAsync());
        var id = Assert.Single(await rig.Store.GetLibraryAsync()).MangaId;
        Assert.Equal((id, "left to right"), (Assert.Single(saved).Key, saved[id]));
        Assert.Equal(0, await Next().FinishAsync());
    }

    [Fact]
    public async Task A_title_read_while_it_runs_is_converted_after_a_new_backup()
    {
        await Fill(3);
        var last = (await rig.Merges.CandidatesAsync())[^1];
        var chapter = (await rig.Store.GetChaptersAsync(last)).First(c => !c.Read);
        var report = await Runner(async (from, to) =>
        {
            moves.Add((from, to));
            if (moves.Count == 1) await rig.Store.SetChapterProgressAsync(chapter.ChapterId, 9, false);
        }).RunAsync();
        Assert.Equal((3, 0), (report.Converted, report.Refused.Count));
        Assert.Equal(9, (await rig.Store.GetChapterAsync(chapter.ChapterId))!.LastPageRead);
        Assert.Equal(2, await rig.Count("SELECT COUNT(DISTINCT backup_digest) FROM merge_journal"));
    }

    [Fact]
    public async Task Without_a_backup_nothing_is_converted()
    {
        await Fill(2);
        var rows = await rig.Rows();
        await Assert.ThrowsAsync<IOException>(() => Runner(target: new FullDisk()).RunAsync());
        Assert.Equal(rows, await rig.Rows());
        Assert.Equal(2, (await rig.Merges.CandidatesAsync()).Count);
    }

    [Fact]
    public async Task Switched_off_the_runner_touches_nothing_and_makes_no_backup()
    {
        using var off = new MergeStoreRig(on: false);
        await off.Backups.RestoreAsync(new MemoryStream(Google.Protobuf.MessageExtensions.ToByteArray(Library(2))));
        var rows = await off.Rows();
        var runner = Runner(on: off);
        var report = await runner.RunAsync();
        Assert.Equal((0, 0, false, 0), (report.Converted, report.Refused.Count, report.Stopped, await runner.FinishAsync()));
        Assert.Equal(rows, await off.Rows());
        Assert.False(Directory.Exists(Path.Combine(off.Folder, "backups")));
        Assert.Empty(moves);
    }

    private sealed class FullDisk : IBackupTarget
    {
        public string Id => "full";
        public string DisplayName => "Full";
        public string Location => "";
        public Task<string> WriteAsync(string fileName, Stream data, CancellationToken ct = default) => throw new IOException("The disk is full.");
        public Task<IReadOnlyList<BackupFileInfo>> ListAsync(CancellationToken ct = default) => throw new NotSupportedException();
        public Task<Stream> OpenReadAsync(string fileName, CancellationToken ct = default) => throw new NotSupportedException();
        public Task PruneAsync(int keep, CancellationToken ct = default) => throw new NotSupportedException();
    }
}
