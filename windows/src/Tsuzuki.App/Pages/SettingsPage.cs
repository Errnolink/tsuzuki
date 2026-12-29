using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Automation.Peers;
using Microsoft.UI.Xaml.Controls;
using Tsuzuki.App.Controls;
using Tsuzuki.App.Design;
using Tsuzuki.App.Navigation;
using Tsuzuki.Core;
using Tsuzuki.Core.Backup;
using Tsuzuki.Core.Tracking;
using Tsuzuki.Core.Updates;
using Tsuzuki.Presentation;
using Windows.Storage.Pickers;

namespace Tsuzuki.App.Pages;

public sealed partial class SettingsPage : TzPage, ITzPage
{
    private readonly StackPanel body = new() { Spacing = Tz.Space.Block, HorizontalAlignment = HorizontalAlignment.Left };
    private readonly SettingsCard syncCard = new() { Icon = Icons.MonitorSmartphone, Header = "Your phone" };
    private readonly SettingsCard folderCard = new() { Icon = Icons.HardDrive, Header = "Backup folder", IsPath = true };
    private readonly SettingsCard backupNowCard = new() { Icon = Icons.Upload, Header = "Back up now" };
    private readonly SettingsCard driveCard = new() { Icon = Icons.Cloud, Header = "Back up to Google Drive", Description = $"My Drive\\{Tsuzuki.Core.AppIdentity.DriveFolder}\\Backups" };
    private readonly SettingsCard downloadFolderCard = new() { Icon = Icons.Folder, Header = "Download folder", IsPath = true };
    private readonly SettingsCard autoDownloadCard = new() { Icon = Icons.Download, Header = "Download new chapters automatically" };
    private readonly SettingsCard languagesCard = new() { Icon = Icons.Globe, Header = "Source languages" };
    private readonly SettingsCard mergeCard = new() { Icon = Icons.Merge, Header = MergeUpdateViewModel.Header, Visibility = Visibility.Collapsed };
    private readonly Button mergeButton;
    private readonly SettingsCard dataFolderCard = new() { Icon = Icons.Folder, Header = "Data folder", IsPath = true };
    private readonly ScrollView scroll = new() { HorizontalScrollMode = ScrollingScrollMode.Disabled, VerticalScrollBarVisibility = ScrollingScrollBarVisibility.Auto };
    private readonly ComboBox readerMode;
    private readonly ComboBox readerDirection;

    public double ScrollOffset
    {
        get => scroll.VerticalOffset;
        set
        {
            scroll.UpdateLayout();
            scroll.ScrollTo(0, value, new ScrollingScrollOptions(ScrollingAnimationMode.Disabled));
        }
    }

    public SettingsPage()
    {
        scroll.Content = body;
        Content = scroll;
        App.MainWindow.Shell.ContentClassChanged += (_, _) => FitWidth();
        Loaded += (_, _) => FitWidth();
        scroll.SizeChanged += (_, _) => FitWidth();

        readerMode = Choice(["Single page", "Two pages", "Long strip"], (int)Services.Settings.ReaderMode, i =>
        {
            if ((int)Services.Settings.ReaderMode == i)
            {
                return;
            }
            Services.Settings.ReaderMode = (ReaderMode)i;
            Services.Settings.Save();
        });
        readerDirection = Choice(["Right to left", "Left to right"], Services.Settings.RightToLeft ? 0 : 1, i =>
        {
            if (Services.Settings.RightToLeft == (i == 0))
            {
                return;
            }
            Services.Settings.RightToLeft = i == 0;
            Services.Settings.Save();
        });

        mergeButton = Action(MergeUpdateViewModel.Yes, () => _ = Log.Guard("settings-merge-update", MergeUpdates.AskAsync));
        MergeUpdates.Changed += () => _ = Log.Guard("settings-merge-row", RefreshMergeRowAsync);

        body.Children.Add(new TextBlock { Text = "Settings", Style = Res<Style>("TzLargeTitle") });
        foreach (var group in SettingsLayout.Groups)
        {
            var heading = new TextBlock { Text = group.Title, Style = Res<Style>("TzSubtitle"), Margin = new Thickness(0, 0, 0, Tz.Space.Small) };
            AutomationProperties.SetHeadingLevel(heading, AutomationHeadingLevel.Level2);
            var rows = new StackPanel { Children = { heading } };
            foreach (var row in group.Settings.SelectMany(Rows))
            {
                rows.Children.Add(row);
            }
            body.Children.Add(rows);
        }
    }

