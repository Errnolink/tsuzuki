using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Tsuzuki.App.Design;
using Windows.Foundation;

namespace Tsuzuki.App.Controls;

/// <summary>Buttons side by side, all as wide as the widest one.</summary>
public sealed partial class ButtonRow : Panel
{
    public ButtonRow(params Button[] buttons)
    {
        VerticalAlignment = VerticalAlignment.Center;
        foreach (var button in buttons)
        {
            button.Width = double.NaN;
            button.HorizontalAlignment = HorizontalAlignment.Stretch;
            button.VerticalAlignment = VerticalAlignment.Stretch;
            Children.Add(button);
        }
    }

    private List<UIElement> Shown => [.. Children.Where(c => c.Visibility == Visibility.Visible)];

    protected override Size MeasureOverride(Size availableSize)
    {
        foreach (var child in Children)
        {
            child.Measure(new Size(double.PositiveInfinity, availableSize.Height));
        }
        var shown = Shown;
        if (shown.Count == 0)
        {
            return new Size(0, 0);
        }
        var gaps = Tz.Space.Small * (shown.Count - 1);
        var width = Math.Min(shown.Max(c => c.DesiredSize.Width), Math.Max(0, (availableSize.Width - gaps) / shown.Count));
        foreach (var child in shown)
        {
            child.Measure(new Size(width, availableSize.Height));
        }
        return new Size(width * shown.Count + gaps, shown.Max(c => c.DesiredSize.Height));
    }

    protected override Size ArrangeOverride(Size finalSize)
    {
        var shown = Shown;
        var gaps = Tz.Space.Small * (shown.Count - 1);
        var width = shown.Count == 0 ? 0 : Math.Max(0, (finalSize.Width - gaps) / shown.Count);
        for (var i = 0; i < shown.Count; i++)
        {
            shown[i].Arrange(new Rect(i * (width + Tz.Space.Small), 0, width, finalSize.Height));
        }
        return finalSize;
    }
}
