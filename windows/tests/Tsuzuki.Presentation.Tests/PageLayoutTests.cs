using Tsuzuki.Presentation.Style;
using Xunit;

namespace Tsuzuki.Presentation.Tests;

public sealed class PageLayoutTests
{
    private static readonly TsuzukiStyle Style = CurrentStyle.Style;
    private static readonly double?[] Ratios = [null, 0.45, 0.62, 2.0 / 3, 0.72, 1, 1.8];

    private static double CardWidth(double contentWidth)
    {
        var available = contentWidth - 2 * Style.Space.Page(WindowClass.Classify(contentWidth));
        return ReaderNavigation.ShelfWidth(available, Style.Layout.ShelfCover, Style.Layout.ShelfGap);
    }

    [Theory]
    [InlineData(592)]
    [InlineData(812)]
    [InlineData(1058)]
    [InlineData(1503)]
    public void Every_card_in_a_row_is_one_shape_whatever_its_cover(double contentWidth)
    {
        var width = CardWidth(contentWidth);
        var text = 2 * Style.Type.CaptionLine + Style.Space.Tiny;
        var row = Ratios.Max(r => ResumeCardLayout.Height(width, r, text, Style.Space));

        foreach (var ratio in Ratios)
        {
            var card = ResumeCardLayout.Arrange(width, row, ratio, text, Style.Space);
            Assert.Equal(width, card.Cover.Width);
            Assert.Equal(card.Cover.Width, card.Footer.Width);
            Assert.Equal(card.Cover.X, card.Footer.X);
            Assert.Equal(card.Cover.Bottom, card.Footer.Y);
            Assert.Equal(row, card.Footer.Bottom, 6);
        }
    }

    [Theory]
    [InlineData(1)]
    [InlineData(1.5)]
    [InlineData(2)]
    public void Footer_text_fits_on_the_smallest_card_at_any_text_size(double textScale)
    {
        var width = Enumerable.Range(0, 200).Min(i => CardWidth(592 + i * 10));
        // One title line and a chapter line that has wrapped once.
        var text = 3 * Style.Type.CaptionLine * textScale + Style.Space.Tiny;

        foreach (var ratio in Ratios)
        {
            var height = ResumeCardLayout.Height(width, ratio, text, Style.Space);
            var card = ResumeCardLayout.Arrange(width, height, ratio, text, Style.Space);
            Assert.True(card.Text.Y >= card.Footer.Y, $"text starts {card.Footer.Y - card.Text.Y} px inside the cover");
            Assert.True(card.Text.Bottom <= card.Footer.Bottom);
            Assert.True(card.Text.X >= card.Footer.X && card.Text.Right <= card.Footer.Right);
            Assert.Equal(text, card.Text.Height);
        }
    }

    [Theory]
    [InlineData(592, WidthClass.Narrow)]
    [InlineData(1058, WidthClass.Regular)]
    [InlineData(1503, WidthClass.Wide)]
    public void Library_tools_stay_clear_of_the_window_buttons(double contentWidth, WidthClass expected)
    {
        Assert.Equal(expected, WindowClass.Classify(contentWidth));
        var tools = PageLayout.LibraryTools(contentWidth, 3 * Style.Size.Control, Style);
        var window = PageLayout.CaptionButtons(contentWidth, Style.Size);

        Assert.True(tools.Y >= window.Bottom, $"tools start at {tools.Y}, window buttons end at {window.Bottom}");
        Assert.True(tools.X >= Style.Space.Page(expected));
        Assert.True(tools.Right <= contentWidth);
    }
}
