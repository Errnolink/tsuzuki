using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Media;
using Tsuzuki.Presentation.Style;

namespace Tsuzuki.App.Design;

public static class Tz
{
    public static TsuzukiStyle Style => CurrentStyle.Style;
    public static SpaceTokens Space => Style.Space;
    public static CornerTokens Corner => Style.Corner;
    public static TypeTokens Type => Style.Type;

    // WinUI scales text automatically, but not the fixed space allocated to it.
    private static readonly Windows.UI.ViewManagement.UISettings WindowsSettings = new();
#if TSUZUKI_DEV
    internal static double RenderScale { get; } = DevHarness.Current is { RenderOutput: not null } run
        && run.RenderOnly.Contains("text-200") ? 2 : 1;
#else
    internal const double RenderScale = 1;
#endif
    internal static double TextScale => WindowsSettings.TextScaleFactor * RenderScale;
    internal static int TitleLines => TextScale > 1 ? 2 : Layout.TileTitleLines;
    internal static double TitleHeight => Type.SmallLine * TitleLines * TextScale;
    public static IconTokens Icon => Style.Icon;
    public static SizeTokens Size => Style.Size;
    public static MeasureTokens Measure => Style.Measure;
    public static LayoutSlots Layout => Style.Layout;

    public static CornerRadius Radius(string key) => (CornerRadius)Application.Current.Resources[key];

    public static Brush Floating => (Brush)Application.Current.Resources[Style.Surface.Floating == Material.Glass
        ? "AcrylicInAppFillColorDefaultBrush"
        : "SolidBackgroundFillColorBaseBrush"];

    public static double EndCoverHeight => Measure.Tiny * 1.5;

    public static Thickness HeaderGap => new(0, (Type.PageLine - Size.PageBar) / 2, 0, Space.Small);

    public static Thickness MessageGap => new(0, Space.Block, 0, 0);

    public static Thickness Edge(double horizontal, double vertical) => new(horizontal, vertical, horizontal, vertical);

    public static Thickness Sides(double left, double top, double right, double bottom) => new(left, top, right, bottom);
}
