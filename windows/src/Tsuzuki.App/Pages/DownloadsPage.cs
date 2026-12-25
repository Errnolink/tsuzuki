using System.Collections.ObjectModel;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Markup;
using Tsuzuki.App.Controls;
using Tsuzuki.App.Design;
using Tsuzuki.App.Navigation;
using Tsuzuki.Core.Downloads;

namespace Tsuzuki.App.Pages;

public sealed partial class DownloadsPage : TzPage, ITzPage, ICoverHost
{
    private static readonly DataTemplate RowTemplate = (DataTemplate)XamlReader.Load(
        """<DataTemplate xmlns="http://schemas.microsoft.com/winfx/2006/xaml/presentation"><Grid MinHeight="60" /></DataTemplate>""");

    private readonly ListView list;
    private readonly ObservableCollection<DownloadItem> liveItems = [];
    private readonly TextBlock summary = new();
    private readonly Grid summaryLine = new() { MinHeight = Tz.Type.PageLine, VerticalAlignment = VerticalAlignment.Top };
    private readonly TextBlock queueTitle = new() { Text = "Queue" };
    private readonly TextBlock emptyQueue = new() { Text = "Nothing downloaded yet. Choose Download on a title or a chapter to read it offline.", TextWrapping = TextWrapping.Wrap };
    private readonly Button pause = ControlSize.List(new Button());
    private readonly Button retry = ControlSize.List(new Button { Content = "Retry failed" });
    private readonly Button cancelAll = ControlSize.List(new Button { Content = "Cancel all" });
    private readonly StackPanel downloadedPanel = new() { Spacing = Tz.Space.XSmall };
    private bool nothingSaved;
    private readonly TextBlock downloadedTitle = new() { Text = "Downloaded" };
    private readonly StackPanel titleBlock = new();
    private readonly Dictionary<long, Row> bound = [];
    private List<DownloadItem> items = [];
    private bool dirty;
    private bool attached;
    private int version;

    public DownloadsPage()
    {
        list = new ListView
        {
            SelectionMode = ListViewSelectionMode.None,
            ItemTemplate = RowTemplate,
            ItemContainerTransitions = ListMotion.ItemTransitions(),
            Padding = new Thickness(Tz.Space.PageRegular, Tz.Space.Section, Tz.Space.PageRegular, Tz.Space.ListEnd),
            Header = BuildHeader(),
            Footer = BuildFooter(),
            ItemsSource = liveItems,
        };
        App.MainWindow.Shell.ContentClassChanged += (_, _) => ApplyWidthClass();
        Loaded += (_, _) => ApplyWidthClass();
        ApplyWidthClass();
        var itemStyle = new Style(typeof(ListViewItem));
        itemStyle.Setters.Add(new Setter(ListViewItem.HorizontalContentAlignmentProperty, HorizontalAlignment.Stretch));
        itemStyle.Setters.Add(new Setter(Control.PaddingProperty, new Thickness(0)));
        itemStyle.Setters.Add(new Setter(FrameworkElement.MarginProperty, new Thickness(0, 0, 0, Tz.Space.XSmall)));
        itemStyle.Setters.Add(new Setter(Control.IsTabStopProperty, false));
        list.ItemContainerStyle = itemStyle;
        list.ContainerContentChanging += OnContainerChanging;
        AutomationProperties.SetName(list, "Download queue");
        Content = list;
        pause.Click += (_, _) =>
        {
            if (Services.Engine is not { } engine)
            {
                return;
            }
            if (engine.Downloads.Block == DownloadBlock.Paused)
            {
                engine.Downloads.Resume();
            }
            else
            {
                engine.Downloads.Pause();
            }
        };
        retry.Click += (_, _) => _ = Log.Guard("downloads-retry", async () =>
        {
            if (Services.Engine is { } engine)
            {
                await engine.Downloads.RetryAsync([.. items.Where(i => i.State == DownloadState.Failed).Select(i => i.Id)]);
            }
        });
        cancelAll.Click += (_, _) => _ = Log.Guard("downloads-cancel-all", async () =>
        {
            if (Services.Engine is { } engine && await Dialogs.ConfirmAsync($"Cancel {items.Count} downloads?", "Chapters already downloaded are kept.", "Cancel downloads"))
            {
                await engine.Downloads.CancelAsync([.. items.Select(i => i.Id)]);
            }
        });
        Loaded += (_, _) => Attach();
        Unloaded += (_, _) => Detach();
    }

