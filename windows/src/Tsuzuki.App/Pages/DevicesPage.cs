using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Automation.Peers;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Media.Imaging;
using QRCoder;
using Tsuzuki.App.Design;
using Tsuzuki.App.Navigation;
using Tsuzuki.Core.Sync;

namespace Tsuzuki.App.Pages;

/// <summary>Opening this page lets a phone pair; leaving it ends that unless one is paired.</summary>
public sealed partial class DevicesPage : TzPage, ITzPage
{
    private const string KeyHint = "A new key signs out every phone";

    private readonly ScrollView scroll = new() { HorizontalScrollMode = ScrollingScrollMode.Disabled, VerticalScrollBarVisibility = ScrollingScrollBarVisibility.Auto };
    private readonly StackPanel body = new() { Spacing = Tz.Space.Section };
    private readonly InfoBar network = new() { Severity = InfoBarSeverity.Warning, IsClosable = false, Title = "Your phone can't reach this PC yet" };
    private readonly Grid columns = new() { ColumnSpacing = Tz.Space.Medium, RowSpacing = Tz.Space.Medium };
    private readonly Grid cards = new() { RowSpacing = Tz.Space.Medium };
    private readonly Image code = new() { Width = Tz.Size.Code, Height = Tz.Size.Code };
    private readonly TextBlock state = Caption(string.Empty);
    private readonly TextBlock address = new() { Style = Res<Style>("TzBody"), Foreground = Theme.Brush("TzTextSecondary"), IsTextSelectionEnabled = true, VerticalAlignment = VerticalAlignment.Center };
    private readonly TextBlock keyText = Caption(KeyHint);
    private readonly Button showKey = ToolButton.Create(Icons.Eye, "Show key");
    private readonly Border thisPc;
    private readonly Border pair;
    private bool shown;
    private bool keyShown;
    private PairingInfo? pairing;
    private int pairingRevision;
    private bool sample;

    public DevicesPage()
    {
        thisPc = BuildThisPc();
        pair = BuildPair();
        columns.Children.Add(cards);
        columns.Children.Add(pair);
        var openSettings = new Button { Content = "Network settings" };
        openSettings.Click += (_, _) => _ = Log.Guard("devices-settings", async () => await Windows.System.Launcher.LaunchUriAsync(new Uri("ms-settings:network-status")));
        network.ActionButton = openSettings;
        var title = new TextBlock { Text = "Devices", Style = Res<Style>("TzLargeTitle") };
        AutomationProperties.SetHeadingLevel(title, AutomationHeadingLevel.Level1);
        body.Children.Add(title);
        body.Children.Add(network);
        body.Children.Add(columns);
        network.Visibility = Visibility.Collapsed;
        scroll.Content = body;
        Content = scroll;
        ShowCards([]);
        App.MainWindow.Shell.ContentClassChanged += (_, _) => Arrange();
        Arrange();
        AppHost.EngineReady += (_, _) => Ui.Enqueue(DispatcherQueue, () => shown ? OpenAsync() : Task.CompletedTask, "devices-ready");
    }

    public static void Open() => _ = Log.Guard("devices-open", () => App.MainWindow.NavigateRootAsync("devices"));

    public void OnShown()
    {
        shown = true;
        _ = Log.Guard("devices-open", OpenAsync);
    }

    public void OnHidden()
    {
        shown = false;
        pairingRevision++;
        pairing = null;
        ShowKey(false);
        if (Services.Engine is { } engine)
        {
            engine.Hub.DeviceSynced -= OnSynced;
            engine.Hub.StatusChanged -= OnStatusChanged;
            _ = Log.Guard("devices-closed", () => AppHost.FollowPhoneAsync(pairing: false));
        }
    }

