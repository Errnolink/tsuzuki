using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Tsuzuki.Presentation;
using Size = Windows.Foundation.Size;
using Rect = Windows.Foundation.Rect;

namespace Tsuzuki.App.Design;

public sealed class TileLayout : VirtualizingLayout
{
    public static double Spacing => Tz.Layout.GridGap;
    public static double RowSpacing => Tz.Layout.GridRowGap;
    public static double TextBlockHeight =>
        Tz.Space.Compact + Tz.TitleHeight + Tz.Type.CaptionLine * Tz.TextScale + Tz.Space.Hairline * 2;
    private const double FallbackWindowHeight = 800;

    private MasonryPlan plan = MasonryPlan.Empty;
    private double[] applied = [];
    private int ratioVersion;
    private int appliedVersion = -1;
    private bool fullPending = true;
    private double lastWidth = -1;
    private double lastSetting = -1;
    private int lastCount = -1;
    private (int First, int Last) range = (0, -1);
    private readonly Dictionary<int, UIElement> realizedElements = [];

    public double TileWidthSetting { get; set; } = 168;

    public bool Titles { get; set; } = true;

    public double TextHeight => Titles ? TextBlockHeight : Tz.Size.GlyphBox;

    public Func<int, double>? RatioAt { get; set; }

    public Action<UIElement, double>? Shape { get; set; }

    public MasonryPlan Plan => plan;

    public int Columns => plan.Columns;

    public void InvalidateRatios()
    {
        // Titled rows never change their geometry when an image loads.
        if (Titles) return;
        ratioVersion++;
        InvalidateMeasure();
    }

    public void InvalidateFull()
    {
        fullPending = true;
        InvalidateMeasure();
    }

    private double RatioFor(int index) =>
        Titles ? TileLayoutMath.DefaultCoverRatio : TileLayoutMath.GridRatio(RatioAt?.Invoke(index), Titles);

    protected override Size MeasureOverride(VirtualizingLayoutContext context, Size availableSize)
    {
        var count = context.ItemCount;
        var rect = context.RealizationRect;
        var width = double.IsFinite(availableSize.Width) && availableSize.Width > 0 ? availableSize.Width : 0;
        if (count == 0 || width <= 0)
        {
            plan = MasonryPlan.Empty;
            applied = [];
            range = (0, -1);
            realizedElements.Clear();
            fullPending = true;
            lastCount = -1;
            return new Size(0, 0);
        }
        RebuildPlan(width, count, rect);
        var window = RealizationWindow(rect);
        range = plan.IndexRangeIntersecting(window.Top, window.Height);
        var passElements = new Dictionary<int, UIElement>();
        if (range.First <= range.Last)
        {
            for (var i = range.First; i <= range.Last; i++)
            {
                var element = context.GetOrCreateElementAt(i);
                passElements[i] = element;
                Shape?.Invoke(element, (plan.Cells[i].Height - TextHeight) / plan.TileWidth);
                element.Measure(new Size(plan.TileWidth, plan.Cells[i].Height));
            }
        }
        realizedElements.Clear();
        foreach (var pair in passElements)
        {
            realizedElements[pair.Key] = pair.Value;
        }
        return new Size(plan.Columns * (plan.TileWidth + Spacing), plan.ExtentHeight);
    }

    protected override Size ArrangeOverride(VirtualizingLayoutContext context, Size finalSize)
    {
        foreach (var (index, element) in realizedElements)
        {
            if (index < plan.Cells.Count)
            {
                element.Arrange(plan.Cells[index]);
            }
        }
        return finalSize;
    }

    private void RebuildPlan(double width, int count, Rect rect)
    {
        var metricsChanged = plan == MasonryPlan.Empty || count != lastCount
            || Math.Abs(width - lastWidth) >= 0.5 || Math.Abs(TileWidthSetting - lastSetting) >= 0.5;
        if (fullPending || metricsChanged)
        {
            applied = new double[count];
            for (var i = 0; i < count; i++)
            {
                applied[i] = RatioFor(i);
            }
            plan = TileLayoutMath.Masonry(applied, width, TileWidthSetting * Tz.Layout.GridCellScale, Spacing, RowSpacing, TextHeight);
            fullPending = false;
            appliedVersion = ratioVersion;
        }
        else if (ratioVersion != appliedVersion)
        {
            var current = new double[count];
            for (var i = 0; i < count; i++)
            {
                current[i] = RatioFor(i);
            }
            var keepThrough = LastVisibleIndex(rect);
            applied = TileLayoutMath.LateRatios(applied, current, keepThrough);
            plan = TileLayoutMath.Masonry(applied, width, TileWidthSetting * Tz.Layout.GridCellScale, Spacing, RowSpacing, TextHeight);
            appliedVersion = ratioVersion;
        }
        lastCount = count;
        lastWidth = width;
        lastSetting = TileWidthSetting;
    }

    private int LastVisibleIndex(Rect rect)
    {
        if (!double.IsFinite(rect.Y) || !double.IsFinite(rect.Height) || rect.Height <= 0)
        {
            return -1;
        }
        var top = Math.Max(0, rect.Y);
        return plan.IndexRangeIntersecting(top, rect.Height).Last;
    }

    private (double Top, double Height) RealizationWindow(Rect rect)
    {
        var height = double.IsFinite(rect.Height) && rect.Height > 0 ? rect.Height : FallbackWindowHeight;
        var top = double.IsFinite(rect.Y) && rect.Y > 0 ? rect.Y : 0;
        return (top - height, height * 3);
    }
}