    private static T Res<T>(string key) => (T)Application.Current.Resources[key];

    private void ApplyWidthClass()
    {
        var shell = App.MainWindow.Shell;
        var pad = Tz.Space.Page(shell.ContentClass);
        list.Padding = new Thickness(pad, Tz.Space.PageTop, pad, Tz.Space.ListEnd);
        // Beside the buttons there is no room for the status on a narrow page.
        var narrow = shell.ContentClass == Tsuzuki.Presentation.WidthClass.Narrow;
        Grid.SetRow(summaryLine, narrow ? 1 : 0);
        Grid.SetColumn(summaryLine, narrow ? 0 : 1);
        Grid.SetColumnSpan(summaryLine, narrow ? 3 : 1);
    }

    private UIElement BuildHeader()
    {
        var header = new StackPanel { Spacing = Tz.Space.Large, Margin = new Thickness(0, 0, 0, Tz.Space.Medium), HorizontalAlignment = HorizontalAlignment.Stretch };
        titleBlock.Children.Add(new TextBlock { Text = "Downloads", Style = Res<Style>("TzLargeTitle") });
        summary.Style = Res<Style>("TzSecondary");
        AutomationProperties.SetLiveSetting(summary, Microsoft.UI.Xaml.Automation.Peers.AutomationLiveSetting.Polite);
        summary.TextTrimming = TextTrimming.CharacterEllipsis;
        summary.TextWrapping = TextWrapping.NoWrap;
        summary.VerticalAlignment = VerticalAlignment.Center;
        var folder = ControlSize.List(new Button { Content = "Open folder" });
        folder.Click += (_, _) => _ = Log.Guard("downloads-folder", async () =>
        {
            if (Services.Engine is { } engine)
            {
                Directory.CreateDirectory(engine.Downloads.Options.Root);
                await Windows.System.Launcher.LaunchFolderPathAsync(engine.Downloads.Options.Root);
            }
        });
        var actions = new ButtonRow(pause, retry, cancelAll, folder) { VerticalAlignment = VerticalAlignment.Bottom };
        var bar = new Grid { MinHeight = Tz.Size.PageBar, ColumnSpacing = Tz.Space.Medium, RowDefinitions = { new RowDefinition { Height = GridLength.Auto }, new RowDefinition { Height = GridLength.Auto } } };
        bar.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        bar.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        bar.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        titleBlock.VerticalAlignment = VerticalAlignment.Top;
        bar.Children.Add(titleBlock);
        summaryLine.Children.Add(summary);
        bar.Children.Add(summaryLine);
        Grid.SetColumn(actions, 2);
        bar.Children.Add(actions);
        header.Children.Add(bar);
        queueTitle.Style = Res<Style>("TzBodyStrong");
        header.Children.Add(queueTitle);
        emptyQueue.Style = Res<Style>("TzCaption");
        header.Children.Add(emptyQueue);
        return header;
    }

    private UIElement BuildFooter()
    {
        var footer = new StackPanel { Spacing = Tz.Space.Small, Margin = new Thickness(0, Tz.Space.Section, 0, 0), HorizontalAlignment = HorizontalAlignment.Stretch };
        downloadedTitle.Style = Res<Style>("TzBodyStrong");
        footer.Children.Add(downloadedTitle);
        footer.Children.Add(downloadedPanel);
        return footer;
    }

    public void OnShown()
    {
        Attach();
        Refresh();
        _ = Log.Guard("downloads-downloaded", LoadDownloadedAsync);
    }

    public IEnumerable<FrameworkElement> CoversOf(long mangaId) =>
        downloadedPanel.Children.OfType<Grid>().Where(row => row.Tag is long id && id == mangaId).ToList();

    private void Attach()
    {
        if (attached || Services.Engine is not { } engine)
        {
            return;
        }
        attached = true;
        engine.Downloads.Changed += OnChanged;
        Refresh();
        _ = Log.Guard("downloads-downloaded", LoadDownloadedAsync);
    }