    /// <summary>Made-up devices, so a picture never shows this PC's address or key.</summary>
    internal async Task ShowSampleAsync(bool paired)
    {
        sample = true;
        network.Visibility = Visibility.Collapsed;
        code.Source = await QrAsync("tsuzuki://pair?sample=" + new string('0', 90));
        address.Text = "192.168.0.10:7351";
        state.Text = "Ready on this network";
        state.Foreground = Theme.Brush("TzTextSecondary");
        ShowCards(paired
            ? [new SyncDevice("a", "OnePlus 12", DateTimeOffset.Now.AddMinutes(-2).ToUnixTimeMilliseconds(), 0), new SyncDevice("b", "Galaxy Tab", DateTimeOffset.Now.AddDays(-1).ToUnixTimeMilliseconds(), 0)]
            : []);
    }

    private async Task OpenAsync()
    {
        if (sample || Services.Engine is not { } engine)
        {
            return;
        }
        engine.Hub.DeviceSynced -= OnSynced;
        engine.Hub.DeviceSynced += OnSynced;
        await AppHost.FollowPhoneAsync(pairing: true);
        if (!shown) return;
        engine.Hub.StatusChanged -= OnStatusChanged;
        engine.Hub.StatusChanged += OnStatusChanged;
        await RefreshPairingAsync();
        ShowCards(await engine.Hub.GetDevicesAsync());
    }

    private void OnStatusChanged(object? sender, EventArgs e) =>
        Ui.Enqueue(DispatcherQueue, RefreshPairingAsync, "devices-pairing");

    private async Task RefreshPairingAsync()
    {
        if (!shown || sample || Services.Engine is not { } engine) return;
        var revision = ++pairingRevision;
        var current = await Task.Run(engine.Hub.GetPairing);
        if (revision != pairingRevision) return;
        await ShowPairingAsync(current);
        if (revision == pairingRevision) await CheckNetworkAsync(new Uri(current.PrimaryUrl).Host);
    }

    private void OnSynced(object? sender, DeviceSyncedEventArgs e) => Ui.Enqueue(DispatcherQueue, RefreshDevicesAsync, "devices-render");

    private async Task RefreshDevicesAsync()
    {
        if (Services.Engine is { } engine)
        {
            ShowCards(await engine.Hub.GetDevicesAsync());
        }
    }

    private async Task CheckNetworkAsync(string host)
    {
        var revision = pairingRevision;
        var name = await Task.Run(() => NetworkCheck.PublicNetworkNameAsync(host));
        if (sample || revision != pairingRevision)
        {
            return;
        }
        network.Visibility = name is null ? Visibility.Collapsed : Visibility.Visible;
        network.IsOpen = name is not null;
        network.Message = $"Windows treats “{name}” as a public network. Set it to private, then pair.";
    }

    private async Task ShowPairingAsync(PairingInfo pairing)
    {
        if (Services.Engine is not { } engine)
        {
            return;
        }
        var revision = pairingRevision;
        var picture = await QrAsync(pairing.DeepLink);
        if (sample || revision != pairingRevision)
        {
            return;
        }
        this.pairing = pairing;
        code.Source = picture;
        address.Text = new Uri(pairing.PrimaryUrl).Authority;
        var hub = engine.Hub.Status;
        state.Text = hub.Running ? "Ready on this network" : "Sync is off: " + (hub.Error ?? "the hub isn't running.");
        state.Foreground = Theme.Brush(hub.Running ? "TzTextSecondary" : "TzDanger");
        ShowKey(keyShown);
    }

    private void ShowKey(bool on)
    {
        keyShown = on;
        keyText.Text = on && pairing is not null ? pairing.ApiKey : KeyHint;
        keyText.IsTextSelectionEnabled = on;
        ((FontIcon)showKey.Content).Glyph = on ? Icons.EyeOff : Icons.Eye;
        var label = on ? "Hide key" : "Show key";
        AutomationProperties.SetName(showKey, label);
        ToolTipService.SetToolTip(showKey, label);
    }