    private void FitWidth()
    {
        var pad = Tz.Space.Page(App.MainWindow.Shell.ContentClass);
        body.Width = Math.Min(scroll.ActualWidth, Tz.Measure.Settings + 2 * pad);
        var underWindowButtons = body.Width - pad > scroll.ActualWidth - Tz.Size.CaptionButtons;
        scroll.Margin = new Thickness(0, underWindowButtons ? Tz.Space.PageTop : 0, 0, 0);
        body.Padding = new Thickness(pad, underWindowButtons ? 0 : Tz.Space.PageTop, pad, Tz.Space.ListEnd);
    }

#pragma warning disable CS8524
    private IEnumerable<SettingsCard> Rows(SettingId setting) => setting switch
    {
        SettingId.TrackerAccounts => (Services.Engine?.Tracking.Trackers ?? []).Select(TrackerRow),
        SettingId.Theme => [new() { Icon = Icons.Sun, Header = "Theme", Description = "Changing it restarts Tsuzuki", Content = ThemeChoices() }],
        SettingId.DetailsHeader => [new() { Icon = Icons.BookOpen, Header = "Title page header", Content = DetailsHeaderChoices() }],
        SettingId.CoverSize => [new() { Icon = Icons.Grid, Header = "Cover size", Content = CoverSlider() }],
        SettingId.CheckForChapters => [new() { Icon = Icons.Clock, Header = "Look for new chapters", Description = "Not on metered connections", Content = CheckHoursChoices() }],
        SettingId.PageLayout => [new() { Icon = Icons.Columns, Header = "Default layout", Description = "Long strips open as a strip until you change that title", Content = readerMode }],
        SettingId.ReadingDirection => [new() { Icon = Icons.ArrowLeft, Header = "Default reading direction", Content = readerDirection }],
        SettingId.CoverPageAlone => [new() { Icon = Icons.BookOpen, Header = "Cover page alone", Description = "In two-page layout", Content = Toggle(Services.Settings.FirstPageAlone, on => { Services.Settings.FirstPageAlone = on; Services.Settings.Save(); }) }],
        SettingId.DataSaver => [new() { Icon = Icons.Image, Header = "Data saver", Description = "Smaller MangaDex images", Content = Toggle(Services.Settings.DataSaver, on => { Services.Settings.DataSaver = on; Services.Settings.Save(); AppHost.ApplySourceOptions(); }) }],
        SettingId.ReaderShortcuts => [new() { Icon = Icons.Keyboard, Header = "Keyboard shortcuts", Description = "Press ? in the reader" }],
        SettingId.DownloadFolder => [With(downloadFolderCard, Action("Change…", () => _ = Log.Guard("settings-download-folder", ChangeDownloadFolderAsync)))],
        SettingId.AutoDownload => [With(autoDownloadCard, Action("Choose…", () => _ = Log.Guard("settings-auto-download", ChooseAutoDownloadAsync)))],
        SettingId.DeleteAfterReading => [new() { Icon = Icons.Check, Header = "Delete after reading", Content = DeleteAfterChoices() }],
        SettingId.UnmeteredOnly => [new() { Icon = Icons.Wifi, Header = "Only on unmetered connections", Content = Toggle(Services.Settings.DownloadsUnmeteredOnly, on => { Services.Settings.DownloadsUnmeteredOnly = on; Services.Settings.Save(); AppHost.ApplySourceOptions(); }) }],
        SettingId.Extensions => [new() { Icon = Icons.Puzzle, Header = "Extensions", Content = Action("Manage", () => _ = App.MainWindow.NavigateRootAsync("extensions")) }],
        SettingId.SourceLanguages => [With(languagesCard, Action("Choose…", () => _ = Log.Guard("settings-languages", ChooseLanguagesAsync)))],
        SettingId.PhoneTrackers => !AppHost.PhonePaired ? [] : [new() { Icon = Icons.Account, Header = "Trackers on your phone", Description = "Each device signs in on its own. What you read reaches the other one through sync and is sent once." }],
        SettingId.UpdateProgress => [new() { Icon = Icons.BookOpen, Header = "Update progress after reading", Content = Toggle(Services.Settings.TrackingUpdateAfterReading, SetUpdateAfterReading) }],
        SettingId.LinkMangaDexTitles => [new() { Icon = Icons.Link, Header = "Link MangaDex titles automatically", Description = Services.AutoTrack?.Summary ?? string.Empty, Content = Toggle(Services.Settings.AutoTrackLinks, SetAutoTrackLinks) }],
        SettingId.PairPhone => [With(syncCard, Action("Manage", DevicesPage.Open))],
        SettingId.KeepSyncing => [new() { Icon = Icons.Refresh, Header = "Keep running in the tray", Description = AppHost.PhonePaired ? "For new chapters and phone sync" : "For new chapters", Content = Toggle(Services.Settings.KeepSyncing, on => { Services.Settings.KeepSyncing = on; Services.Settings.Save(); }) }],
        SettingId.StartWithWindows => [new() { Icon = Icons.Monitor, Header = "Start with Windows", Description = "Starts in the tray", Content = Toggle(Tray.StartsWithWindows, Tray.SetStartWithWindows) }],
        SettingId.BackUpNow => [With(backupNowCard, Action("Back up now", () => _ = BackupNowAsync()))],
        SettingId.BackupFolder => [With(folderCard, Action("Change…", () => _ = ChangeBackupFolderAsync()))],
        SettingId.BackupDrive => [With(driveCard, Toggle(Services.Settings.BackupDrive, on => { Services.Settings.BackupDrive = on; Services.Settings.Save(); _ = RefreshAsync(); }))],
        SettingId.DailyBackup => [new() { Icon = Icons.Clock, Header = "Daily backup", Description = "Only while Tsuzuki is open", Content = Toggle(Services.Settings.AutoBackup, on => { Services.Settings.AutoBackup = on; Services.Settings.Save(); }) }],
        SettingId.BackupsToKeep => [new() { Icon = Icons.Archive, Header = "Backups to keep", Description = "Older ones are deleted", Content = KeepCount() }],
        SettingId.RestoreBackup => [new() { Icon = Icons.RotateCcw, Header = "Restore a backup", Description = "From Tsuzuki, Mihon, Komikku or Neko", Content = Action("Restore…", () => _ = RestoreAsync()) }],
        SettingId.UpdateMergedTitles => [With(mergeCard, mergeButton)],
        SettingId.CheckForUpdates => [new() { Icon = Icons.Download, Header = "Check for updates automatically", Content = Toggle(Services.Settings.CheckForUpdates, on => { Services.Settings.CheckForUpdates = on; Services.Settings.Save(); }) }],
        SettingId.UpdateNow => [new() { Icon = Icons.Refresh, Header = "Update now", Description = "Downloads a newer version if there is one", Content = CheckNow() }],
        SettingId.AppVersion => [new() { Icon = Icons.Info, Header = "Tsuzuki for Windows", Description = "Version " + (typeof(SettingsPage).Assembly.GetName().Version?.ToString(3) ?? "0.1.0"), DescriptionSelectable = true, Content = ControlSize.Row(new ButtonRow(Link("Releases", WindowsUpdateSource.RepoUrl + "/releases"), Link("GitHub", WindowsUpdateSource.RepoUrl))) }],
        SettingId.DataFolder => [With(dataFolderCard, Action("Open folder", OpenDataFolder))],
        SettingId.MangaDexNotice => [new() { Icon = Icons.Globe, Header = "MangaDex", Description = "Provides covers and pages. Not affiliated with Tsuzuki.", Content = Link("mangadex.org", "https://mangadex.org") }],
        SettingId.IconNotice => [new() { Icon = Icons.Image, Header = "Icons", Description = "Lucide, ISC licence", Content = Link("lucide.dev", "https://lucide.dev") }],
    };
#pragma warning restore CS8524