    private void Detach()
    {
        if (attached && Services.Engine is { } engine)
        {
            engine.Downloads.Changed -= OnChanged;
        }
        attached = false;
    }

    private void OnChanged(object? sender, EventArgs e)
    {
        if (dirty)
        {
            return;
        }
        dirty = true;
        Ui.Enqueue(DispatcherQueue, Microsoft.UI.Dispatching.DispatcherQueuePriority.Low, () =>
        {
            dirty = false;
            var before = items.Count;
            Refresh();
            if (items.Count < before)
            {
                _ = Log.Guard("downloads-downloaded", LoadDownloadedAsync);
            }
        }, "downloads-changed");
    }

    private void Refresh()
    {
        if (Services.Engine is not { } engine)
        {
            return;
        }
        var next = engine.Downloads.Items.ToList();
        var sameOrder = next.Count == liveItems.Count && next.Select(i => i.Id).SequenceEqual(liveItems.Select(i => i.Id));
        items = next;
        if (sameOrder)
        {
            foreach (var item in next)
            {
                if (bound.TryGetValue(item.Id, out var row) && row.Item?.Id == item.Id)
                {
                    row.Bind(item);
                }
            }
        }
        else
        {
            var current = new Tsuzuki.Presentation.GroupSnapshot<string>("queue", [.. liveItems.Select(i => i.Id.ToString())]);
            var target = new Tsuzuki.Presentation.GroupSnapshot<string>("queue", [.. next.Select(i => i.Id.ToString())]);
            var changes = Tsuzuki.Presentation.GroupedMotion.Patch([current], [target], id => id);
            var byId = next.ToDictionary(i => i.Id.ToString());
            foreach (var change in changes)
            {
                switch (change.Kind)
                {
                    case Tsuzuki.Presentation.ListChangeKind.ItemRemove when change.Index < liveItems.Count:
                        liveItems.RemoveAt(change.Index);
                        break;
                    case Tsuzuki.Presentation.ListChangeKind.ItemAdd when change.Index <= liveItems.Count && byId.TryGetValue(change.ItemSignature, out var added):
                        liveItems.Insert(change.Index, added);
                        break;
                    case Tsuzuki.Presentation.ListChangeKind.ItemMove when change.FromIndex < liveItems.Count && change.Index < liveItems.Count:
                        liveItems.Move(change.FromIndex, change.Index);
                        break;
                }
            }
        }
        var block = engine.Downloads.Block;
        var failed = next.Count(i => i.State == DownloadState.Failed);
        summary.Text = (next.Count, block) switch
        {
            (0, _) => string.Empty,
            (_, DownloadBlock.Paused) => $"{next.Count} waiting, paused",
            (_, DownloadBlock.Metered) => $"{next.Count} waiting for an unmetered connection (Settings › Downloads)",
            (_, DownloadBlock.LowSpace) => $"{next.Count} waiting, less than 1 GB free on the download drive",
            _ => $"{next.Count} in the queue" + (failed > 0 ? $", {failed} failed" : string.Empty),
        };
        pause.Content = block == DownloadBlock.Paused ? "Resume" : "Pause";
        AutomationProperties.SetName(pause, block == DownloadBlock.Paused ? "Resume downloads" : "Pause downloads");
        retry.Visibility = failed > 0 ? Visibility.Visible : Visibility.Collapsed;
        var working = next.Count > 0 ? Visibility.Visible : Visibility.Collapsed;
        pause.Visibility = working;
        cancelAll.Visibility = working;
        queueTitle.Visibility = working;
        ShowEmpty();
        list.VerticalAlignment = next.Count == 0 ? VerticalAlignment.Top : VerticalAlignment.Stretch;
    }

    private void ShowEmpty() =>
        emptyQueue.Visibility = nothingSaved && liveItems.Count == 0 ? Visibility.Visible : Visibility.Collapsed;

