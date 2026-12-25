using System.Text;
using Xunit;
using Tsuzuki.Core.Merging.Graph;
using static Tsuzuki.Core.Tests.MergeGraphBooks;

namespace Tsuzuki.Core.Tests;

public class MergeGraphExchangeTests
{
    private const long Merged = OriginKey.MergedSource;
    private static readonly OriginKey First = new(1, "/a");
    private static readonly OriginKey Second = new(2, "/b");

    private static LegacyMessage Pair() => FromText("""
        {"backupManga":[
          {"source":1,"url":"/a","title":"A","favorite":false,"chapters":[{"url":"/1","lastPageRead":3},{"url":"/1","read":true}],"history":[{"url":"/1","lastRead":5}]},
          {"source":2,"url":"/b","title":"B","favorite":false,"chapters":[{"url":"/1"}]},
          {"source":6969,"url":"/a","title":"Group","categories":[1],"customTitle":"Mine","tracking":[{"syncId":1,"mediaId":7,"lastChapterRead":2}],"mergedMangaReferences":[
            {"mangaSourceId":6969,"mangaUrl":"/a","chapterPriority":-1},
            {"mangaSourceId":1,"mangaUrl":"/a","isInfoManga":true},{"mangaSourceId":2,"mangaUrl":"/b","chapterPriority":1}]}]}
        """);

    private static LegacyMessage Sent(LegacyMessage backup) => OverTheWire(OldShape.Project(MergeConverter.Convert(backup)).Backup);

    private static LibraryTitle Only(LegacyMessage backup) => Assert.Single(MergeConverter.Convert(backup).Titles);

    [Fact]
    public void ReadingDoneInAnOldAppCounts()
    {
        var edited = Edit(Sent(Pair()), 2, "/b", record => record.Set("chapters", new List<LegacyMessage> { new LegacyMessage(MessageShape.Chapter).Set("url", "/1").Set("read", true) }));
        edited = Edit(edited, Merged, "/a", record => record.Set("tracking", new List<LegacyMessage> { new LegacyMessage(MessageShape.Tracking).Set("syncId", 1).Set("mediaId", 7L).Set("lastChapterRead", 9f) }));
        var title = Only(edited);
        Assert.True(title.Origins[1].Releases[0].Chapter.Flag("read"));
        Assert.Equal(9f, title.Trackers[0].Decimal("lastChapterRead"));
        Assert.Empty(title.Review);
        CheckSecondRound(edited);
    }

    [Fact]
    public void LowerTrackerProgressFromAnOldAppNeverLowersOurs()
    {
        var edited = Edit(Sent(Pair()), Merged, "/a", record => record.Set("tracking", new List<LegacyMessage> { new LegacyMessage(MessageShape.Tracking).Set("syncId", 1).Set("mediaId", 7L).Set("lastChapterRead", 1f) }));
        Assert.Equal(2f, Only(edited).Trackers[0].Decimal("lastChapterRead"));
        Assert.Empty(Only(edited).Review);
    }

    [Fact]
    public void ChangedNameInAnOldAppIsAQuestionNotAChange()
    {
        var title = Only(Edit(Sent(Pair()), Merged, "/a", record => record.Set("customTitle", null).Set("title", "Refreshed").Set("categories", new List<long> { 2 })));
        Assert.Equal("Mine", title.State.Text("customTitle"));
        Assert.Equal("Refreshed", title.State.Text("title"));
        Assert.Equal([2L], title.State.Items<long>("categories"));
        Assert.Equal(["peer"], title.Review);
        var conflict = Assert.Single(title.Conflicts);
        Assert.Equal(("peer:customTitle", "Mine", ""), (conflict.Field, conflict.Kept!.AsText(), conflict.Lost.AsText()));
    }

    [Fact]
    public void ListingAttachedByAnOldAppStaysItsOwnTitle()
    {
        var sent = Sent(Pair());
        var edited = Edit(sent, Merged, "/a", record => record.Set("mergedMangaReferences", record.Messages("mergedMangaReferences")
            .Append(new LegacyMessage(MessageShape.Edge).Set("mangaSourceId", 3L).Set("mangaUrl", "/c")).ToList()));
        edited.Set("backupManga", edited.Messages("backupManga").Append(new LegacyMessage(MessageShape.Manga).Set("source", 3L).Set("url", "/c").Set("title", "C").Set("favorite", false)).ToList());
        var graph = MergeConverter.Convert(edited);
        Assert.Equal([First, new OriginKey(3, "/c")], graph.Titles.Select(title => title.Owner));
        Assert.Equal("peer:edges", Assert.Single(graph.Titles[0].Conflicts).Field);
        Assert.Equal(2, graph.Titles[0].Origins.Count);
        CheckSecondRound(edited);
    }

