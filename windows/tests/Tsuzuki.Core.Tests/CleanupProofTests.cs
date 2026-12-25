using System.Diagnostics;
using System.Net;
using System.Net.Sockets;
using Microsoft.Data.Sqlite;
using Tsuzuki.Core.Sources.MangaDex;
using Tsuzuki.Core.Storage;
using Tsuzuki.Core.Sync;
using Xunit;

namespace Tsuzuki.Core.Tests;

/// <summary>
/// The behaviour of the cleanup of 25 December, on a small library: a read that is cancelled ends as cancelled,
/// a write beside it completes, the hub and the auto-linker's store write at once without loss.
/// </summary>
public sealed class CleanupProofTests
{
    private static void Out(string line) =>
        File.AppendAllText(Environment.GetEnvironmentVariable("TSUZUKI_BENCH_OUT") ?? Path.Combine(TestLib.TempRoot, "bench.txt"), line + Environment.NewLine);

    private static int FreePort()
    {
        var listener = new TcpListener(IPAddress.Loopback, 0);
        listener.Start();
        var port = ((IPEndPoint)listener.LocalEndpoint).Port;
        listener.Stop();
        return port;
    }

    /// <summary>
    /// Writers for a while on one database: the real hub and the auto-linker's store, and optionally a third loop.
    /// Throws on the first write that fails.
    /// </summary>
    internal static async Task<(long HubWrites, long LinkWrites, long ThirdWrites)> TwoWriters(LibraryDatabase db, SqliteLibraryStore store, TimeSpan span, Func<Func<bool>, Task<long>>? third = null)
    {
        using var hub = new SyncHub(db, store, FreePort(), thisPcOnly: true);
        var links = new MangaDexLinkStore(db, store);
        long hubWrites = 0, linkWrites = 0;
        var until = Stopwatch.StartNew();
        bool Going() => until.Elapsed < span;
        var writers = new[]
        {
            Task.Run(async () =>
            {
                while (Going())
                {
                    await hub.RegenerateKeyAsync();
                    await hub.RemoveDeviceAsync("no-such-device");
                    _ = hub.PcName();
                    Interlocked.Increment(ref hubWrites);
                }
            }),
            Task.Run(async () =>
            {
                var n = 0;
                while (Going())
                {
                    await links.WriteMetaAsync(MangaDexLinkStore.RunKey, "run-" + n);
                    await links.WriteMetaAsync(MangaDexLinkStore.CountsKey, n + ":0:0");
                    Interlocked.Add(ref linkWrites, 2);
                    n++;
                }
            }),
        };
        var thirdTask = third is null ? null : Task.Run(() => third(Going));
        await Task.WhenAll(writers);
        return (hubWrites, linkWrites, thirdTask is null ? 0 : await thirdTask);
    }

    [Fact]
    public async Task A_read_cancelled_while_it_runs_ends_as_cancelled_and_the_next_read_works()
    {
        var (db, _) = TestLib.NewLibrary();
        try
        {
            using var cancel = new CancellationTokenSource();
            long visited = 0;
            var read = db.ReadAsync(db2 =>
            {
                db2.CreateFunction("visit", (long n) =>
                {
                    if (++visited == 50) cancel.Cancel();
                    return n;
                });
                return db2.Scalar<long>("WITH RECURSIVE n(i) AS (VALUES(1) UNION ALL SELECT i+1 FROM n WHERE i<100000000) SELECT SUM(visit(i)) FROM n");
            }, cancel.Token);

            await Assert.ThrowsAnyAsync<OperationCanceledException>(() => read);
            Assert.True(visited < 100000000, $"the statement was interrupted after {visited} rows");

            Assert.True(await new SqliteLibraryStore(db, _ => true).HasFavouritesAsync() is false);
        }
        finally
        {
            db.Dispose();
        }
    }

