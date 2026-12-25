using Xunit;
using System.IO.Compression;
using Tsuzuki.Core.Merging.Graph;

namespace Tsuzuki.Core.Tests;

internal static class MergeGraphBooks
{
    public static string Folder => Path.Combine(AppContext.BaseDirectory, "neko-merge");

    public static IEnumerable<string> Cases => Directory.GetDirectories(Folder).Select(path => Path.GetFileName(path)!).Order(StringComparer.Ordinal);

    public static JsonTree Json(string name, string file) => JsonTree.Parse(File.ReadAllText(Path.Combine(Folder, name, file + ".json")));

    public static LegacyMessage Legacy(string name) => LegacyMessage.FromTree(MessageShape.Backup, Json(name, "legacy"));

    public static LegacyMessage Packed(string name)
    {
        using var file = File.OpenRead(Path.Combine(Folder, name, "legacy.tachibk"));
        using var zip = new GZipStream(file, CompressionMode.Decompress);
        using var bytes = new MemoryStream();
        zip.CopyTo(bytes);
        return LegacyMessage.Read(MessageShape.Backup, bytes.ToArray());
    }

    public static LegacyMessage OverTheWire(LegacyMessage backup) => LegacyMessage.Read(MessageShape.Backup, backup.Write());

    public static LegacyMessage FromText(string json) => LegacyMessage.FromTree(MessageShape.Backup, JsonTree.Parse(json));

    public static LegacyMessage Edit(LegacyMessage backup, long source, string url, Func<LegacyMessage, LegacyMessage?> change) =>
        backup.Copy().Set("backupManga", backup.Messages("backupManga")
            .Select(record => record.Whole("source") == source && record.Text("url") == url ? change(record.Copy()) : record).OfType<LegacyMessage>().ToList());

    public static string Comparable(JsonTree tree) => Opened(tree).Canonical();

    public static string Comparable(LegacyMessage backup) => Comparable(backup.ToTree());

    private static JsonTree Opened(JsonTree tree)
    {
        if (tree.Kind == JsonKind.List) return JsonTree.List(tree.Items.Select(Opened));
        if (tree.Kind != JsonKind.Map) return tree;
        var opened = JsonTree.Map();
        foreach (var (name, value) in tree.Entries)
            opened.Put(name, name == "memo" && value.Kind == JsonKind.Text && value.Scalar.Contains("tsuzukiMerge", StringComparison.Ordinal) && JsonTree.TryParse(value.Scalar) is { } memo ? Opened(memo) : Opened(value));
        return opened;
    }

    public static MergeGraph CheckSecondRound(LegacyMessage backup) => CheckSecondRound(MergeConverter.Convert(backup));

    public static MergeGraph CheckSecondRound(MergeGraph graph)
    {
        var first = OldShape.Project(graph);
        Assert.Empty(first.Blocked);
        var again = MergeConverter.Convert(OverTheWire(first.Backup));
        Assert.Equal(graph.ToTree().Canonical(), again.ToTree().Canonical());
        Assert.Equal(Comparable(first.Backup), Comparable(OldShape.Project(again).Backup));
        CheckOldAppsRead(graph, first.Backup);
        return again;
    }

    public sealed record Counts(int Chapters, int Read, int Pages, int Bookmarks, int Histories, int Trackers)
    {
        public static Counts operator +(Counts a, Counts b) => new(a.Chapters + b.Chapters, a.Read + b.Read, a.Pages + b.Pages, a.Bookmarks + b.Bookmarks, a.Histories + b.Histories, a.Trackers + b.Trackers);
    }

