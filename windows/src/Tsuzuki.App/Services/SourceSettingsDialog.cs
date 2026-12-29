using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Tsuzuki.App.Design;
using Tsuzuki.Core.Extensions;

namespace Tsuzuki.App;

public static class SourceSettingsDialog
{
    public static async Task<bool> ShowAsync(JvmSource source)
    {
        IReadOnlyList<SourceSetting> settings;
        try
        {
            settings = await source.GetSettingsAsync();
        }
        catch (Exception e) when (e is HttpRequestException or ExtensionHostException or IOException or InvalidDataException)
        {
            Toasts.Show($"Couldn't open the settings of {source.Name}", e.Message, Icons.Alert);
            return false;
        }
        if (settings.Count == 0)
        {
            Toasts.Show($"{source.Name} has nothing to set", null, Icons.Info);
            return false;
        }
        var panel = new StackPanel { Spacing = Tz.Space.Large, Margin = new Thickness(0, 0, Tz.Space.Large, 0) };
        var read = new Dictionary<string, Func<IReadOnlyList<string>>>();
        foreach (var setting in settings)
        {
            panel.Children.Add(Field(setting, out var value));
            read[setting.Key] = value;
        }
        var problem = new TextBlock { TextWrapping = TextWrapping.Wrap, Foreground = Theme.Brush("TzDanger"), Margin = new Thickness(0, Tz.Space.Medium, 0, 0), Visibility = Visibility.Collapsed };
        AutomationProperties.SetLiveSetting(problem, Microsoft.UI.Xaml.Automation.Peers.AutomationLiveSetting.Assertive);
        var dialog = new ContentDialog
        {
            Title = $"{source.Name} settings",
            Content = new StackPanel { Children = { new ScrollViewer { Content = panel, MaxHeight = Tz.Measure.Panel }, problem } },
            PrimaryButtonText = "Save",
            CloseButtonText = "Cancel",
            DefaultButton = ContentDialogButton.Primary,
        };
        var stored = settings.ToDictionary(s => s.Key, s => s.Chosen);
        var saved = false;
        dialog.PrimaryButtonClick += async (_, e) =>
        {
            var deferral = e.GetDeferral();
            dialog.IsPrimaryButtonEnabled = false;
            try
            {
                var changed = read
                    .Select(r => (r.Key, Now: r.Value()))
                    .Where(r => !r.Now.ToHashSet().SetEquals(stored[r.Key]))
                    .ToDictionary(r => r.Key, r => r.Now);
                if (changed.Count == 0)
                {
                    return;
                }
                var refused = await source.SaveSettingsAsync(changed);
                foreach (var (key, now) in changed.Where(c => !refused.Contains(c.Key)))
                {
                    stored[key] = now;
                    saved = true;
                }
                if (refused.Count > 0)
                {
                    e.Cancel = true;
                    problem.Text = $"{source.Name} didn't accept: {string.Join(", ", settings.Where(s => refused.Contains(s.Key)).Select(s => s.Label))}";
                    problem.Visibility = Visibility.Visible;
                }
            }
            catch (Exception failure) when (failure is HttpRequestException or ExtensionHostException or IOException or InvalidDataException)
            {
                e.Cancel = true;
                problem.Text = "Not saved. " + failure.Message;
                problem.Visibility = Visibility.Visible;
            }
            finally
            {
                dialog.IsPrimaryButtonEnabled = true;
                deferral.Complete();
            }
        };
        await Dialogs.ShowAsync(dialog);
        return saved;
    }

    private static FrameworkElement Field(SourceSetting setting, out Func<IReadOnlyList<string>> value)
    {
        var first = setting.Chosen.FirstOrDefault() ?? string.Empty;
        FrameworkElement control;
        switch (setting.Kind)
        {
            case SourceSettingKind.Toggle:
                var toggle = new ToggleSwitch { Header = setting.Label, IsOn = first == "true", OnContent = string.Empty, OffContent = string.Empty };
                value = () => [toggle.IsOn ? "true" : "false"];
                control = toggle;
                break;
            case SourceSettingKind.Multi:
                var boxes = setting.Options.Select(o => new CheckBox { Content = o.Label, Tag = o.Value, IsChecked = setting.Chosen.Contains(o.Value) }).ToList();
                var group = new StackPanel { Children = { new TextBlock { Text = setting.Label } } };
                foreach (var box in boxes)
                {
                    group.Children.Add(box);
                }
                value = () => [.. boxes.Where(b => b.IsChecked == true).Select(b => (string)b.Tag)];
                control = group;
                break;
            case SourceSettingKind.Text when setting.Label.Contains("password", StringComparison.OrdinalIgnoreCase):
                var secret = new PasswordBox { Header = setting.Label, Password = first };
                value = () => [secret.Password];
                control = secret;
                break;
            case SourceSettingKind.Text:
                var text = new TextBox { Header = setting.Label, Text = first };
                value = () => [text.Text];
                control = text;
                break;
            default:
                var combo = new ComboBox { Header = setting.Label, ItemsSource = setting.Options.Select(o => o.Label).ToList(), HorizontalAlignment = HorizontalAlignment.Stretch };
                combo.SelectedIndex = setting.Options.ToList().FindIndex(o => o.Value == first);
                value = () => combo.SelectedIndex >= 0 ? [setting.Options[combo.SelectedIndex].Value] : setting.Chosen;
                control = combo;
                break;
        }
        AutomationProperties.SetName(control, setting.Label);
        var said = setting.Kind == SourceSettingKind.Select && setting.Options.Any(o => o.Label == setting.Summary);
        if (setting.Summary.Length == 0 || said || setting.Summary == first)
        {
            return control;
        }
        var field = new StackPanel { Spacing = Tz.Space.Tiny, Children = { control } };
        field.Children.Add(new TextBlock { Text = setting.Summary, Style = (Style)Application.Current.Resources["TzCaption"], TextWrapping = TextWrapping.Wrap });
        return field;
    }
}
