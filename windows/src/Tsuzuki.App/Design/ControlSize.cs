using Microsoft.UI.Text;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Windows.UI.ViewManagement;

namespace Tsuzuki.App.Design;

/// <summary>One width per kind of place, so buttons and drop-downs in a column line up.</summary>
public static class ControlSize
{
    private const double WidestText = 1.5;

    /// <summary>The control at the end of a settings row.</summary>
    public static T Row<T>(T control) where T : FrameworkElement
    {
        control.Width = Scaled(Tz.Measure.Field);
        return Dress(control, Tz.Size.Action);
    }

    /// <summary>A button inside a list, where the title needs the room.</summary>
    public static T List<T>(T control) where T : FrameworkElement
    {
        control.MinWidth = Scaled(Tz.Measure.Tiny);
        return Dress(control, Tz.Size.Control);
    }

    private static double Scaled(double width) => width * Math.Clamp(new UISettings().TextScaleFactor, 1, WidestText);

    private static T Dress<T>(T control, double height) where T : FrameworkElement
    {
        if (control is Button or ComboBox or NumberBox)
        {
            control.MinHeight = height;
        }
        if (control is NumberBox number)
        {
            number.Padding = new Thickness(Tz.Space.Medium, Tz.Space.Compact + Tz.Space.Hairline, Tz.Space.Compact, Tz.Space.Compact);
        }
        if (control is Button button)
        {
            button.FontWeight = FontWeights.SemiBold;
        }
        return control;
    }
}
