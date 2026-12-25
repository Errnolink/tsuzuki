using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;

namespace Tsuzuki.App.Design;

public static class ColumnFit
{
    public static GridLength Length(double width) => width == 0 ? new GridLength(1, GridUnitType.Star) : new GridLength(width);

    public static void Apply(Grid grid, IReadOnlyList<double> widths, IReadOnlyList<int> droppable, bool narrow)
    {
        foreach (var column in droppable)
        {
            grid.ColumnDefinitions[column].Width = narrow ? new GridLength(0) : Length(widths[column]);
            foreach (var child in grid.Children)
            {
                if (child is FrameworkElement element && Grid.GetColumn(element) == column)
                {
                    element.Visibility = narrow ? Visibility.Collapsed : Visibility.Visible;
                }
            }
        }
    }
}
