using Xunit;
using Tsuzuki.Core.Merging.Graph;
using static Tsuzuki.Core.Tests.MergeGraphBooks;

namespace Tsuzuki.Core.Tests;

public class MergeGraphRandomTests(ITestOutputHelper output)
{
    private const int Backups = 4000;
    private static readonly long[] Sources = [1, 2, -5, long.MaxValue];
    private static readonly string[] Addresses = ["/1", "/2", "/é", "/😀", "/ﬀ"];
    private static readonly string[] Chapters = ["/chapter/1", "/chapter/2", "/chapter/3", ""];
    private static readonly string[] Memos = ["", "", "", "{}", "{ }", "{\"a\":1.50}", "{\"a\": 1}", "[1]", "text", "base64:nonsense", "{\"tsuzukiMerge\":7}",
        "{\"b\":2,\"tsuzukiMerge\":{\"v\":1,\"title\":{\"owner\":{\"source\":2,\"url\":\"/2\"}}}}"];

    private static long Few(Random dice, int most) => dice.Next(3) == 0 ? dice.Next(1, most + 1) : 0;

    private static LegacyMessage Strange(Random dice, LegacyMessage message)
    {
        if (dice.Next(8) != 0) return message;
        var tree = message.ToTree().Put("unknown", JsonTree.Parse(dice.Next(2) == 0 ? "[{\"n\":5000,\"w\":2,\"b\":\"eA==\"}]" : "[{\"n\":5001,\"w\":0,\"b\":\"rAI=\"},{\"n\":5000,\"w\":5,\"b\":\"AADAPw==\"}]"));
        return LegacyMessage.FromTree(message.Shape, tree);
    }

    private static List<LegacyMessage> Some(Random dice, int most, Func<LegacyMessage> make) => [.. Enumerable.Range(0, dice.Next(most + 1)).Select(_ => Strange(dice, make()))];

    private static LegacyMessage Chapter(Random dice) => new LegacyMessage(MessageShape.Chapter)
        .Set("url", Chapters[dice.Next(Chapters.Length)]).Set("name", dice.Next(3) == 0 ? "Other" : "Chapter").Set("read", dice.Next(3) == 0)
        .Set("bookmark", dice.Next(4) == 0).Set("lastPageRead", Few(dice, 9)).Set("version", Few(dice, 3)).Set("chapterNumber", dice.Next(20) / 10f)
        .Set("memo", LegacyMessage.MemoFromText(dice.Next(9) == 0 ? "{\"nekoUnresolvedSource\":\"X\"}" : ""));

    private static LegacyMessage History(Random dice) => new LegacyMessage(MessageShape.History)
        .Set("url", Chapters[dice.Next(Chapters.Length)]).Set("lastRead", 1700000000000 + dice.Next(5)).Set("readDuration", Few(dice, 5));

    private static LegacyMessage Tracker(Random dice) => new LegacyMessage(MessageShape.Tracking)
        .Set("syncId", dice.Next(1, 3)).Set("mediaId", Few(dice, 2)).Set("mediaIdInt", (int)Few(dice, 2)).Set("trackingUrl", dice.Next(2) == 0 ? "/track" : "")
        .Set("lastChapterRead", dice.Next(30) / 10f).Set("score", (float)Few(dice, 2)).Set("status", (int)Few(dice, 2)).Set("startedReadingDate", Few(dice, 2))
        .Set("libraryId", Few(dice, 2)).Set("private", dice.Next(4) == 0).Set("totalChapters", (int)Few(dice, 3));

    private static LegacyMessage Edge(Random dice, string parent)
    {
        var self = dice.Next(4) == 0;
        return new LegacyMessage(MessageShape.Edge)
            .Set("mangaSourceId", self ? OriginKey.MergedSource : Sources[dice.Next(Sources.Length)])
            .Set("mangaUrl", self && dice.Next(6) != 0 ? parent : dice.Next(60) == 0 ? "" : Addresses[dice.Next(Addresses.Length)])
            .Set("mergeUrl", dice.Next(5) == 0 ? "/elsewhere" : parent).Set("isInfoManga", dice.Next(3) == 0).Set("getChapterUpdates", dice.Next(2) == 0)
            .Set("downloadChapters", dice.Next(2) == 0).Set("chapterPriority", dice.Next(-1, 3)).Set("chapterSortMode", dice.Next(3));
    }

