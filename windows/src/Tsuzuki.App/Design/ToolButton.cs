using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Controls.Primitives;
using Microsoft.UI.Xaml.Media;

namespace Tsuzuki.App.Design;

public static class ToolButton
{
    public static Button Create(string glyph, string name, string font = "TzIconFont") => Dress(new Button(), glyph, name, font);

    public static ToggleButton CreateToggle(string glyph, string name, string font = "TzIconFont") => Dress(new ToggleButton(), glyph, name, font);

    private static T Dress<T>(T button, string glyph, string name, string font) where T : ButtonBase
    {
        var resources = Application.Current.Resources;
        button.Style = (Style)resources["TzIconButton"];
        button.Content = new FontIcon { Glyph = glyph, FontFamily = (FontFamily)resources[font], FontSize = Tz.Icon.Medium };
        button.VerticalAlignment = VerticalAlignment.Center;
        AutomationProperties.SetName(button, name);
        ToolTipService.SetToolTip(button, name);
        return button;
    }
}