    private static T Res<T>(string key) => (T)Application.Current.Resources[key];

    private static SettingsCard With(SettingsCard card, FrameworkElement content)
    {
        card.Content = content;
        return card;
    }

    private static Button Action(string label, Action onClick)
    {
        var button = ControlSize.Row(new Button { Content = label });
        button.Click += (_, _) => onClick();
        return button;
    }

    private static Button Link(string label, string url) => Action(label, () => _ = Windows.System.Launcher.LaunchUriAsync(new Uri(url)));

    private static ToggleSwitch Toggle(bool isOn, Action<bool> onToggle)
    {
        var toggle = new ToggleSwitch { IsOn = isOn, OnContent = string.Empty, OffContent = string.Empty, MinWidth = 0 };
        toggle.Toggled += (_, _) => onToggle(toggle.IsOn);
        return toggle;
    }

    private static ComboBox Choice(string[] labels, int selected, Action<int> onSelect)
    {
        var combo = ControlSize.Row(new ComboBox { ItemsSource = labels, SelectedIndex = selected });
        combo.SelectionChanged += (_, _) =>
        {
            if (combo.SelectedIndex >= 0)
            {
                onSelect(combo.SelectedIndex);
            }
        };
        return combo;
    }

    private static ComboBox ThemeChoices() => Choice(["System", "Light", "Dark"], (int)Services.Settings.Theme, i =>
    {
        if (i == (int)Services.Settings.Theme)
        {
            return;
        }
        Services.Settings.Theme = (ThemeChoice)i;
        Services.Settings.Save();
        _ = AppHost.SwitchThemeAsync();
    });