    [Fact]
    public void ReleaseAnOldAppRemovedComesBackAsItWas()
    {
        var edited = Edit(Sent(Pair()), 1, "/a", record => record.Set("chapters", null));
        var release = Assert.Single(Only(edited).Origins[0].Releases);
        Assert.True(release.Chapter.Flag("read"));
        Assert.Equal(3, Assert.Single(release.ChapterVariants).Whole("lastPageRead"));
        Assert.Equal(5, release.History!.Whole("lastRead"));
        CheckSecondRound(edited);
    }

    [Fact]
    public void EntryAddedBesideAMemoThatIsNoObjectIsAQuestion()
    {
        var book = Edit(Pair(), 1, "/a", record => record.Set("memo", LegacyMessage.MemoFromText("no json")));
        var edited = Edit(Sent(book), 1, "/a", record => record.Set("memo",
            LegacyMessage.MemoFromText(JsonTree.Parse(LegacyMessage.MemoToText(record.Bytes("memo"))).Put("added", JsonTree.Of(1)).ToString())));
        var title = Only(edited);
        Assert.Equal("no json", LegacyMessage.MemoToText(title.Origins[0].Header!.Bytes("memo")));
        Assert.Equal("peer:memo", Assert.Single(title.Conflicts).Field);
        Assert.Equal(["peer"], title.Review);
        CheckSecondRound(edited);
    }

    [Fact]
    public void LateRecordOfAPendingPartIsAttached()
    {
        var backup = Edit(Pair(), 2, "/b", _ => null);
        Assert.Equal(OriginRole.Pending, Only(backup).Origins[1].Role);
        var sent = Sent(backup);
        sent.Set("backupManga", sent.Messages("backupManga").Append(Pair().Messages("backupManga")[1]).ToList());
        var title = Only(sent);
        Assert.Equal(OriginRole.Attached, title.Origins[1].Role);
        Assert.Equal("B", title.Origins[1].Header!.Text("title"));
        Assert.Empty(title.Review);
    }

    [Fact]
    public void LostManifestStillLeavesProgressAndTheChosenOwner()
    {
        var backup = Pair();
        var bare = Edit(Sent(backup), 1, "/a", record => record.Set("memo", null));
        Assert.Equal(First, Only(bare).Owner);
        var title = Assert.Single(MergeConverter.Convert(bare, new Dictionary<OriginKey, OriginKey> { [new(Merged, "/a")] = Second }).Titles);
        Assert.Equal(Second, title.Owner);
        Assert.True(title.Origins[1].Releases[0].Chapter.Flag("read"));
        Assert.True(title.State.Flag("favorite"));
        Assert.Equal(2f, title.Trackers[0].Decimal("lastChapterRead"));
    }

    [Fact]
    public void ManifestOnTheWrongRecordIsNotFollowedButNamesTheOwner()
    {
        var sent = Sent(Pair());
        var memo = sent.Messages("backupManga")[0].Bytes("memo");
        var moved = Edit(Edit(sent, 1, "/a", record => record.Set("memo", null)), 2, "/b", record => record.Set("memo", memo));
        var title = Only(moved);
        Assert.Equal(First, title.Owner);
        Assert.Contains(title.Conflicts, conflict => conflict.Field == "manifest" && conflict.From == Second);
        Assert.False(title.Origins[1].Header!.Has("memo"));
        CheckSecondRound(moved);
    }

    [Fact]
    public void NewerManifestAndMissingParentAreLeftAlone()
    {
        var sent = Sent(Pair());
        var newer = Edit(sent, 1, "/a", record => record.Set("memo", Encoding.UTF8.GetBytes(LegacyMessage.MemoToText(record.Bytes("memo")).Replace("\"v\":1", "\"v\":2"))));
        var group = Assert.Single(MergeConverter.Convert(newer).Quarantine);
        Assert.Equal(("newerManifest", 3), (group.Reason, group.Records.Count));
        var alone = Edit(sent, Merged, "/a", _ => null);
        group = Assert.Single(MergeConverter.Convert(alone).Quarantine);
        Assert.Equal(("parentMissing", 2), (group.Reason, group.Records.Count));
        Assert.Equal(Comparable(alone), Comparable(OldShape.Project(MergeConverter.Convert(alone)).Backup));
    }

    [Fact]
    public void ForeignMemoSurvivesTheWayThereAndBack()
    {
        foreach (var memo in new[] { "{ \"x\": 1.50 }", "[1]", "not json", "base64:/w==", "{\"x\":\"\\u00e9\"}", "{\"x\":1,\"x\":2}" })
        {
            var backup = Edit(Pair(), 1, "/a", record => record.Set("memo", LegacyMessage.MemoFromText(memo)));
            Assert.Equal(memo, LegacyMessage.MemoToText(Only(Sent(backup)).Origins[0].Header!.Bytes("memo")));
        }
        var edited = Edit(Sent(Edit(Pair(), 1, "/a", record => record.Set("memo", LegacyMessage.MemoFromText("{ \"x\": 1 }")))), 1, "/a",
            record => record.Set("memo", Encoding.UTF8.GetBytes(LegacyMessage.MemoToText(record.Bytes("memo")).Replace("\"x\":1", "\"x\":2"))));
        Assert.Equal("{\"x\":2}", LegacyMessage.MemoToText(Only(edited).Origins[0].Header!.Bytes("memo")));
    }

