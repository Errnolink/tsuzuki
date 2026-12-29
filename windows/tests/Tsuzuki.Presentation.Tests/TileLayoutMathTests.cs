using Tsuzuki.Presentation;
using Xunit;

namespace Tsuzuki.Presentation.Tests;

public sealed class TileLayoutMathTests
{
    private const double Spacing = 16;
    private const double TextBlockHeight = 62;
    private const double RowSpacing = 24;

    private static void Close(double expected, double actual) =>
        Assert.True(Math.Abs(expected - actual) < 1e-6, $"{expected} != {actual}");

    private static TileMetrics Expected(double available, double setting)
    {
        var columns = Math.Max(2, (int)Math.Floor((available + Spacing) / (setting + Spacing)));
        var width = Math.Floor((available - 1) / columns) - Spacing;
        return new TileMetrics(columns, width, width + Spacing, width * 1.5 + TextBlockHeight);
    }

    [Theory]
    [InlineData(800, 140)]
    [InlineData(800, 180)]
    [InlineData(800, 220)]
    [InlineData(1308, 140)]
    [InlineData(1308, 180)]
    [InlineData(1308, 220)]
    [InlineData(1900, 140)]
    [InlineData(1900, 180)]
    [InlineData(1900, 220)]
    public void Uniform_matches_the_grid_formula(double available, double setting)
    {
        var m = TileLayoutMath.Uniform(available, setting, Spacing, TextBlockHeight);
        var expected = Expected(available, setting);

        Assert.Equal(expected.Columns, m.Columns);
        Assert.Equal(expected.TileWidth, m.TileWidth);
        Assert.Equal(expected.CellWidth, m.CellWidth);
        Assert.Equal(expected.CellHeight, m.CellHeight);
    }

    [Fact]
    public void Uniform_produces_the_grid_numbers_at_1308_and_168()
    {
        var m = TileLayoutMath.Uniform(1308, 168, Spacing, TextBlockHeight);

        Assert.Equal(7, m.Columns);
        Assert.Equal(170, m.TileWidth);
        Assert.Equal(186, m.CellWidth);
        Assert.Equal(317, m.CellHeight);
    }

    [Theory]
    [InlineData(1308, 168, 1637)]
    [InlineData(1380, 168, 200)]
    [InlineData(800, 140, 41)]
    public void Masonry_with_all_ratios_at_1_5_matches_the_uniform_grid(double available, double setting, int count)
    {
        var metrics = TileLayoutMath.Uniform(available, setting, Spacing, TextBlockHeight);
        var ratios = new double[count];
        Array.Fill(ratios, 1.5);

        var plan = TileLayoutMath.Masonry(ratios, available, setting, Spacing, RowSpacing, TextBlockHeight);

        Assert.Equal(metrics.Columns, plan.Columns);
        Assert.Equal(metrics.TileWidth, plan.TileWidth);
        var rows = (count + metrics.Columns - 1) / metrics.Columns;
        Close(rows * (metrics.CellHeight + RowSpacing), plan.ExtentHeight);
        for (var i = 0; i < count; i++)
        {
            var expected = TileLayoutMath.CellRect(i, metrics, Spacing, RowSpacing);
            var cell = plan.Cells[i];
            Close(expected.X, cell.X);
            Close(expected.Y, cell.Y);
            Close(expected.Width, cell.Width);
            Close(expected.Height, cell.Height);
        }
    }

    [Fact]
    public void A_tall_item_pushes_the_next_item_into_another_column()
    {
        var plan = TileLayoutMath.Masonry([2.2, 1.5, 1.5, 1.5, 1.5], 808, 168, Spacing, RowSpacing, TextBlockHeight);

        Assert.Equal(4, plan.Columns);
        Close(0, plan.Cells[0].X);
        Close(plan.TileWidth + Spacing, plan.Cells[1].X);
        Close(2 * (plan.TileWidth + Spacing), plan.Cells[2].X);
        Close(3 * (plan.TileWidth + Spacing), plan.Cells[3].X);
        Close(0, plan.Cells[0].Y);
        Close(0, plan.Cells[1].Y);
        Close(0, plan.Cells[2].Y);
        Close(0, plan.Cells[3].Y);
        Assert.Equal(plan.Cells[1].X, plan.Cells[4].X);
        Assert.Equal(plan.Cells[1].Y + plan.Cells[1].Height + RowSpacing, plan.Cells[4].Y);
    }

    [Fact]
    public void Ties_go_to_the_leftmost_column()
    {
        var ratios = new double[9];
        Array.Fill(ratios, 1.5);
        var plan = TileLayoutMath.Masonry(ratios, 808, 168, Spacing, RowSpacing, TextBlockHeight);

        Assert.Equal(4, plan.Columns);
        Close(0, plan.Cells[0].X);
        Close(0, plan.Cells[4].X);
        Close(0, plan.Cells[8].X);
        Close(0, plan.Cells[0].Y);
        Close(plan.Cells[0].Y + plan.Cells[0].Height + RowSpacing, plan.Cells[4].Y);
        Close(plan.Cells[4].Y + plan.Cells[4].Height + RowSpacing, plan.Cells[8].Y);
    }