    private static ComboBox DetailsHeaderChoices() => Choice(["Centred cover", "Cover beside title"], (Services.Settings.TitleHeader ?? Tz.Layout.TitleHeader) == DetailsHeaderStyle.Centred ? 0 : 1, i =>
    {
        Services.Settings.TitleHeader = i == 0 ? DetailsHeaderStyle.Centred : DetailsHeaderStyle.Classic;
        Services.Settings.Save();
    });

    private static ComboBox DeleteAfterChoices() => Choice(["Never", "Right after reading", "Keep the last 1 read", "Keep the last 3 read"],
        Services.Settings.DownloadsDeleteAfterRead switch { null => 0, 0 => 1, 1 => 2, _ => 3 }, i =>
        {
            Services.Settings.DownloadsDeleteAfterRead = i switch { 0 => null, 1 => 0, 2 => 1, _ => 3 };
            Services.Settings.Save();
            AppHost.ApplySourceOptions();
        });

    private static ComboBox CheckHoursChoices()
    {
        int[] hours = [0, 6, 12, 24];
        return Choice(["Never", "Every 6 hours", "Every 12 hours", "Every day"], Math.Max(0, Array.IndexOf(hours, Services.Settings.LibraryCheckHours)), i =>
        {
            Services.Settings.LibraryCheckHours = hours[i];
            Services.Settings.Save();
        });
    }

    private static Slider CoverSlider()
    {
        var slider = ControlSize.Row(new Slider { Minimum = 130, Maximum = 230, StepFrequency = 10, Value = Services.Settings.TileWidth });
        slider.ValueChanged += (_, e) =>
        {
            Services.Settings.TileWidth = e.NewValue;
            Services.Settings.Save();
            AppHost.TileSizeChanged();
        };
        return slider;
    }

    private static NumberBox KeepCount()
    {
        var count = ControlSize.Row(new NumberBox { Value = Services.Settings.AutoBackupKeep, Minimum = 2, Maximum = 50, SpinButtonPlacementMode = NumberBoxSpinButtonPlacementMode.Compact });
        count.ValueChanged += (_, e) =>
        {
            if (!double.IsNaN(e.NewValue))
            {
                Services.Settings.AutoBackupKeep = (int)Math.Clamp(e.NewValue, 2, 50);
                Services.Settings.Save();
            }
        };
        return count;
    }

    private static Button CheckNow()
    {
        Button? check = null;
        check = Action("Check now", async () =>
        {
            check!.IsEnabled = false;
            try
            {
                await AppUpdates.CheckNowAsync();
            }
            finally
            {
                check.IsEnabled = true;
            }
        });
        return check;
    }

    private SettingsCard TrackerRow(ITracker tracker)
    {
        var card = new SettingsCard { Icon = Icons.Account, Header = tracker.Name };
        Button? sign = null;
        sign = Action(string.Empty, () => _ = Log.Guard("settings-tracker", async () =>
        {
            if (tracker.SignedIn)
            {
                tracker.Logout();
            }
            else
            {
                await TrackerSignIn.SignInAsync(XamlRoot, tracker);
            }
            Bind();
        }));
        void Bind()
        {
            sign.Content = tracker.SignedIn ? "Sign out" : "Sign in";
            card.Description = TrackerAccount.State(tracker);
        }
        card.Content = sign;
        Bind();
        return card;
    }

    private static void SetUpdateAfterReading(bool on)
    {
        Services.Settings.TrackingUpdateAfterReading = on;
        Services.Settings.Save();
        if (Services.Engine is { } engine)
        {
            engine.Tracking.UpdateAfterReading = on;
        }
    }

    private static void SetAutoTrackLinks(bool on)
    {
        Services.Settings.AutoTrackLinks = on;
        Services.Settings.Save();
        if (Services.AutoTrack is not { } linker)
        {
            return;
        }
        linker.Enabled = on;
        if (on)
        {
            AppHost.StartAutoTrack();
        }
        else
        {
            AppHost.StopAutoTrack();
        }
    }