    private void Arrange()
    {
        var shell = App.MainWindow.Shell;
        var pad = Tz.Space.Page(shell.ContentClass);
        body.Padding = new Thickness(pad, Tz.Space.PageTop, pad, Tz.Space.ListEnd);
        body.MaxWidth = Tz.Measure.List + 2 * pad;
        body.HorizontalAlignment = HorizontalAlignment.Stretch;
        var stacked = shell.ContentClass == Tsuzuki.Presentation.WidthClass.Narrow;
        columns.ColumnDefinitions.Clear();
        columns.RowDefinitions.Clear();
        for (var i = 0; i < 2; i++)
        {
            if (stacked)
            {
                columns.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
            }
            else
            {
                columns.ColumnDefinitions.Add(new ColumnDefinition());
            }
        }
        Grid.SetColumn(pair, stacked ? 0 : 1);
        Grid.SetRow(pair, stacked ? 1 : 0);
    }

    private void ShowCards(IReadOnlyList<SyncDevice> devices)
    {
        cards.Children.Clear();
        cards.RowDefinitions.Clear();
        foreach (var device in devices.OrderByDescending(d => d.LastSeenAt))
        {
            cards.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
            var card = DeviceCard(device);
            Grid.SetRow(card, cards.Children.Count);
            cards.Children.Add(card);
        }
        if (devices.Count == 0)
        {
            cards.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
            cards.Children.Add(Card(Headed(Icons.Smartphone, "No phone paired yet", Caption("Scan the code to add one"), null)));
        }
        cards.RowDefinitions.Add(new RowDefinition());
        Grid.SetRow(thisPc, cards.Children.Count);
        cards.Children.Add(thisPc);
    }

    private Border DeviceCard(SyncDevice device)
    {
        var remove = ToolButton.Create(Icons.Unlink, "Remove " + device.Name);
        remove.Click += (_, _) => _ = Log.Guard("device-remove", async () =>
        {
            if (Services.Engine is { } engine
                && await Dialogs.ConfirmAsync($"Remove {device.Name}?", "This phone will be forgotten. To stop it connecting again, make a new key as well.", "Remove"))
            {
                await engine.Hub.RemoveDeviceAsync(device.DeviceId);
                await RefreshDevicesAsync();
            }
        });
        return Card(Headed(Icons.Smartphone, device.Name, Caption("Synced " + Format.Relative(device.LastSeenAt)), remove));
    }

    private Border BuildThisPc()
    {
        showKey.Click += (_, _) => ShowKey(!keyShown);
        keyText.TextWrapping = TextWrapping.Wrap;
        var newKey = ControlSize.List(new Button { Content = "New key" });
        newKey.Click += (_, _) => _ = Log.Guard("devices-key", async () =>
        {
            if (Services.Engine is { } engine
                && await Dialogs.ConfirmAsync("Make a new key?", "Phones paired with the old key stop syncing until you pair them again.", "Make new key"))
            {
                pairingRevision++;
                await ShowPairingAsync(await engine.Hub.RegenerateKeyAsync());
            }
        });
        var actions = new StackPanel { Orientation = Orientation.Horizontal, Spacing = Tz.Space.Small, VerticalAlignment = VerticalAlignment.Center, Children = { showKey, newKey } };
        var key = new StackPanel { VerticalAlignment = VerticalAlignment.Center, Children = { new TextBlock { Text = "Pairing key", Style = Res<Style>("TzBody") }, keyText } };

        var rows = new Grid
        {
            RowDefinitions =
            {
                new RowDefinition { Height = GridLength.Auto },
                new RowDefinition(),
                new RowDefinition(),
            },
        };
        var head = Headed(Icons.Laptop, "This PC", state, null);
        head.Margin = new Thickness(0, 0, 0, Tz.Space.Large);
        rows.Children.Add(head);
        var where = Line(new TextBlock { Text = "Address", Style = Res<Style>("TzBody"), VerticalAlignment = VerticalAlignment.Center }, address);
        Grid.SetRow(where, 1);
        rows.Children.Add(where);
        var secret = Line(key, actions);
        Grid.SetRow(secret, 2);
        rows.Children.Add(secret);
        return Card(rows);
    }