    public static Counts CheckNothingIsLost(LegacyMessage backup, MergeGraph graph)
    {
        var untouched = graph.Retired.Concat(graph.Quarantine.SelectMany(group => group.Records)).ToList();
        var whole = untouched.Select(record => record.ToTree().Canonical()).ToHashSet();
        var origins = graph.Titles.SelectMany(title => title.Origins).ToDictionary(origin => origin.Key);
        var wrapped = graph.Titles.Where(title => title.Wrapper is not null).ToDictionary(title => title.Wrapper!.Key);
        var kept = graph.Titles.SelectMany(title => title.TrackerRecords).Select(tracker => (tracker.From, tracker.Record.ToTree().Canonical())).ToHashSet();
        var counts = new Counts(0, 0, 0, 0, 0, 0);
        foreach (var record in backup.Messages("backupManga"))
        {
            var key = OriginKey.Of(record);
            var chapters = record.Messages("chapters");
            var history = record.Messages("history");
            counts += new Counts(chapters.Count, chapters.Count(row => row.Flag("read")), chapters.Count(row => row.Whole("lastPageRead") != 0),
                chapters.Count(row => row.Flag("bookmark")), history.Count, record.Messages("tracking").Count);
            if (whole.Contains(record.ToTree().Canonical())) continue;
            Assert.All(record.Messages("tracking"), tracker => Assert.Contains((key, tracker.ToTree().Canonical()), kept));
            if (key.Source == OriginKey.MergedSource)
            {
                var recovery = wrapped[key].Recovery.ToDictionary(entry => entry.Url);
                Assert.All(chapters, row => Assert.Contains(recovery[row.Text("url")].Chapters, row.SameAs));
                Assert.All(history, row => Assert.Contains(recovery[row.Text("url")].History, row.SameAs));
                continue;
            }
            var releases = origins[key].Releases.ToDictionary(release => release.Url);
            foreach (var row in chapters)
            {
                var release = releases[row.Text("url")];
                Assert.True(!row.Flag("read") || release.Chapter.Flag("read"));
                Assert.True(!row.Flag("bookmark") || release.Chapter.Flag("bookmark"));
                Assert.True((row.Flag("read"), row.Whole("lastPageRead")).CompareTo((release.Chapter.Flag("read"), release.Chapter.Whole("lastPageRead"))) <= 0);
                Assert.True(row.SameAs(release.Chapter) || release.ChapterVariants.Any(row.SameAs));
            }
            foreach (var row in history)
            {
                if (!releases.TryGetValue(row.Text("url"), out var release))
                {
                    Assert.Contains(origins[key].OrphanHistory, row.SameAs);
                    continue;
                }
                Assert.True(release.History!.Whole("lastRead") >= row.Whole("lastRead") && release.History.Whole("readDuration") >= row.Whole("readDuration"));
                Assert.True(row.SameAs(release.History) || release.HistoryVariants.Any(row.SameAs));
            }
        }
        return counts;
    }

    public static void CheckLibrary(LegacyMessage backup, MergeGraph graph)
    {
        var before = backup.Messages("backupManga").Where(record => record.Flag("favorite")).Select(OriginKey.Of).Distinct().Count();
        var after = graph.Titles.Count(title => title.State.Flag("favorite"))
            + graph.Retired.Concat(graph.Quarantine.SelectMany(group => group.Records)).Where(record => record.Flag("favorite")).Select(OriginKey.Of).Distinct().Count();
        Assert.True(after <= before);
        Assert.DoesNotContain(graph.Titles, title => title.Origins.Any(origin => origin.Key.Source == OriginKey.MergedSource));
        var keys = graph.Titles.SelectMany(title => title.Origins).Select(origin => origin.Key).ToList();
        Assert.Equal(keys.Count, keys.Distinct().Count());
    }

    public static void CheckOldAppsRead(MergeGraph graph, LegacyMessage projected)
    {
        var records = projected.Messages("backupManga").ToLookup(OriginKey.Of);
        foreach (var title in graph.Titles)
        {
            foreach (var origin in title.Origins.Where(origin => records.Contains(origin.Key)))
            {
                var record = Assert.Single(records[origin.Key]);
                Assert.Equal(origin.Releases.Select(release => release.Chapter.ToTree().Canonical()), record.Messages("chapters").Select(row => row.ToTree().Canonical()));
                Assert.Equal(title.NeedsParent ? false : title.State.Flag("favorite"), record.Flag("favorite"));
            }
            if (title.NeedsParent) Assert.Single(records[title.ParentKey]);
        }
    }
}