    [Fact]
    public void Extent_height_equals_the_tallest_column()
    {
        var ratios = new double[] { 2.2, 1.5, 1.2, 1.8, 1.5, 1.5, 1.1 };
        var plan = TileLayoutMath.Masonry(ratios, 808, 168, Spacing, RowSpacing, TextBlockHeight);

        var tallest = 0.0;
        for (var i = 0; i < plan.Cells.Count; i++)
        {
            tallest = Math.Max(tallest, plan.Cells[i].Y + plan.Cells[i].Height);
        }
        Close(tallest + RowSpacing, plan.ExtentHeight);
    }

    [Fact]
    public void Indices_intersecting_matches_a_brute_force_scan()
    {
        var random = new Random(1234);
        var ratios = new double[500];
        for (var i = 0; i < ratios.Length; i++)
        {
            ratios[i] = 0.6 + random.NextDouble() * 1.5;
        }
        var plan = TileLayoutMath.Masonry(ratios, 1308, 168, Spacing, RowSpacing, TextBlockHeight);
        var top = 800;
        var height = 420;

        var expected = new System.Collections.Generic.SortedSet<int>();
        for (var i = 0; i < ratios.Length; i++)
        {
            var cell = plan.Cells[i];
            if (cell.Y + cell.Height >= top && cell.Y <= top + height)
            {
                expected.Add(i);
            }
        }

        var actual = plan.IndicesIntersecting(top, height).ToList();
        Assert.Equal(expected.ToList(), actual);
        var (first, last) = plan.IndexRangeIntersecting(top, height);
        Assert.Equal(expected.Min(), first);
        Assert.Equal(expected.Max(), last);
    }

    [Fact]
    public void Indices_intersecting_is_empty_outside_the_content()
    {
        var ratios = new double[30];
        Array.Fill(ratios, 1.5);
        var plan = TileLayoutMath.Masonry(ratios, 808, 168, Spacing, RowSpacing, TextBlockHeight);

        Assert.Empty(plan.IndicesIntersecting(plan.ExtentHeight + 10, 500));
        Assert.Empty(plan.IndicesIntersecting(-50, 10));
        Assert.Equal((0, -1), plan.IndexRangeIntersecting(-50, 10));
    }

    [Fact]
    public void Right_arrow_stays_on_the_last_tile_of_a_filtered_row()
    {
        var plan = TileLayoutMath.Masonry([1.5, 1.5], 1308, 168, Spacing, RowSpacing, TextBlockHeight);

        Assert.Equal(1, plan.Neighbour(0, MasonryDirection.Right));
        Assert.Equal(1, plan.Neighbour(1, MasonryDirection.Right));
    }

    [Fact]
    public void Neighbour_right_from_the_last_column_returns_the_same_index()
    {
        var ratios = new double[14];
        Array.Fill(ratios, 1.5);
        var plan = TileLayoutMath.Masonry(ratios, 808, 168, Spacing, RowSpacing, TextBlockHeight);
        var lastColumnStart = plan.Columns - 1;

        Assert.Equal(lastColumnStart, plan.Neighbour(lastColumnStart, MasonryDirection.Right));
        Assert.Equal(lastColumnStart + plan.Columns, plan.Neighbour(lastColumnStart + plan.Columns, MasonryDirection.Right));
        Assert.Equal(0, plan.Neighbour(0, MasonryDirection.Left));
    }

    [Fact]
    public void Neighbour_up_and_down_follow_the_column_and_stop_at_the_ends()
    {
        var plan = TileLayoutMath.Masonry([2.2, 1.5, 1.5, 1.5, 1.5, 1.5], 808, 168, Spacing, RowSpacing, TextBlockHeight);

        Assert.Equal(0, plan.Neighbour(0, MasonryDirection.Up));
        Assert.Equal(0, plan.Neighbour(0, MasonryDirection.Down));
        Assert.Equal(1, plan.Neighbour(1, MasonryDirection.Up));
        Assert.Equal(4, plan.Neighbour(1, MasonryDirection.Down));
        Assert.Equal(1, plan.Neighbour(4, MasonryDirection.Up));
        Assert.Equal(4, plan.Neighbour(4, MasonryDirection.Down));
        Assert.Equal(5, plan.Neighbour(2, MasonryDirection.Down));
        Assert.Equal(2, plan.Neighbour(5, MasonryDirection.Up));
        Assert.Equal(3, plan.Neighbour(3, MasonryDirection.Up));
        Assert.Equal(3, plan.Neighbour(3, MasonryDirection.Down));
    }

