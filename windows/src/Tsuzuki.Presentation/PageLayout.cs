using Tsuzuki.Presentation.Style;

namespace Tsuzuki.Presentation;

public readonly record struct ResumeCardParts(Box Cover, Box Footer, Box Text);

public static class ResumeCardLayout
{
    private const double TallestCover = 1.65;

    public static double CoverHeight(double width, double? ratio) =>
        width * Math.Min(1 / CoverShape.Ratio(ratio), TallestCover);

    public static bool FillsWidth(double? ratio) => 1 / CoverShape.Ratio(ratio) <= TallestCover;

    public static double TextWidth(double width, SpaceTokens space) => Math.Max(0, width - 2 * space.Small);

    public static double Height(double width, double? ratio, double textHeight, SpaceTokens space) =>
        CoverHeight(width, ratio) + textHeight + 2 * FooterPadding(space);

    // A row stretches every card to the tallest one; a shorter cover gives the difference to its footer.
    public static ResumeCardParts Arrange(double width, double height, double? ratio, double textHeight, SpaceTokens space)
    {
        var cover = CoverHeight(width, ratio);
        return new(
            new Box(0, 0, width, cover),
            new Box(0, cover, width, Math.Max(0, height - cover)),
            new Box(space.Small, height - FooterPadding(space) - textHeight, TextWidth(width, space), textHeight));
    }

    private static double FooterPadding(SpaceTokens space) => space.Compact + space.XSmall;
}

public static class PageLayout
{
    public static Box CaptionButtons(double contentWidth, SizeTokens size) =>
        new(contentWidth - size.CaptionButtons, 0, size.CaptionButtons, size.CaptionHeight);

    public static Box LibraryTools(double contentWidth, double toolsWidth, TsuzukiStyle style)
    {
        var right = contentWidth - style.Space.Page(WindowClass.Classify(contentWidth));
        return new Box(right - toolsWidth, style.Space.PageTop + style.Type.PageLine, toolsWidth, style.Size.Control);
    }
}
