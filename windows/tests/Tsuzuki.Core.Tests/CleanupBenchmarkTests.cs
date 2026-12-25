using System.Diagnostics;
using Tsuzuki.Core.Library;
using Tsuzuki.Core.Sources;
using Tsuzuki.Core.Storage;
using Xunit;

namespace Tsuzuki.Core.Tests;

[CollectionDefinition("Big library", DisableParallelization = true)]
[Collection("Big library")]
/// <summary>
/// Timings for the questions pages ask of a library of 2,000 titles and 90,000 chapters.
/// The same file runs on the code before the cleanup and after it: where a page now asks a smaller question,
/// the new method is found by name, and the old question is asked when it is missing.
/// Results go to the file named by TSUZUKI_BENCH_OUT, one line per question.
/// </summary>
public sealed class CleanupBenchmarkTests
{
    private const int Titles = 2000;
    private const int ChaptersPerTitle = 45;
    private const int Runs = 7;

    internal static readonly Lazy<string> Master = new(Seed);

    private static string Seed()
    {
        var dir = Path.Combine(TestLib.TempRoot, "big-library");
        Directory.CreateDirectory(dir);
        var master = Path.Combine(dir, "library.db");
        if (File.Exists(master)) return master;
        var db = new LibraryDatabase(master);
        db.Initialise();
        db.SetMetaAsync("local_device_id", "pc-" + Guid.NewGuid().ToString("N")[..8]).GetAwaiter().GetResult();
        var store = new SqliteLibraryStore(db, _ => true);
        try
        {
            var category = store.CreateCategoryAsync("Read").GetAwaiter().GetResult();
            var clock = Stopwatch.StartNew();
            for (var t = 0; t < Titles; t++)
            {
                var id = store.UpsertFromSourceAsync(2499283573021220255, new SManga($"/manga/{t}", $"Title {t:0000}")
                {
                    Status = (MangaStatus)(t % 6),
                }).GetAwaiter().GetResult();
                store.SetFavoriteAsync(id, true).GetAwaiter().GetResult();
                var chapters = new List<SChapter>(ChaptersPerTitle);
                for (var c = 0; c < ChaptersPerTitle; c++)
                {
                    chapters.Add(new SChapter($"/manga/{t}/c/{c}", $"Chapter {c}") { ChapterNumber = c });
                }
                store.SyncChaptersFromSourceAsync(id, chapters).GetAwaiter().GetResult();
                for (var c = 0; c < ChaptersPerTitle; c++)
                {
                    if ((t * 31 + c) % 5 < 2)
                    {
                        var row = store.GetChaptersAsync(id).GetAwaiter().GetResult()[c];
                        store.SetChapterProgressAsync(row.ChapterId, c % 10, c < ChaptersPerTitle / 2).GetAwaiter().GetResult();
                    }
                }
                if (t % 4 == 0)
                {
                    store.SetMangaCategoriesAsync(id, [category.Uid]).GetAwaiter().GetResult();
                }
            }
            Console.WriteLine($"SEED titles={Titles} chapters={Titles * ChaptersPerTitle} took={clock.ElapsedMilliseconds}ms");
        }
        finally
        {
            db.Dispose();
        }
        Microsoft.Data.Sqlite.SqliteConnection.ClearAllPools();
        return master;
    }

    private static bool Has(object target, string method) => target.GetType().GetMethod(method) is not null;

    private static async Task<T> Call<T>(object target, string method) => await (Task<T>)target.GetType().GetMethod(method)!.Invoke(target, [null])!;

    private static async Task<int> CountOf(object target, string method) =>
        ((System.Collections.IEnumerable)await (dynamic)target.GetType().GetMethod(method)!.Invoke(target, [null])!).Cast<object>().Count();

    private static double Median(Func<Task> question)
    {
        question().GetAwaiter().GetResult();
        var times = new double[Runs];
        for (var i = 0; i < Runs; i++)
        {
            var clock = Stopwatch.StartNew();
            question().GetAwaiter().GetResult();
            times[i] = clock.Elapsed.TotalMilliseconds;
        }
        Array.Sort(times);
        return times[Runs / 2];
    }

    private static void Report(string side, string question, double median, object sanity) =>
        File.AppendAllText(Environment.GetEnvironmentVariable("TSUZUKI_BENCH_OUT") ?? Path.Combine(TestLib.TempRoot, "bench.txt"),
            $"BENCH side={side} question={question} median_ms={median:F1} runs={Runs} check={sanity}{Environment.NewLine}");

