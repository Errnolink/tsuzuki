using Microsoft.UI.Xaml.Controls;
using Tsuzuki.App.Design;
using Tsuzuki.App.Pages;

namespace Tsuzuki.App;

public static class SourceLanguagesDialog
{
    public static string Label(string code) => code == "all" ? "Several languages" : ExtensionsPage.LanguageName(code);

    public static async Task<bool> ShowAsync()
    {
        if (Services.Engine is not { } engine)
        {
            return false;
        }
        var chosen = AppHost.SourceLanguages;
        var codes = engine.Sources.All.Select(s => s.Lang).Concat(chosen).Distinct(StringComparer.OrdinalIgnoreCase).OrderBy(Label, StringComparer.CurrentCulture);
        var panel = new StackPanel { Spacing = Tz.Space.XSmall };
        var boxes = codes.Select(c => new CheckBox { Content = Label(c), IsChecked = chosen.Contains(c, StringComparer.OrdinalIgnoreCase), Tag = c }).ToList();
        foreach (var box in boxes)
        {
            panel.Children.Add(box);
        }
        var dialog = new ContentDialog
        {
            Title = "Source languages",
            Content = new ScrollViewer { Content = panel, MaxHeight = Tz.Measure.Panel },
            PrimaryButtonText = "Save",
            CloseButtonText = "Cancel",
            DefaultButton = ContentDialogButton.Primary,
        };
        if (await Dialogs.ShowAsync(dialog) != ContentDialogResult.Primary)
        {
            return false;
        }
        Services.Settings.SourceLanguages = [.. boxes.Where(b => b.IsChecked == true).Select(b => (string)b.Tag)];
        Services.Settings.Save();
        AppHost.SourceLanguagesChanged();
        return true;
    }
}
