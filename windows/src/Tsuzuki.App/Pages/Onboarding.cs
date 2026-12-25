using Microsoft.UI.Text;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Tsuzuki.App.Design;

namespace Tsuzuki.App.Pages;

public static class Onboarding
{
    private static T Res<T>(string key) => (T)Application.Current.Resources[key];

    public static void Show()
    {
        var root = new StackPanel { MaxWidth = Tz.Measure.Sheet, Spacing = 0 };
        var mark = new StackPanel { Orientation = Orientation.Horizontal, Spacing = Tz.Space.Medium, Margin = new Thickness(0, 0, 0, Tz.Space.Large) };
        mark.Children.Add(new TextBlock { Text = "続き", FontFamily = Res<FontFamily>("TzMinchoFont"), FontSize = Tz.Icon.Empty, FontWeight = FontWeights.SemiBold, VerticalAlignment = VerticalAlignment.Center });
        mark.Children.Add(new Border { Width = Tz.Size.Progress, Height = Tz.Size.ControlSmall, CornerRadius = Design.Tz.Radius("TzHairlineRadius"), Background = Design.Theme.Brush("TzAccent"), VerticalAlignment = VerticalAlignment.Center });
        mark.Children.Add(new TextBlock { Text = "tsuzuki", FontSize = Tz.Type.Body, CharacterSpacing = 240, Foreground = Design.Theme.Brush("TzTextSecondary"), VerticalAlignment = VerticalAlignment.Center });
        root.Children.Add(mark);
        root.Children.Add(new TextBlock { Text = "Welcome to Tsuzuki", Style = Res<Style>("TzLargeTitle"), TextWrapping = TextWrapping.Wrap });
        root.Children.Add(new TextBlock
        {
            Text = "How do you want to start?",
            Style = Res<Style>("TzSecondary"),
            TextWrapping = TextWrapping.Wrap,
            Margin = new Thickness(0, Tz.Space.Small, 0, Tz.Space.Section),
        });

        var options = new StackPanel { Spacing = Tz.Space.Small };
        options.Children.Add(Option(Icons.Compass, "Find something to read", "MangaDex and Weeb Central are ready. Add more sources whenever you like.", true, async () =>
        {
            Finish();
            await App.MainWindow.CloseSheetAsync();
            await App.MainWindow.NavigateRootAsync("browse");
        }));
        options.Children.Add(Option(Icons.Upload, "Import backup", "From Tsuzuki, Mihon, Komikku or Neko (.tachibk).", false, async () =>
        {
            Finish();
            await App.MainWindow.CloseSheetAsync();
            await SettingsPage.RestoreAsync();
        }));
        options.Children.Add(Option(Icons.Smartphone, "Sync with Tsuzuki on Android", "Shares your library and your page over Wi-Fi.", false, async () =>
        {
            Finish();
            await App.MainWindow.CloseSheetAsync();
            DevicesPage.Open();
        }));
        root.Children.Add(options);
        App.MainWindow.ShowSheet(root);
        App.MainWindow.SheetClosed += OnClosed;

        static void OnClosed(object? sender, EventArgs e)
        {
            App.MainWindow.SheetClosed -= OnClosed;
            Finish();
        }
    }

    private static void Finish()
    {
        if (!Services.Settings.OnboardingDone)
        {
            Services.Settings.OnboardingDone = true;
            Services.Settings.Save();
        }
    }

    private static Button Option(string glyph, string title, string body, bool primary, Func<Task> action)
    {
        var grid = new Grid { ColumnSpacing = Tz.Space.Large, Padding = new Thickness(Tz.Space.Large, Tz.Space.Medium, Tz.Space.Large, Tz.Space.Medium) };
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        grid.Children.Add(new Border
        {
            Width = Tz.Size.Action,
            Height = Tz.Size.Action,
            CornerRadius = Design.Tz.Radius("TzPillRadius"),
            Background = Design.Theme.Brush(primary ? "TzAccent" : "TzAccentSoft"),
            Child = new FontIcon { Glyph = glyph, FontFamily = Res<FontFamily>("TzIconFont"), FontSize = Tz.Icon.Large, Foreground = Design.Theme.Brush(primary ? "TzOnAccent" : "TzAccent") },
        });
        var text = new StackPanel { VerticalAlignment = VerticalAlignment.Center, Spacing = Tz.Space.Tiny };
        text.Children.Add(new TextBlock { Text = title, Style = Res<Style>("TzBodyStrong"), FontSize = Tz.Type.Body });
        text.Children.Add(new TextBlock { Text = body, Style = Res<Style>("TzCaption"), TextWrapping = TextWrapping.Wrap });
        Grid.SetColumn(text, 1);
        grid.Children.Add(text);
        var chevron = new FontIcon { Glyph = Icons.ChevronRight, FontFamily = Res<FontFamily>("TzIconFont"), FontSize = Tz.Icon.Large, Foreground = Design.Theme.Brush("TzTextSecondary") };
        Grid.SetColumn(chevron, 2);
        grid.Children.Add(chevron);
        var button = new Button
        {
            Style = Res<Style>("TzRowButton"),
            CornerRadius = Res<CornerRadius>("TzCardRadius"),
            Background = Design.Theme.Brush("TzCardBackground"),
            BorderBrush = Design.Theme.Brush("TzStroke"),
            BorderThickness = new Thickness(Tz.Space.Hairline),
            Content = grid,
        };
        button.Click += (_, _) => _ = Log.Guard("onboarding", action);
        return button;
    }
}
