namespace Tsuzuki.Presentation.Style;

public sealed record TsuzukiStyle(
    string Id,
    string Name,
    SpaceTokens Space,
    CornerTokens Corner,
    TypeTokens Type,
    IconTokens Icon,
    SizeTokens Size,
    MeasureTokens Measure,
    SurfaceTokens Surface,
    LayoutSlots Layout);

public sealed record SpaceTokens
{
    public required double Hairline { get; init; }
    public required double Tiny { get; init; }
    public required double XSmall { get; init; }
    public required double Compact { get; init; }
    public required double Small { get; init; }
    public required double Medium { get; init; }
    public required double Large { get; init; }
    public required double Section { get; init; }
    public required double Block { get; init; }
    public required double ListEnd { get; init; }
    public required double PageTop { get; init; }
    public required double CoverTop { get; init; }
    public required double PageNarrow { get; init; }
    public required double PageRegular { get; init; }
    public required double PageWide { get; init; }

    public double Page(WidthClass c) => c switch
    {
        WidthClass.Narrow => PageNarrow,
        WidthClass.Wide => PageWide,
        _ => PageRegular,
    };
}

public sealed record CornerTokens
{
    public required double Base { get; init; }

    public double Hairline => Base / 5;
    public double Small => Base / 2;
    public double Control => Base * 0.75;
    public double Cover => Base;
    public double Card => Base;
    public double Floating => Base * 1.5;
    public double Round => Base * 1.25;
}

public sealed record TypeTokens
{
    public required double Micro { get; init; }
    public required double Caption { get; init; }
    public required double CaptionLine { get; init; }
    public required double Small { get; init; }
    public required double SmallLine { get; init; }
    public required double Body { get; init; }
    public required double BodyLine { get; init; }
    public required double Subtitle { get; init; }
    public required double SubtitleLine { get; init; }
    public required double Title { get; init; }
    public required double TitleLine { get; init; }
    public required double Page { get; init; }
    public required double PageLine { get; init; }
    public required double Display { get; init; }
    public required double DisplayLine { get; init; }
}

public sealed record IconTokens
{
    public required double Tiny { get; init; }
    public required double Small { get; init; }
    public required double Medium { get; init; }
    public required double Large { get; init; }
    public required double Row { get; init; }
    public required double Device { get; init; }
    public required double Empty { get; init; }
}

public sealed record SizeTokens
{
    public required double Rule { get; init; }
    public required double Progress { get; init; }
    public required double Dot { get; init; }
    public required double Mark { get; init; }
    public required double Glyph { get; init; }
    public required double GlyphBox { get; init; }
    public required double Badge { get; init; }
    public required double Chip { get; init; }
    public required double ControlSmall { get; init; }
    public required double Control { get; init; }
    public required double Field { get; init; }
    public required double Action { get; init; }
    public required double CoverAction { get; init; }
    public required double TitleBar { get; init; }
    public required double PageBar { get; init; }
    public required double StickyBar { get; init; }
    public required double NavItem { get; init; }
    public required double NavIcon { get; init; }
    public required double NavOpen { get; init; }
    public required double NavCompact { get; init; }
    public required double CaptionButtons { get; init; }
    public required double CaptionHeight { get; init; }
    public required double ReaderTop { get; init; }
    public required double FilmWidth { get; init; }
    public required double FilmHeight { get; init; }
    public required double ExplorerWidth { get; init; }
    public required double ExplorerHeight { get; init; }
    public required double SettingsRow { get; init; }
    public required double ChapterRow { get; init; }
    public required double Code { get; init; }
}

public sealed record MeasureTokens
{
    public required double Tiny { get; init; }
    public required double Short { get; init; }
    public required double Field { get; init; }
    public required double Menu { get; init; }
    public required double Panel { get; init; }
    public required double Message { get; init; }
    public required double Sheet { get; init; }
    public required double Settings { get; init; }
    public required double Text { get; init; }
    public required double List { get; init; }
}

public enum Material
{
    Solid,
    Glass,
}

public sealed record SurfaceTokens
{
    public required Material Floating { get; init; }
}

public enum FeedKind
{
    Rows,
    Shelves,
}

public sealed record LayoutSlots
{
    public required DetailsHeaderStyle TitleHeader { get; init; }
    public required FeedKind Feed { get; init; }
    public required double GridGap { get; init; }
    public required double GridRowGap { get; init; }
    public required double GridCellScale { get; init; }
    public required int TileTitleLines { get; init; }
    public required double ShelfCover { get; init; }
    public required double ShelfGap { get; init; }
    public required double RowCover { get; init; }
    public required double MiniCover { get; init; }
    public required IReadOnlyList<double> ChapterColumns { get; init; }
    public required IReadOnlyList<double> ListColumns { get; init; }

    public double RowCoverHeight => RowCover * 1.5;

    public double MiniCoverHeight => MiniCover * 1.5;
}