    [Fact]
    public async Task A_write_beside_a_cancelled_read_is_complete()
    {
        var (db, _) = TestLib.NewLibrary();
        try
        {
            using var cancel = new CancellationTokenSource();
            long visited = 0;
            var read = db.ReadAsync(db2 =>
            {
                db2.CreateFunction("visit", (long n) =>
                {
                    if (++visited == 50) cancel.Cancel();
                    return n;
                });
                return db2.Scalar<long>("WITH RECURSIVE n(i) AS (VALUES(1) UNION ALL SELECT i+1 FROM n WHERE i<100000000) SELECT SUM(visit(i)) FROM n");
            }, cancel.Token);
            var write = db.WriteAsync(_ =>
            {
                Thread.Sleep(50);
                return "done";
            });
            await Task.Delay(20);
            await Assert.ThrowsAnyAsync<OperationCanceledException>(() => read);

            Assert.Equal("done", await write);
            await db.SetMetaAsync("after", "committed");
            Assert.Equal("committed", await db.GetMetaAsync("after"));
        }
        finally
        {
            db.Dispose();
        }
    }

    [Fact]
    public async Task The_hub_and_the_auto_linker_store_write_at_once_without_losing_either()
    {
        var (db, store) = TestLib.NewLibrary();
        try
        {
            var (hubWrites, linkWrites, _) = await TwoWriters(db, store, TimeSpan.FromSeconds(1));
            var run = await db.GetMetaAsync(MangaDexLinkStore.RunKey);
            var counts = await db.GetMetaAsync(MangaDexLinkStore.CountsKey);

            Assert.True(hubWrites > 0, $"hub writes {hubWrites}");
            Assert.True(linkWrites > 0, $"auto-link writes {linkWrites}");
            Assert.Equal("run-" + counts.Split(':')[0], run);
            Assert.EndsWith(":0:0", counts);
        }
        finally
        {
            db.Dispose();
        }
    }
}

/// <summary>
/// The same on the library of 2,000 titles and 90,000 chapters. Runs only when TSUZUKI_BENCH is 1, like the live tests.
/// The library is seeded by CleanupBenchmarkTests; each run copies it and deletes the copy.
/// </summary>
public sealed class CleanupBigLibraryTests
{
    private const int Titles = 2000;
    private const int Chapters = Titles * 45;
    private const int Runs = 7;

    internal static bool Wanted => Environment.GetEnvironmentVariable("TSUZUKI_BENCH") == "1";

    private static void Out(string line) =>
        File.AppendAllText(Environment.GetEnvironmentVariable("TSUZUKI_BENCH_OUT") ?? Path.Combine(TestLib.TempRoot, "bench.txt"), line + Environment.NewLine);

    internal sealed class Copy : IDisposable
    {
        public LibraryDatabase Db { get; }
        public SqliteLibraryStore Store { get; }
        private readonly string dir;

        public Copy()
        {
            var master = CleanupBenchmarkTests.Master.Value;
            dir = Path.Combine(TestLib.TempRoot, "big-run-" + Guid.NewGuid().ToString("N"));
            Directory.CreateDirectory(dir);
            foreach (var suffix in new[] { "", "-wal", "-shm" })
            {
                if (File.Exists(master + suffix)) File.Copy(master + suffix, Path.Combine(dir, "library.db" + suffix));
            }
            Db = new LibraryDatabase(Path.Combine(dir, "library.db"));
            Db.Initialise();
            Store = new SqliteLibraryStore(Db, _ => true);
        }

        public void Dispose()
        {
            Db.Dispose();
            SqliteConnection.ClearAllPools();
            Directory.Delete(dir, recursive: true);
        }
    }

    private static long Rows(LibraryDatabase db, string sql)
    {
        using var connection = db.Open();
        return connection.Scalar<long>(sql);
    }