    private static LegacyMessage Manga(Random dice, long source, string url)
    {
        var parent = source == OriginKey.MergedSource;
        string? Maybe(string word) => dice.Next(6) switch { 0 => "", 1 or 2 => word + dice.Next(2), _ => null };
        return new LegacyMessage(MessageShape.Manga).Set("source", source).Set("url", url).Set("title", Maybe("Title") ?? "")
            .Set("artist", Maybe("Artist")).Set("thumbnailUrl", Maybe("Cover")).Set("customTitle", Maybe("Mine")).Set("notes", Maybe("Note") ?? "")
            .Set("status", (int)Few(dice, 3)).Set("customStatus", (int)Few(dice, 3)).Set("dateAdded", Few(dice, 9)).Set("version", Few(dice, 2)).Set("lastModifiedAt", Few(dice, 2))
            .Set("viewer_flags", dice.Next(3) == 0 ? dice.Next(2) : null).Set("chapterFlags", (int)Few(dice, 3)).Set("favorite", dice.Next(parent ? 2 : 3) == 0)
            .Set("categories", Enumerable.Range(0, Math.Max(0, dice.Next(-1, 3))).Select(_ => (long)dice.Next(4)).ToList())
            .Set("genre", Enumerable.Range(0, Math.Max(0, dice.Next(-2, 3))).Select(_ => "Genre").ToList())
            .Set("memo", LegacyMessage.MemoFromText(Memos[dice.Next(Memos.Length)] is var memo && memo.StartsWith("base64:") ? "base64:/w==" : memo))
            .Set("chapters", Some(dice, parent ? dice.Next(3) : 5, () => Chapter(dice))).Set("history", Some(dice, parent ? dice.Next(3) : 4, () => History(dice)))
            .Set("tracking", Some(dice, 2, () => Tracker(dice)))
            .Set("mergedMangaReferences", parent || dice.Next(30) == 0 ? Some(dice, 5, () => Edge(dice, url)) : null);
    }

    private static LegacyMessage Library(Random dice, bool doubles)
    {
        var records = new List<LegacyMessage>();
        foreach (var url in Addresses)
        {
            foreach (var source in Sources)
                for (var copies = dice.Next(3); copies > 0; copies = doubles && dice.Next(4) == 0 ? 1 : 0) records.Add(Strange(dice, Manga(dice, source, url)));
            if (dice.Next(5) == 0) records.Add(Strange(dice, Manga(dice, OriginKey.MergedSource, url)));
            if (doubles && dice.Next(20) == 0) records.Add(Manga(dice, OriginKey.MergedSource, url));
        }
        var order = records.ToArray();
        dice.Shuffle(order);
        return Strange(dice, new LegacyMessage(MessageShape.Backup).Set("backupManga", order.ToList()).Set("backupCategories", new List<byte[]> { new byte[] { 8, 1 } }));
    }

    private static void Seeds(int count, Action<int> check) => Parallel.For(0, count,
        new ParallelOptions { MaxDegreeOfParallelism = Math.Min(4, Environment.ProcessorCount), CancellationToken = TestContext.Current.CancellationToken }, seed =>
        {
            try
            {
                check(seed);
            }
            catch (Exception problem) when (problem is not OperationCanceledException)
            {
                throw new InvalidOperationException($"Seed {seed}: {problem.Message}", problem);
            }
        });

    [Fact]
    public void RandomBackupsKeepEverythingAndSettleAtOnce()
    {
        var (titles, groups, quarantined, retired, totals) = (0, 0, 0, 0, new Counts(0, 0, 0, 0, 0, 0));
        var guard = new Lock();
        Seeds(Backups, seed =>
        {
            var backup = Library(new Random(seed), seed % 2 == 0);
            Assert.Equal(Comparable(backup), Comparable(OverTheWire(backup)));
            var graph = MergeConverter.Convert(backup);
            var counts = CheckNothingIsLost(backup, graph);
            CheckLibrary(backup, graph);
            CheckNothingIsLost(backup, CheckSecondRound(graph));
            Assert.Equal(graph.ToTree().Canonical(), MergeGraph.FromTree(JsonTree.Parse(graph.ToTree().ToString())).ToTree().Canonical());
            lock (guard)
            {
                titles += graph.Titles.Count;
                groups += graph.Titles.Count(title => title.NeedsParent);
                quarantined += graph.Quarantine.Count;
                retired += graph.Retired.Count;
                totals += counts;
            }
        });
        output.WriteLine($"Random backups {Backups}: titles {titles}, of which groups {groups}, quarantined groups {quarantined}, retired {retired}. {totals}");
        Assert.True(groups > 0 && quarantined > 0 && retired > 0);
    }