    [Fact]
    public void Library_read_whole()
    {
        if (!CleanupBigLibraryTests.Wanted) return;
        using var library = new CleanupBigLibraryTests.Copy();
        var (db, store) = (library.Db, library.Store);
        {
            var side = Has(store, "GetTitlesAsync") ? "after" : "before";
            var entries = 0;
            var median = Median(async () => entries = (await store.GetLibraryAsync()).Count);
            Report(side, "library-whole", median, entries);
            Assert.Equal(Titles, entries);
        }
    }

    [Fact]
    public void Palette_titles()
    {
        if (!CleanupBigLibraryTests.Wanted) return;
        using var library = new CleanupBigLibraryTests.Copy();
        var (db, store) = (library.Db, library.Store);
        {
            var side = Has(store, "GetTitlesAsync") ? "after" : "before";
            var count = 0;
            var median = Median(async () =>
            {
                count = Has(store, "GetTitlesAsync")
                    ? await CountOf(store, "GetTitlesAsync")
                    : (await store.GetLibraryAsync()).Count;
            });
            Report(side, "palette", median, count);
            Assert.Equal(Titles, count);
        }
    }

    [Fact]
    public void Shell_uncategorised()
    {
        if (!CleanupBigLibraryTests.Wanted) return;
        using var library = new CleanupBigLibraryTests.Copy();
        var (db, store) = (library.Db, library.Store);
        {
            var side = Has(store, "HasUncategorisedAsync") ? "after" : "before";
            var answer = false;
            var median = Median(async () =>
            {
                answer = Has(store, "HasUncategorisedAsync")
                    ? await Call<bool>(store, "HasUncategorisedAsync")
                    : (await store.GetLibraryAsync()).Any(e => e.CategoryUids.Count == 0);
            });
            Report(side, "uncategorised", median, answer);
            Assert.True(answer);
        }
    }

    [Fact]
    public void Updates_merged_titles()
    {
        if (!CleanupBigLibraryTests.Wanted) return;
        using var library = new CleanupBigLibraryTests.Copy();
        var (db, store) = (library.Db, library.Store);
        {
            var side = Has(store, "GetMergedIdsAsync") ? "after" : "before";
            var count = 0;
            var median = Median(async () =>
            {
                count = Has(store, "GetMergedIdsAsync")
                    ? (await Call<IReadOnlySet<long>>(store, "GetMergedIdsAsync")).Count
                    : (await store.GetLibraryAsync()).DistinctBy(e => e.MangaId).Count(e => e.IsMerged);
            });
            Report(side, "updates-merged", median, count);
            Assert.Equal(0, count);
        }
    }

    [Fact]
    public void Library_status_filter()
    {
        if (!CleanupBigLibraryTests.Wanted) return;
        using var library = new CleanupBigLibraryTests.Copy();
        var (db, store) = (library.Db, library.Store);
        {
            var side = Has(store, "HasUncategorisedAsync") ? "after" : "before";
            long shown = 0;
            var median = Median(async () =>
            {
                var entries = await store.GetLibraryAsync();
                long matching = 0;
                if (Has(store, "HasUncategorisedAsync"))
                {
                    matching = entries.Count(e => (long)((dynamic)e).Status == (long)MangaStatus.Ongoing);
                }
                else
                {
                    // The old view model: every entry's status read on its own, once per filter.
                    foreach (var entry in entries)
                    {
                        var manga = await store.GetMangaAsync(entry.MangaId);
                        if (manga?.Status == MangaStatus.Ongoing) matching++;
                    }
                }
                shown = matching;
            });
            Report(side, "status-filter", median, shown);
            Assert.Equal(Enumerable.Range(0, Titles).Count(t => t % 6 == (int)MangaStatus.Ongoing), shown);
        }
    }

    [Fact]
    public void Auto_link_fifty_steps()
    {
        if (!CleanupBigLibraryTests.Wanted) return;
        using var library = new CleanupBigLibraryTests.Copy();
        var (db, store) = (library.Db, library.Store);
        {
            var side = Has(store, "HasUncategorisedAsync") ? "after" : "before";
            const int steps = 50;
            long last = 0;
            var median = Median(async () =>
            {
                long cursor = 0;
                IReadOnlyList<LibraryEntry>? snapshot = null;
                for (var s = 0; s < steps; s++)
                {
                    IReadOnlyList<LibraryEntry> library;
                    if (!Has(store, "HasUncategorisedAsync") || snapshot is null)
                    {
                        snapshot = await store.GetLibraryAsync();
                    }
                    library = snapshot;
                    var entry = library.Where(e => e.MangaId > cursor).MinBy(e => e.MangaId)!;
                    cursor = entry.MangaId;
                }
                last = cursor;
            });
            Report(side, "auto-link-50-steps", median, last);
            Assert.True(last > 0);
        }
    }
}