    private static LibraryTitle MadeHere(params OriginKey[] keys) => new()
    {
        Owner = keys[0], InfoOrigin = keys[0], State = new LegacyMessage(MessageShape.Manga).Set("title", "New").Set("categories", new List<long> { 4 }),
        Origins = [.. keys.Select((key, place) => new TitleOrigin
        {
            Key = key, Role = place == 0 ? OriginRole.Primary : OriginRole.Attached, Update = true, Priority = place,
            Header = new LegacyMessage(MessageShape.Manga).Set("source", key.Source).Set("url", key.Url).Set("title", "New"),
        })],
    };

    private static MergeGraph Graph(IReadOnlyList<LibraryTitle> titles, params LegacyMessage[] retired) => new(titles, retired, [], new(MessageShape.Backup));

    [Fact]
    public void GroupMadeInTheNewAppTravelsUnderAParentAndReturnsWithoutOne()
    {
        var graph = Graph([MadeHere(First, Second)]);
        var sent = OldShape.Project(graph);
        Assert.Empty(sent.Blocked);
        var parent = sent.Backup.Messages("backupManga")[^1];
        Assert.Equal((Merged, "/a", true, 3), (parent.Whole("source"), parent.Text("url"), parent.Flag("favorite"), parent.Messages("mergedMangaReferences").Count));
        Assert.Equal(graph.ToTree().Canonical(), MergeConverter.Convert(OverTheWire(sent.Backup)).ToTree().Canonical());
    }

    [Fact]
    public void GroupsWhoseParentAddressIsTakenAreHandedBackWhole()
    {
        var both = OldShape.Project(Graph([MadeHere(First, Second), MadeHere(new(3, "/a"), new(4, "/d"))]));
        Assert.Equal(2, both.Blocked.Count);
        Assert.Empty(both.Backup.Messages("backupManga"));
        var old = new LegacyMessage(MessageShape.Manga).Set("source", Merged).Set("url", "/a").Set("favorite", false);
        var one = OldShape.Project(Graph([MadeHere(First, Second)], old));
        Assert.Single(one.Blocked);
        Assert.Same(old, Assert.Single(one.Backup.Messages("backupManga")));
    }

    [Fact]
    public void DetachedOriginKeepsItsRecordOutsideTheOldGroup()
    {
        var title = MadeHere(First, Second, new(3, "/c"));
        var origins = title.Origins.ToArray();
        origins[2] = new TitleOrigin { Key = origins[2].Key, Role = OriginRole.Detached, Priority = 2, Header = origins[2].Header };
        var graph = Graph([new LibraryTitle { Owner = title.Owner, InfoOrigin = title.InfoOrigin, State = title.State, Origins = origins }]);
        var sent = OldShape.Project(graph).Backup;
        Assert.Equal(4, sent.Messages("backupManga").Count);
        Assert.DoesNotContain(sent.Messages("backupManga")[^1].Messages("mergedMangaReferences"), edge => edge.Text("mangaUrl") == "/c");
        Assert.Equal(graph.ToTree().Canonical(), MergeConverter.Convert(OverTheWire(sent)).ToTree().Canonical());
    }

    [Fact]
    public void DamagedFileFailsAsAWhole()
    {
        var bytes = Pair().Write();
        Assert.Throws<InvalidDataException>(() => LegacyMessage.Read(MessageShape.Backup, bytes.AsSpan(0, bytes.Length - 3)));
    }

    [Fact]
    public void AFieldInTheOldGroupFormComesBackByteForByteAndADamagedOneFailsAsAWhole()
    {
        byte[] group = [0xa3, 0x06, 0x08, 0x2a, 0x13, 0x10, 0x01, 0x14, 0xa4, 0x06];
        byte[] file = [.. Pair().Write(), .. group];
        var read = LegacyMessage.Read(MessageShape.Backup, file);
        Assert.Equal(file, read.Write());
        Assert.Equal(file, LegacyMessage.FromTree(MessageShape.Backup, JsonTree.Parse(read.ToTree().ToString()!)).Write());
        Assert.Throws<InvalidDataException>(() => LegacyMessage.Read(MessageShape.Backup, group.AsSpan(0, group.Length - 1)));
        byte[] crossed = [0xa3, 0x06, 0x13, 0xa4, 0x06];
        Assert.Throws<InvalidDataException>(() => LegacyMessage.Read(MessageShape.Backup, crossed));
    }
}