    [Fact]
    public void OrderOfTheFileDoesNotMatterWithoutDoubles()
    {
        Seeds(500, seed =>
        {
            var dice = new Random(seed);
            var backup = Library(dice, false);
            var other = backup.Messages("backupManga").ToArray();
            dice.Shuffle(other);
            Assert.Equal(MergeConverter.Convert(backup).ToTree().Canonical(), MergeConverter.Convert(backup.Copy().Set("backupManga", other.ToList())).ToTree().Canonical());
        });
    }

    [Fact]
    public void ChangesByAnOldAppAreKeptAndSettleAtOnce()
    {
        var (reviews, changed) = (0, 0);
        Seeds(1500, seed =>
        {
            var mine = 0;
            var dice = new Random(seed);
            var projected = OldShape.Project(MergeConverter.Convert(Library(dice, false))).Backup;
            var records = new List<LegacyMessage>();
            foreach (var record in projected.Messages("backupManga"))
            {
                var source = record.Whole("source");
                var edited = record.Copy();
                switch (dice.Next(12))
                {
                    case 0: continue;
                    case 1: edited.Set("favorite", !record.Flag("favorite")); break;
                    case 2: edited.Set("memo", null); break;
                    case 3: edited.Set("chapters", Some(dice, 5, () => Chapter(dice))); break;
                    case 4: edited.Set("tracking", Some(dice, 2, () => Tracker(dice))); break;
                    case 5: edited.Set("customTitle", "Peer").Set("title", "Renamed"); break;
                    case 6: edited.Set("history", Some(dice, 4, () => History(dice))); break;
                    case 7 when source == OriginKey.MergedSource: edited.Set("mergedMangaReferences", Some(dice, 4, () => Edge(dice, record.Text("url")))); break;
                    case 8: edited.Set("categories", new List<long> { 3 }); break;
                    default: mine--; break;
                }
                mine++;
                records.Add(edited);
            }
            var backup = projected.Copy().Set("backupManga", records);
            var graph = MergeConverter.Convert(backup);
            CheckRows(backup, graph);
            CheckSecondRound(graph);
            Interlocked.Add(ref changed, mine);
            Interlocked.Add(ref reviews, graph.Titles.Count(title => title.Review.Contains("peer")));
        });
        output.WriteLine($"Old-app edits 1500 backups: {changed} records edited, {reviews} titles marked peer");
        Assert.True(reviews > 0);
    }

    private static void CheckRows(LegacyMessage backup, MergeGraph graph)
    {
        var bare = backup.Copy().Set("backupManga", backup.Messages("backupManga").Select(record =>
        {
            var key = OriginKey.Of(record);
            var kept = graph.Titles.SelectMany(title => title.TrackerRecords.Where(tracker => tracker.From == key).Select(tracker => tracker.Record)
                .Concat(title.Origins.Any(origin => origin.Key == key) || title.Wrapper?.Key == key ? title.Trackers : [])).ToList();
            var conflicts = graph.Titles.SelectMany(title => title.Conflicts).Where(conflict => conflict.Field == "peer:tracking" && conflict.From == key).SelectMany(conflict => conflict.Lost.Items).ToList();
            var held = graph.Retired.Concat(graph.Quarantine.SelectMany(group => group.Records)).Contains(record);
            if (held) return record;
            Assert.All(record.Messages("tracking"), tracker => Assert.True(
                conflicts.Any(tracker.ToTree().SameAs) || kept.Any(own => own.Without("lastChapterRead", "totalChapters").SameAs(tracker.Without("lastChapterRead", "totalChapters"))
                    && own.Decimal("lastChapterRead") >= tracker.Decimal("lastChapterRead"))));
            return record.Without("tracking");
        }).ToList());
        CheckNothingIsLost(bare, graph);
    }
}