    [Fact]
    public void Neighbour_left_and_right_pick_the_nearest_center()
    {
        var plan = TileLayoutMath.Masonry([2.6, 1.1, 1.1, 1.5, 1.5, 1.5], 808, 168, Spacing, RowSpacing, TextBlockHeight);

        Assert.Equal(4, plan.Columns);
        double Center(int index) => plan.Cells[index].Y + plan.Cells[index].Height / 2;
        var focus = Center(0);
        var expectedRight = new[] { 1, 5 }.OrderBy(i => Math.Abs(Center(i) - focus)).First();

        Assert.Equal(expectedRight, plan.Neighbour(0, MasonryDirection.Right));
        Assert.Equal(0, plan.Neighbour(plan.Neighbour(0, MasonryDirection.Right), MasonryDirection.Left));
    }

    [Fact]
    public void A_two_thousand_item_plan_builds_within_the_time_budget()
    {
        var ratios = new double[2000];
        var random = new Random(7);
        for (var i = 0; i < ratios.Length; i++)
        {
            ratios[i] = 0.6 + random.NextDouble() * 1.5;
        }

        var watch = System.Diagnostics.Stopwatch.StartNew();
        var plan = TileLayoutMath.Masonry(ratios, 1380, 168, Spacing, RowSpacing, TextBlockHeight);
        watch.Stop();

        Assert.Equal(2000, plan.Cells.Count);
        Assert.True(watch.ElapsedMilliseconds < 20, $"build took {watch.ElapsedMilliseconds} ms");
    }

    [Fact]
    public void Late_ratios_keep_the_viewport_prefix_and_apply_the_rest()
    {
        var applied = new double[] { 1.5, 1.5, 1.5, 1.5, 1.5, 1.5 };
        var current = new double[] { 1.5, 1.5, 2.2, 1.2, 1.5, 1.8 };

        var merged = TileLayoutMath.LateRatios(applied, current, 1);

        Assert.Equal(1.5, merged[0]);
        Assert.Equal(1.5, merged[1]);
        Close(2.2, merged[2]);
        Close(1.2, merged[3]);
        Close(1.5, merged[4]);
        Close(1.8, merged[5]);
    }

    [Fact]
    public void Late_ratios_with_no_visible_prefix_take_everything_current()
    {
        var applied = new double[] { 1.5, 1.5, 1.5 };
        var current = new double[] { 2.2, 1.2, 1.8 };

        Assert.Equal(current, TileLayoutMath.LateRatios(applied, current, -1));
    }

    [Theory]
    [InlineData(null, 1.5)]
    [InlineData(1.5, 1.5)]
    [InlineData(1.25, 1.25)]
    [InlineData(3.0, 1 / 0.45)]
    [InlineData(0.2, 1 / 1.8)]
    [InlineData(-1.0, 1.5)]
    [InlineData(double.NaN, 1.5)]
    public void Cover_ratio_clamps_to_the_android_range(double? ratio, double expected)
    {
        Close(expected, TileLayoutMath.CoverRatio(ratio));
    }

    [Theory]
    [InlineData(2, 150, 300)]
    [InlineData(1.5, 200, 300)]
    [InlineData(1, 200, 200)]
    [InlineData(0.5, 200, 100)]
    public void Frames_fit_artwork_inside_the_border_and_stand_on_one_line(double ratio, double width, double height)
    {
        var frame = TileLayoutMath.FitFrame(202, 302, ratio, 1);
        Close(width, frame.Width - 2);
        Close(height, frame.Height - 2);
        Close(101, frame.X + frame.Width / 2);
        Close(302, frame.Bottom);
    }

    [Fact]
    public void Titles_line_up_in_rows_and_covers_alone_keep_their_own_shape()
    {
        double?[] shapes = [2.0, 1.0, null, 1.4, 1.5, 0.7, 1.9, 1.2];

        MasonryPlan Plan(bool titles) => TileLayoutMath.Masonry(
            [.. shapes.Select(s => TileLayoutMath.GridRatio(s, titles))], 808, 168, Spacing, RowSpacing, titles ? TextBlockHeight : 0);

        var aligned = Plan(titles: true);
        for (var i = 0; i < shapes.Length; i++)
        {
            var rowStart = i / aligned.Columns * aligned.Columns;
            Assert.Equal(aligned.Cells[rowStart].Y, aligned.Cells[i].Y, 3);
            Assert.Equal(aligned.Cells[rowStart].Height, aligned.Cells[i].Height, 3);
        }

        var covers = Plan(titles: false);
        for (var i = 0; i < shapes.Length; i++)
        {
            Assert.Equal((shapes[i] ?? 1.5) * covers.TileWidth, covers.Cells[i].Height, 3);
        }
    }
}