    private static void OpenDataFolder()
    {
        if (Services.Engine is { } engine)
        {
            _ = Windows.System.Launcher.LaunchFolderPathAsync(engine.Paths.Root);
        }
    }

    public void OnShown() => _ = RefreshAsync();

    private async Task RefreshMergeRowAsync()
    {
        var row = await MergeUpdates.RowAsync();
        mergeCard.Description = row ?? string.Empty;
        mergeCard.Visibility = row is null ? Visibility.Collapsed : Visibility.Visible;
        mergeButton.IsEnabled = !MergeUpdates.Running;
    }

    private async Task RefreshAsync()
    {
        if (Services.Engine is not { } engine)
        {
            return;
        }
        var devices = await engine.Hub.GetDevicesAsync();
        var hub = engine.Hub.Status;
        syncCard.Description = devices.Count == 0
            ? "No phone paired yet"
            : !hub.Running
                ? hub.Error is { } error ? "Sync is off: " + error : "Sync is off"
                : string.Join("; ", devices.OrderByDescending(d => d.LastSeenAt).Select(d => $"{d.Name}, synced {Format.Relative(d.LastSeenAt)}"));
        var target = await AppHost.BackupTargetAsync();
        folderCard.Icon = target?.Id == "drive" ? Icons.Cloud : Icons.HardDrive;
        folderCard.Description = target is null ? "No backup folder available" : target.Location;
        backupNowCard.Description = Services.Settings.LastAutoBackup == default ? "No backup yet" : "Last backup " + Format.Relative(Services.Settings.LastAutoBackup.ToUnixTimeMilliseconds());
        driveCard.Visibility = await AppHost.DriveBackupAvailableAsync() ? Visibility.Visible : Visibility.Collapsed;
        await RefreshMergeRowAsync();
        dataFolderCard.Description = engine.Paths.Root;
        downloadFolderCard.Description = engine.Downloads.Options.Root;
        var categories = await engine.Library.GetCategoriesAsync();
        var chosen = categories.Where(c => Services.Settings.DownloadsAutoCategories.Contains(c.Uid)).Select(c => c.Name).ToList();
        autoDownloadCard.Description = chosen.Count == 0 ? "Off" : "In " + string.Join(", ", chosen);
        languagesCard.Description = string.Join(", ", AppHost.SourceLanguages.Select(SourceLanguagesDialog.Label).Order(StringComparer.CurrentCulture));
        readerMode.SelectedIndex = (int)Services.Settings.ReaderMode;
        readerDirection.SelectedIndex = Services.Settings.RightToLeft ? 0 : 1;
    }

    private async Task BackupNowAsync()
    {
        await BackupAsync();
        await RefreshAsync();
    }

    public static async Task BackupAsync()
    {
        if (Services.Engine is not { } engine || await AppHost.BackupTargetAsync() is not { } target)
        {
            return;
        }
        try
        {
            var result = await engine.Backup.CreateAsync(target);
            Services.Settings.LastAutoBackup = DateTimeOffset.Now;
            Services.Settings.Save();
            try
            {
                await target.PruneAsync(Math.Max(1, Services.Settings.AutoBackupKeep));
            }
            catch (Exception e) when (e is IOException or UnauthorizedAccessException or InvalidOperationException)
            {
                Toasts.Show("Old backups were not cleaned up", e.Message, Icons.Alert);
            }
            Toasts.Show("Backed up", $"{result.MangaCount} titles to {target.DisplayName}", Icons.CircleCheck);
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException or InvalidOperationException)
        {
            Toasts.Show("Backup failed", e.Message, Icons.Alert);
        }
    }

    private async Task ChangeDownloadFolderAsync()
    {
        if (Services.Engine is not { } engine)
        {
            return;
        }
        var picker = new FolderPicker { SuggestedStartLocation = PickerLocationId.DocumentsLibrary };
        WinRT.Interop.InitializeWithWindow.Initialize(picker, WinRT.Interop.WindowNative.GetWindowHandle(App.MainWindow));
        var folder = await picker.PickSingleFolderAsync();
        if (folder is null || string.Equals(folder.Path, engine.Downloads.Options.Root, StringComparison.OrdinalIgnoreCase))
        {
            return;
        }
        downloadFolderCard.Description = "Moving downloads…";
        var progress = new Progress<double>(p => downloadFolderCard.Description = $"Moving downloads… {p:P0}");
        try
        {
            await engine.Downloads.MoveRootAsync(folder.Path, progress);
            Services.Settings.DownloadsRoot = folder.Path;
            Services.Settings.Save();
            Toasts.Show("Downloads moved", folder.Path, Icons.Folder);
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException or InvalidOperationException or ArgumentException)
        {
            Toasts.Show("Couldn't move downloads", e.Message, Icons.Alert);
        }
        finally
        {
            await RefreshAsync();
        }
    }