    private Border BuildPair()
    {
        var title = new TextBlock { Text = "Pair a phone", Style = Res<Style>("TzSubtitle"), HorizontalAlignment = HorizontalAlignment.Center };
        AutomationProperties.SetHeadingLevel(title, AutomationHeadingLevel.Level2);
        AutomationProperties.SetName(code, "Pairing code");
        var frame = new Border
        {
            Background = new SolidColorBrush(Microsoft.UI.Colors.White),
            CornerRadius = Design.Tz.Radius("TzCardRadius"),
            Padding = new Thickness(Tz.Space.Large),
            HorizontalAlignment = HorizontalAlignment.Center,
            Child = code,
        };
        var help = new TextBlock
        {
            Text = "In Tsuzuki on your phone, open Backup & sync and scan this code.",
            Style = Res<Style>("TzBody"),
            Foreground = Theme.Brush("TzTextSecondary"),
            TextWrapping = TextWrapping.Wrap,
            TextAlignment = TextAlignment.Center,
        };
        return Card(new StackPanel { Spacing = Tz.Space.Large, VerticalAlignment = VerticalAlignment.Center, Children = { title, frame, help } });
    }

    private static Grid Headed(string glyph, string name, TextBlock detail, FrameworkElement? trailing)
    {
        var grid = new Grid
        {
            ColumnSpacing = Tz.Space.Large,
            ColumnDefinitions = { new ColumnDefinition { Width = GridLength.Auto }, new ColumnDefinition(), new ColumnDefinition { Width = GridLength.Auto } },
        };
        grid.Children.Add(new FontIcon { Glyph = glyph, FontFamily = Res<FontFamily>("TzIconFont"), FontSize = Tz.Icon.Device, VerticalAlignment = VerticalAlignment.Center });
        var text = new StackPanel { VerticalAlignment = VerticalAlignment.Center, Children = { new TextBlock { Text = name, Style = Res<Style>("TzSubtitle"), TextTrimming = TextTrimming.CharacterEllipsis }, detail } };
        Grid.SetColumn(text, 1);
        grid.Children.Add(text);
        if (trailing is not null)
        {
            Grid.SetColumn(trailing, 2);
            grid.Children.Add(trailing);
        }
        return grid;
    }

    private static Border Line(FrameworkElement label, FrameworkElement value)
    {
        var grid = new Grid { ColumnSpacing = Tz.Space.Large, ColumnDefinitions = { new ColumnDefinition(), new ColumnDefinition { Width = GridLength.Auto } } };
        Grid.SetColumn(value, 1);
        grid.Children.Add(label);
        grid.Children.Add(value);
        return new Border { Child = grid, MinHeight = Tz.Size.SettingsRow, BorderBrush = Theme.Brush("TzStroke"), BorderThickness = new Thickness(0, Tz.Space.Hairline, 0, 0) };
    }

    private static Border Card(UIElement content) => new()
    {
        Child = content,
        Padding = new Thickness(Tz.Space.Section, Tz.Space.Large, Tz.Space.Section, Tz.Space.Large),
        CornerRadius = Design.Tz.Radius("TzCardRadius"),
        Background = Theme.Brush("TzCardBackground"),
    };

    private static TextBlock Caption(string text) => new() { Text = text, Style = Res<Style>("TzCaption"), Foreground = Theme.Brush("TzTextSecondary"), TextWrapping = TextWrapping.Wrap };

    private static T Res<T>(string key) => (T)Application.Current.Resources[key];

    private static async Task<BitmapImage> QrAsync(string text)
    {
        using var generator = new QRCodeGenerator();
        using var data = generator.CreateQrCode(text, QRCodeGenerator.ECCLevel.M);
        var png = new PngByteQRCode(data).GetGraphic(12, [16, 17, 20, 255], [255, 255, 255, 255], drawQuietZones: false);
        var bitmap = new BitmapImage();
        using var stream = new MemoryStream(png);
        await bitmap.SetSourceAsync(stream.AsRandomAccessStream());
        return bitmap;
    }
}