    [Fact]
    public async Task Cancelling_the_real_library_read_ends_it_early_and_leaves_the_database_usable()
    {
        if (!Wanted) return;
        using var library = new Copy();
        var (db, store) = (library.Db, library.Store);
        Assert.Equal(Titles, Rows(db, "SELECT COUNT(*) FROM manga WHERE favorite = 1"));
        Assert.Equal(Chapters, Rows(db, "SELECT COUNT(*) FROM chapter"));

        var times = new double[Runs];
        for (var i = 0; i < Runs; i++)
        {
            var clock = Stopwatch.StartNew();
            await store.GetLibraryAsync();
            times[i] = clock.Elapsed.TotalMilliseconds;
        }
        Array.Sort(times);
        var full = times[Runs / 2];

        // One write per try, started a moment before the read is cancelled.
        var endedEarly = 0;
        var cancelledAt = new double[Runs];
        var endedAt = new double[Runs];
        for (var i = 0; i < Runs; i++)
        {
            using var cancel = new CancellationTokenSource();
            var clock = Stopwatch.StartNew();
            var read = store.GetLibraryAsync(cancel.Token);
            var write = Task.Run(() => db.SetMetaAsync("during_cancel_" + i, "written-" + i));
            await Task.Delay((int)(full / 4));
            cancel.Cancel();
            cancelledAt[i] = clock.Elapsed.TotalMilliseconds;
            var ended = false;
            try
            {
                await read;
            }
            catch (OperationCanceledException)
            {
                ended = true;
            }
            endedAt[i] = clock.Elapsed.TotalMilliseconds;
            if (endedAt[i] < full) endedEarly++;
            await write;
            // What must hold whatever the machine's load: the read ended by the cancel, the write beside it is in.
            Assert.True(ended, $"run {i}: the cancelled read returned a result");
            Assert.Equal("written-" + i, await db.GetMetaAsync("during_cancel_" + i));
            Assert.True(await store.HasFavouritesAsync(), "the pooled connection answers the next read");
            Assert.Equal(Titles, (await store.GetTitlesAsync()).Count);
        }

        Out($"PROOF cancel-read full_median_ms={full:F1} ended_before_the_full_read={endedEarly}/{Runs} cancelled_at_ms={string.Join(",", cancelledAt.Select(c => c.ToString("F0")))} ended_at_ms={string.Join(",", endedAt.Select(c => c.ToString("F0")))} writes_beside={Runs}/{Runs} next_read_ok={Runs}/{Runs}");
    }

    [Fact]
    public async Task Hub_and_auto_link_writers_at_once_for_three_seconds_lose_nothing()
    {
        if (!Wanted) return;
        using var library = new Copy();
        var (db, store) = (library.Db, library.Store);
        long lastChapter = 0;
        var lastPage = 0;
        var (hubWrites, linkWrites, chapterWrites) = await CleanupProofTests.TwoWriters(db, store, TimeSpan.FromSeconds(3), async going =>
        {
            // Reading progress beside them: a chapter read, then a write.
            long written = 0;
            for (var n = 0; going(); n++)
            {
                var id = await store.FindMangaIdAsync(2499283573021220255, "/manga/" + n % Titles);
                var chapters = await store.GetChaptersAsync(id!.Value);
                await store.SetChapterProgressAsync(lastChapter = chapters[0].ChapterId, lastPage = n % 5, n % 2 == 0);
                written++;
            }
            return written;
        });
        await store.FlushAsync();
        var run = await db.GetMetaAsync(MangaDexLinkStore.RunKey);
        var counts = await db.GetMetaAsync(MangaDexLinkStore.CountsKey);

        Out($"PROOF two-writers seconds=3 hub_writes={hubWrites} auto_link_writes={linkWrites} chapter_writes={chapterWrites} errors=0");
        Assert.True(hubWrites > 0);
        Assert.True(linkWrites > 0);
        Assert.True(chapterWrites > 0);
        Assert.Equal("run-" + counts.Split(':')[0], run);
        Assert.EndsWith(":0:0", counts);
        Assert.Equal(Titles, Rows(db, "SELECT COUNT(*) FROM manga WHERE favorite = 1"));
        Assert.Equal(Chapters, Rows(db, "SELECT COUNT(*) FROM chapter"));
        Assert.Equal((long)lastPage, Rows(db, $"SELECT last_page_read FROM chapter WHERE id = {lastChapter}"));
    }


}