    private async Task LoadDownloadedAsync()
    {
        if (Services.Engine is not { } engine)
        {
            return;
        }
        var my = ++version;
        var entries = await engine.Downloads.GetDownloadedAsync();
        if (my != version)
        {
            return;
        }
        downloadedPanel.Children.Clear();
        var series = entries.GroupBy(e => (e.MangaId, e.MangaTitle)).OrderBy(g => g.Key.MangaTitle, StringComparer.CurrentCultureIgnoreCase).ToList();
        downloadedTitle.Visibility = series.Count == 0 ? Visibility.Collapsed : Visibility.Visible;
        nothingSaved = series.Count == 0;
        ShowEmpty();
        downloadedTitle.Text = series.Count == 0
            ? "Downloaded"
            : $"Downloaded: {entries.Count} chapters, {Size(entries.Sum(e => e.Bytes))}";
        if (series.Count == 0)
        {
            return;
        }
        foreach (var group in series)
        {
            var row = new Grid { ColumnSpacing = Tz.Space.Medium, Padding = new Thickness(Tz.Space.Large, Tz.Space.Small, Tz.Space.Medium, Tz.Space.Small), CornerRadius = Design.Tz.Radius("TzCardRadius"), Background = Theme.Brush("TzCardBackground") };
            row.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            row.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            row.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            var text = new StackPanel();
            text.Children.Add(new TextBlock { Text = group.Key.MangaTitle, Style = Res<Style>("TzBodyStrong"), TextTrimming = TextTrimming.CharacterEllipsis });
            text.Children.Add(new TextBlock { Text = $"{group.Count()} chapters, {Size(group.Sum(e => e.Bytes))}", Style = Res<Style>("TzCaption") });
            row.Children.Add(text);
            var open = ControlSize.List(new Button { Content = "Open" });
            AutomationProperties.SetName(open, $"Open {group.Key.MangaTitle}");
            var mangaId = group.Key.MangaId;
            row.Tag = mangaId;
            open.Click += (_, _) => _ = Log.Guard("downloads-open", () => AppNav.OpenDetailsAsync(mangaId, row));
            Grid.SetColumn(open, 1);
            row.Children.Add(open);
            var delete = ControlSize.List(new Button { Content = "Delete" });
            AutomationProperties.SetName(delete, $"Delete downloads of {group.Key.MangaTitle}");
            var chapters = group.Select(e => (e.MangaId, e.ChapterUrl)).ToList();
            delete.Click += (_, _) => _ = Log.Guard("downloads-delete", async () =>
            {
                if (await Dialogs.ConfirmAsync($"Delete {chapters.Count} downloaded chapters of {group.Key.MangaTitle}?", "The files are removed from this PC. Reading progress is kept.", "Delete"))
                {
                    await engine.Downloads.DeleteAsync(chapters);
                    await LoadDownloadedAsync();
                }
            });
            Grid.SetColumn(delete, 2);
            row.Children.Add(delete);
            downloadedPanel.Children.Add(row);
        }
    }

    private static string Size(long bytes) => bytes switch
    {
        >= 1L << 30 => $"{bytes / (double)(1L << 30):0.0} GB",
        >= 1L << 20 => $"{bytes / (double)(1L << 20):0} MB",
        _ => $"{Math.Max(1, bytes / 1024)} KB",
    };

    private void OnContainerChanging(ListViewBase sender, ContainerContentChangingEventArgs args)
    {
        if (args.InRecycleQueue || args.Item is not DownloadItem item || args.ItemContainer.ContentTemplateRoot is not Grid root)
        {
            return;
        }
        if (root.Tag is not Row row)
        {
            row = new Row(root, this);
            root.Tag = row;
        }
        foreach (var stale in bound.Where(b => b.Value == row).Select(b => b.Key).ToList())
        {
            bound.Remove(stale);
        }
        bound[item.Id] = row;
        row.Bind(item);
        AutomationProperties.SetName(args.ItemContainer, $"{item.MangaTitle}, {item.ChapterName}");
        args.Handled = true;
    }

    private async Task MoveAsync(DownloadItem item, int delta)
    {
        if (Services.Engine is not { } engine)
        {
            return;
        }
        var index = items.FindIndex(i => i.Id == item.Id);
        if (index < 0)
        {
            return;
        }
        await engine.Downloads.MoveAsync(item.Id, Math.Clamp(index + delta, 0, items.Count - 1));
    }

