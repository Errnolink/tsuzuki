using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Controls.Primitives;
using Microsoft.UI.Xaml.Media;
using Tsuzuki.App.Design;

namespace Tsuzuki.App.Controls;

public sealed partial class SettingsCard : Grid
{
    private readonly FontIcon icon = new() { FontSize = Tz.Icon.Row, Width = Tz.Size.Badge, VerticalAlignment = VerticalAlignment.Center, Margin = new Thickness(0, 0, Tz.Space.Medium, 0), Visibility = Visibility.Collapsed };
    private readonly TextBlock header = new() { TextWrapping = TextWrapping.Wrap };
    private readonly TextBlock description = new() { TextWrapping = TextWrapping.Wrap, Visibility = Visibility.Collapsed };
    private FrameworkElement? content;
    private bool path;

    public SettingsCard()
    {
        MinHeight = Tz.Size.SettingsRow;
        Padding = new Thickness(0, Tz.Space.Compact, 0, Tz.Space.Compact);
        BorderBrush = Theme.Brush("TzStroke");
        BorderThickness = new Thickness(0, Tz.Space.Hairline, 0, 0);
        ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        icon.FontFamily = Res<FontFamily>("TzIconFont");
        icon.Foreground = Theme.Brush("TzText");
        header.Style = Res<Style>("TzBody");
        description.Style = Res<Style>("TzCaption");
        var text = new StackPanel { VerticalAlignment = VerticalAlignment.Center, Margin = new Thickness(0, Tz.Space.Tiny, 0, -Tz.Space.Tiny), Children = { header, description } };
        SetColumn(text, 1);
        Children.Add(icon);
        Children.Add(text);
    }

    public string Header
    {
        get => header.Text;
        set
        {
            header.Text = value;
            AutomationProperties.SetName(this, value);
            NameContent();
        }
    }

    public string Description
    {
        get => description.Text;
        set
        {
            description.Text = value;
            description.Visibility = string.IsNullOrEmpty(value) ? Visibility.Collapsed : Visibility.Visible;
            if (path)
            {
                ToolTipService.SetToolTip(description, value);
            }
            NameContent();
        }
    }

    public bool DescriptionSelectable
    {
        get => description.IsTextSelectionEnabled;
        set => description.IsTextSelectionEnabled = value;
    }

    public bool IsPath
    {
        get => path;
        set
        {
            path = value;
            description.IsTextSelectionEnabled = value;
            description.TextWrapping = value ? TextWrapping.NoWrap : TextWrapping.Wrap;
            description.TextTrimming = value ? TextTrimming.CharacterEllipsis : TextTrimming.None;
        }
    }

    public string? Icon
    {
        get => icon.Glyph;
        set
        {
            icon.Glyph = value ?? string.Empty;
            icon.Visibility = string.IsNullOrEmpty(value) ? Visibility.Collapsed : Visibility.Visible;
        }
    }

    public FrameworkElement? Content
    {
        get => content;
        set
        {
            if (content is not null)
            {
                Children.Remove(content);
            }
            content = value;
            if (content is null)
            {
                return;
            }
            content.VerticalAlignment = VerticalAlignment.Center;
            content.HorizontalAlignment = HorizontalAlignment.Right;
            content.Margin = new Thickness(Tz.Space.Large, 0, content is ToggleSwitch ? -Tz.Space.Medium : 0, 0);
            SetColumn(content, 2);
            Children.Add(content);
            NameContent();
        }
    }

    private void NameContent()
    {
        if (content is not Control control || string.IsNullOrEmpty(header.Text))
        {
            return;
        }
        var action = (control as ButtonBase)?.Content as string;
        AutomationProperties.SetName(control, action is null || action == header.Text ? header.Text : $"{action}, {header.Text}");
        AutomationProperties.SetHelpText(control, description.Text);
    }

    private static T Res<T>(string key) => (T)Application.Current.Resources[key];
}
