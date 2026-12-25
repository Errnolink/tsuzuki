using Tsuzuki.Core.Reader;
using Tsuzuki.Presentation;
using Xunit;

namespace Tsuzuki.Presentation.Tests;

public class ReaderNavigationTests
{
    [Fact]
    public void Film_pairs_match_cover_landscape_and_reading_direction()
    {
        var planner = new ReaderSpreadPlanner(8, true, false, i => i == 4);
        var items = FilmItem.Build(8, planner, true);
        Assert.Equal(new[] { 0, 1, 3, 4, 5, 7 }, items.Select(i => i.First));
        Assert.Equal((2, (int?)1), (items[1].Left, items[1].Right));
        Assert.Null(items[3].Right);
        Assert.Equal(1, FilmItem.Build(8, planner, false)[1].Left);
        Assert.All(FilmItem.Build(8, null, true), item => Assert.Null(item.Second));
    }

    [Theory]
    [InlineData(2, 8)]
    [InlineData(500, 350)]
    [InlineData(998, 692)]
    public void Preview_stays_inside_either_edge(double anchor, double start) =>
        Assert.Equal(start, ReaderNavigation.PreviewStart(anchor, 300, 1000, 8));

    [Theory]
    [InlineData(640, 200, 170, 216)]
    [InlineData(640, 44, 160, 296)]
    [InlineData(1280, 200, 180, 480)]
    [InlineData(1725, 44, 180, 480)]
    public void Search_clears_both_edges(double width, double pane, double title, double expected) =>
        Assert.Equal(expected, ReaderNavigation.SearchWidth(width, pane, title, 140));

    [Fact]
    public void Drag_keeps_its_estimates_across_a_join_until_release()
    {
        var sizes = new Dictionary<int, double> { [0] = 2, [2] = 4 };
        var drag = new StripMap(3, sizes);
        sizes[1] = 5;
        Assert.Equal(3.225, drag.Offset(.5, 1), 5);
        Assert.Equal(1, drag.Page(3.225));
        Assert.Equal(2, drag.Page(3.5));
        Assert.Equal(1, drag.Fraction(7, 1));
        Assert.Equal(10, new StripMap(3, sizes).Offset(1, 1));
        Assert.Equal(0, drag.Offset(1, 8));
    }
}
