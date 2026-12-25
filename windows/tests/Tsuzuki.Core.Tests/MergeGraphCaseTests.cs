using Xunit;
using Tsuzuki.Core.Merging.Graph;
using static Tsuzuki.Core.Tests.MergeGraphBooks;

namespace Tsuzuki.Core.Tests;

public class MergeGraphCaseTests(ITestOutputHelper output)
{
    public static TheoryData<string> Names => [.. Cases];

    [Theory, MemberData(nameof(Names))]
    public void OldBackupBecomesTheSharedGraph(string name)
    {
        Assert.Equal(Comparable(Json(name, "graph")), Comparable(MergeConverter.Convert(Legacy(name)).ToTree()));
        Assert.Equal(Comparable(Json(name, "graph")), Comparable(MergeConverter.Convert(Packed(name)).ToTree()));
    }

    [Theory, MemberData(nameof(Names))]
    public void SharedGraphBecomesTheOldShape(string name)
    {
        var result = OldShape.Project(MergeGraph.FromTree(Json(name, "graph")));
        Assert.Empty(result.Blocked);
        Assert.Equal(Comparable(Json(name, "back")), Comparable(result.Backup));
        Assert.Equal(Comparable(Json(name, "back")), Comparable(OverTheWire(result.Backup)));
    }

    [Theory, MemberData(nameof(Names))]
    public void OldShapeBecomesTheSameGraphAgain(string name)
    {
        Assert.Equal(Comparable(Json(name, "graph")), Comparable(MergeConverter.Convert(LegacyMessage.FromTree(MessageShape.Backup, Json(name, "back"))).ToTree()));
        CheckSecondRound(Packed(name));
    }

    [Theory, MemberData(nameof(Names))]
    public void PackedFileSaysTheSameAsTheText(string name)
    {
        Assert.Equal(Comparable(Legacy(name)), Comparable(Packed(name)));
        Assert.Equal(Comparable(Packed(name)), Comparable(OverTheWire(Packed(name))));
    }

    [Fact]
    public void EveryMarkOfTheCasesIsAccountedFor()
    {
        var total = new Counts(0, 0, 0, 0, 0, 0);
        foreach (var name in Cases)
        {
            var backup = Packed(name);
            var graph = MergeConverter.Convert(backup);
            total += CheckNothingIsLost(backup, graph);
            CheckNothingIsLost(backup, MergeConverter.Convert(OverTheWire(OldShape.Project(graph).Backup)));
            CheckLibrary(backup, graph);
            CheckOldAppsRead(graph, OldShape.Project(graph).Backup);
        }
        output.WriteLine($"Cases {Cases.Count()}: {total}");
        Assert.True(total is { Read: > 0, Pages: > 0, Bookmarks: > 0, Histories: > 0, Trackers: > 0 });
    }
}