    private async Task ChooseLanguagesAsync()
    {
        if (await SourceLanguagesDialog.ShowAsync())
        {
            await RefreshAsync();
        }
    }

    private async Task ChooseAutoDownloadAsync()
    {
        if (Services.Engine is not { } engine)
        {
            return;
        }
        var categories = await engine.Library.GetCategoriesAsync();
        if (categories.Count == 0)
        {
            Toasts.Show("No categories yet", "Create one in the library first.", Icons.Info);
            return;
        }
        var panel = new StackPanel { Spacing = Tz.Space.XSmall };
        var boxes = categories.Select(c => new CheckBox { Content = c.Name, IsChecked = Services.Settings.DownloadsAutoCategories.Contains(c.Uid), Tag = c.Uid }).ToList();
        foreach (var box in boxes)
        {
            panel.Children.Add(box);
        }
        var dialog = new ContentDialog
        {
            Title = "Download new chapters automatically",
            Content = new ScrollViewer { Content = panel, MaxHeight = Tz.Measure.Panel },
            PrimaryButtonText = "Save",
            CloseButtonText = "Cancel",
            DefaultButton = ContentDialogButton.Primary,
            XamlRoot = XamlRoot,
        };
        if (await Dialogs.ShowAsync(dialog) != ContentDialogResult.Primary)
        {
            return;
        }
        Services.Settings.DownloadsAutoCategories = [.. boxes.Where(b => b.IsChecked == true).Select(b => (long)b.Tag)];
        Services.Settings.Save();
        AppHost.ApplySourceOptions();
        await RefreshAsync();
    }

    private async Task ChangeBackupFolderAsync()
    {
        var picker = new FolderPicker { SuggestedStartLocation = PickerLocationId.DocumentsLibrary };
        WinRT.Interop.InitializeWithWindow.Initialize(picker, WinRT.Interop.WindowNative.GetWindowHandle(App.MainWindow));
        var folder = await picker.PickSingleFolderAsync();
        if (folder is null)
        {
            return;
        }
        Services.Settings.BackupFolder = folder.Path == AppPaths.Default.Backups ? null : folder.Path;
        Services.Settings.Save();
        await RefreshAsync();
    }

    public static async Task RestoreAsync()
    {
        if (Services.Engine is not { } engine)
        {
            return;
        }
        var picker = new FileOpenPicker { SuggestedStartLocation = PickerLocationId.DocumentsLibrary };
        picker.FileTypeFilter.Add(".tachibk");
        picker.FileTypeFilter.Add(".gz");
        picker.FileTypeFilter.Add(".proto");
        WinRT.Interop.InitializeWithWindow.Initialize(picker, WinRT.Interop.WindowNative.GetWindowHandle(App.MainWindow));
        var file = await picker.PickSingleFileAsync();
        if (file is null)
        {
            return;
        }
        if (!await Dialogs.ConfirmAsync("Restore this backup?",
                $"{file.Name} is merged into your library: titles, categories and reading progress that are newer in the backup are brought in. Nothing newer on this PC is overwritten, and nothing is deleted.",
                "Restore"))
        {
            return;
        }
        try
        {
            await using var stream = File.OpenRead(file.Path);
            var result = await engine.Backup.RestoreAsync(stream);
            AppInfoBars.Show("backup-restored", InfoBarSeverity.Success,
                $"Backup restored. {result.MangaAdded + result.MangaUpdated:N0} titles",
                $"{result.MangaAdded:N0} new, {result.ChaptersUpdated:N0} chapters updated from {file.Name}");
            await App.MainWindow.NavigateRootAsync("library");
        }
        catch (Exception e) when (e is IOException or InvalidDataException or InvalidOperationException or Google.Protobuf.InvalidProtocolBufferException)
        {
            Toasts.Show("Couldn't restore that file", "It doesn't look like a Tsuzuki or Mihon backup.", Icons.Alert);
        }
    }
}
