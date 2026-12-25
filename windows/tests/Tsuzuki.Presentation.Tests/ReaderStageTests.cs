using Tsuzuki.Presentation;
using Xunit;

namespace Tsuzuki.Presentation.Tests;

public sealed class ReaderStageTests
{
    [Theory]
    [InlineData(520, 36, 44)]
    [InlineData(720, 36, 108)]
    [InlineData(1125, 36, 108)]
    public void The_whole_page_sits_between_the_bars(double height, double top, double bottom)
    {
        var fit = ReaderStage.Fit(height, top, bottom, 8);

        Assert.True(fit.Scale < 1);
        Assert.True(fit.Top >= top);
        Assert.True(fit.Top + height * fit.Scale <= height - bottom + 0.001);
    }

    [Fact]
    public void Right_to_left_reading_puts_the_next_page_on_the_left()
    {
        Assert.Equal((5, 2), ReaderStage.Neighbours(3, 4, 10, rightToLeft: true));
        Assert.Equal((2, 5), ReaderStage.Neighbours(3, 4, 10, rightToLeft: false));
    }

    [Fact]
    public void The_first_and_last_page_have_nothing_past_them()
    {
        Assert.Equal((null, 1), ReaderStage.Neighbours(0, 0, 10, rightToLeft: false));
        Assert.Equal((8, null), ReaderStage.Neighbours(9, 9, 10, rightToLeft: false));
        Assert.Equal((null, null), ReaderStage.Neighbours(0, 0, 1, rightToLeft: true));
    }

    [Theory]
    [InlineData(500)]
    [InlineData(1280)]
    [InlineData(2400)]
    public void Neighbours_never_cover_the_open_page(double pageWidth)
    {
        const double width = 1280;
        var (left, right) = ReaderStage.NeighbourEdges(width, pageWidth, neighbourLeftWidth: 450, gap: 20);
        var shown = Math.Min(width, pageWidth);

        Assert.True(left + 450 < (width - shown) / 2);
        Assert.True(right > (width + shown) / 2);
    }
}