    private sealed class Row
    {
        private readonly TextBlock title = new() { TextTrimming = TextTrimming.CharacterEllipsis };
        private readonly TextBlock detail = new() { TextTrimming = TextTrimming.CharacterEllipsis };
        private readonly ProgressBar progress = new() { Minimum = 0, Maximum = 1, MinHeight = Tz.Size.Progress, Margin = new Thickness(0, Tz.Space.Compact, 0, 0) };
        private readonly Button up = new() { Content = new FontIcon { Glyph = Icons.ChevronUp, FontFamily = (Microsoft.UI.Xaml.Media.FontFamily)Application.Current.Resources["TzIconFont"], FontSize = Tz.Icon.Small } };
        private readonly Button down = new() { Content = new FontIcon { Glyph = Icons.ChevronDown, FontFamily = (Microsoft.UI.Xaml.Media.FontFamily)Application.Current.Resources["TzIconFont"], FontSize = Tz.Icon.Small } };
        private readonly Button action = ControlSize.List(new Button());

        public Row(Grid root, DownloadsPage page)
        {
            root.ColumnSpacing = Tz.Space.Small;
            root.Padding = new Thickness(Tz.Space.Large, Tz.Space.Small, Tz.Space.Medium, Tz.Space.Small);
            root.CornerRadius = Design.Tz.Radius("TzCardRadius");
            root.Background = Theme.Brush("TzCardBackground");
            root.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            root.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            root.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            root.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            title.Style = Res<Style>("TzBodyStrong");
            detail.Style = Res<Style>("TzCaption");
            var text = new StackPanel { VerticalAlignment = VerticalAlignment.Center };
            text.Children.Add(title);
            text.Children.Add(detail);
            text.Children.Add(progress);
            root.Children.Add(text);
            ToolTipService.SetToolTip(up, "Move up");
            ToolTipService.SetToolTip(down, "Move down");
            AutomationProperties.SetName(up, "Move up");
            AutomationProperties.SetName(down, "Move down");
            up.Click += (_, _) => Run(page, item => page.MoveAsync(item, -1));
            down.Click += (_, _) => Run(page, item => page.MoveAsync(item, 1));
            action.Click += (_, _) => Run(page, async item =>
            {
                if (Services.Engine is not { } engine)
                {
                    return;
                }
                if (item.State == DownloadState.Failed)
                {
                    await engine.Downloads.RetryAsync([item.Id]);
                }
                else
                {
                    await engine.Downloads.CancelAsync([item.Id]);
                }
            });
            foreach (var (button, column) in new[] { (up, 1), (down, 2), (action, 3) })
            {
                button.VerticalAlignment = VerticalAlignment.Center;
                Grid.SetColumn(button, column);
                root.Children.Add(button);
            }
        }

        public DownloadItem? Item { get; private set; }

        private void Run(DownloadsPage page, Func<DownloadItem, Task> work)
        {
            if (Item is { } item)
            {
                _ = Log.Guard("downloads-row", () => work(item));
            }
        }

        public void Bind(DownloadItem item)
        {
            Item = item;
            title.Text = item.MangaTitle;
            var chapter = item.ChapterNumber >= 0 ? "Ch. " + Format.ChapterNumber(item.ChapterNumber) : item.ChapterName;
            detail.Text = item.State switch
            {
                DownloadState.Failed => $"{chapter}, failed: {item.Error ?? "unknown error"}",
                DownloadState.Downloading when item.PagesTotal > 0 => $"{chapter}, page {item.PagesDone} of {item.PagesTotal}",
                DownloadState.Downloading => $"{chapter}, starting",
                _ => $"{chapter}, waiting",
            };
            detail.Foreground = item.State == DownloadState.Failed ? Theme.Brush("TzDanger") : Theme.Brush("TzTextSecondary");
            progress.Visibility = item.State == DownloadState.Downloading ? Visibility.Visible : Visibility.Collapsed;
            progress.IsIndeterminate = item.PagesTotal == 0;
            progress.Value = item.PagesTotal > 0 ? (double)item.PagesDone / item.PagesTotal : 0;
            action.Content = item.State == DownloadState.Failed ? "Retry" : "Cancel";
            AutomationProperties.SetName(action, $"{action.Content} {item.MangaTitle} {chapter}");
        }
    }
}
