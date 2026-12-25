using Microsoft.UI.Dispatching;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Controls.Primitives;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Markup;
using Microsoft.UI.Xaml.Media;
using Tsuzuki.App.Controls;
using Tsuzuki.App.Design;
using Tsuzuki.App.Navigation;
using Tsuzuki.App.Pages;
using Tsuzuki.Core.Library;
using Tsuzuki.Core.Sources;
using VirtualKey = Windows.System.VirtualKey;

namespace Tsuzuki.App.Next;

public sealed partial class LibraryPage : TzPage, ITzPage, ICoverHost
{
    private static readonly (string Key, string Label)[] Sorts =
    [
        ("recent", "Recently read"),
        ("unread", "Most unread"),
        ("title", "Title"),
        ("added", "Recently added"),
        ("source", "Source"),
        ("progress", "Progress"),
    ];

    private static readonly (MangaStatus Status, string Label)[] Statuses =
    [
        (MangaStatus.Ongoing, "Ongoing"),
        (MangaStatus.Completed, "Completed"),
        (MangaStatus.OnHiatus, "On hiatus"),
        (MangaStatus.Cancelled, "Cancelled"),
        (MangaStatus.PublishingFinished, "Publishing finished"),
        (MangaStatus.Licensed, "Licensed"),
        (MangaStatus.Unknown, "Unknown"),
    ];

    private readonly BulkObservableCollection<TileData> source = [];
    private readonly Dictionary<DependencyObject, LibraryListRow> rows = [];
    private readonly HashSet<DependencyObject> realized = [];
    private readonly DispatcherQueueTimer searchDebounce;

    private readonly TextBlock pageTitle;
    private readonly Button sortButton;
    private readonly MenuFlyout sortMenu = new() { Placement = FlyoutPlacementMode.BottomEdgeAlignedRight };
    private readonly Button filterButton;
    private readonly MenuFlyout filterMenu = new() { Placement = FlyoutPlacementMode.BottomEdgeAlignedRight };
    private readonly MenuFlyout moreMenu = new() { Placement = FlyoutPlacementMode.BottomEdgeAlignedRight };
    private readonly InfoBar refreshBar;
    private readonly ProgressBar refreshProgress;
    private readonly LibraryGrid grid;
    private readonly ListView list;

    private readonly Grid header;
    private readonly Grid listPane;
    private readonly Grid listHeader;
    private readonly ProgressRing loadingRing;
    private readonly StackPanel emptyState;
    private readonly TextBlock emptyTitle;
    private readonly TextBlock emptyBody;
    private readonly ButtonRow emptyActions;
    private readonly Border selectionBar;
    private readonly TextBlock selectionCount;
    private readonly AppBarButton[] selectionCommands;

    private IReadOnlyList<LibraryEntry> all = [];
    private IReadOnlyList<CategoryInfo> categories = [];
    private string filter = string.Empty;
    private string shape = string.Empty;
    private string appliedFilter = string.Empty;
    private Tsuzuki.Presentation.LibraryViewModel? model;
    private bool animateNext = true;
    private bool shown;
    private bool firstLoad = true;
    private bool loaded;
    private bool selecting;
    private bool refreshing;

    public LibraryPage()
    {
        pageTitle = new TextBlock { Text = "Library", Style = LibraryActions.Style("TzLargeTitle"), TextTrimming = TextTrimming.CharacterEllipsis };

        sortButton = ToolButton.Create(Icons.ArrowUpDown, "Sort");
        sortButton.Flyout = sortMenu;
        filterButton = ToolButton.Create(Icons.Filter, "Filter");
        filterButton.Flyout = filterMenu;
        filterMenu.Opening += (_, _) => BuildFilterMenu();
        var moreButton = ToolButton.Create(Icons.More, "View and more");
        moreButton.Flyout = moreMenu;
        moreMenu.Opening += (_, _) => BuildMoreMenu();

        // Below the title, so the tools never sit under the window buttons.
        Tools = new StackPanel
        {
            Orientation = Orientation.Horizontal,
            Spacing = Tz.Space.Compact,
            HorizontalAlignment = HorizontalAlignment.Right,
            Margin = new Thickness(0, 0, -Tz.Space.Small, 0),
            Children = { sortButton, filterButton, moreButton },
        };
        header = new Grid { RowDefinitions = { new RowDefinition { Height = GridLength.Auto }, new RowDefinition { Height = GridLength.Auto } } };
        header.Children.Add(pageTitle);
        Grid.SetRow(Tools, 1);
        header.Children.Add(Tools);

        refreshProgress = new ProgressBar { IsIndeterminate = true, Margin = new Thickness(0, 0, 0, Tz.Space.Medium) };
        refreshBar = new InfoBar
        {
            Title = "Checking for new chapters",
            Severity = InfoBarSeverity.Informational,
            IsClosable = false,
            IsOpen = false,
            Content = refreshProgress,
            Margin = new Thickness(Tz.Space.PageRegular, Tz.Space.Medium, Tz.Space.PageRegular, 0),
        };

        grid = new LibraryGrid { ItemsSource = source, TileWidthSetting = Services.Settings.TileWidth, Titles = Services.Settings.LibraryTitles };
        grid.ItemInvoked += (_, args) => OpenDetails(args.Item, args.Cover);
        grid.SelectionChanged += (_, _) => UpdateSelectionBar();

        listHeader = new Grid { Padding = new Thickness(Tz.Space.Small, 0, Tz.Space.Small, Tz.Space.Compact), Margin = new Thickness(Tz.Space.PageRegular, Tz.Space.Large, Tz.Space.PageRegular, 0) };
        LibraryListRow.Columns(listHeader);
        list = new ListView
        {
            SelectionMode = ListViewSelectionMode.None,
            Padding = new Thickness(Tz.Space.PageRegular, 0, Tz.Space.PageRegular, Tz.Space.ListEnd),
            ItemTemplate = EmptyTemplate(),
            ItemContainerStyle = ContainerStyle(typeof(ListViewItem), new Thickness(0)),
            ItemsSource = source,
        };
        AutomationProperties.SetName(list, "Library titles");
        list.ContainerContentChanging += OnListContainerChanging;
        list.SelectionChanged += (_, _) => UpdateSelectionBar();
        listPane = new Grid { RowDefinitions = { new RowDefinition { Height = GridLength.Auto }, new RowDefinition() } };
        listPane.Children.Add(listHeader);
        Grid.SetRow(list, 1);
        listPane.Children.Add(list);

        loadingRing = new ProgressRing { IsActive = true, Width = Tz.Size.Control, Height = Tz.Size.Control, HorizontalAlignment = HorizontalAlignment.Center, VerticalAlignment = VerticalAlignment.Center };
        AutomationProperties.SetName(loadingRing, "Loading library");

        emptyTitle = new TextBlock { Style = LibraryActions.Style("TzSubtitle"), HorizontalAlignment = HorizontalAlignment.Center };
        emptyBody = new TextBlock { Style = LibraryActions.Style("TzBody"), Foreground = LibraryActions.Brush("TextFillColorSecondaryBrush"), TextWrapping = TextWrapping.Wrap, TextAlignment = TextAlignment.Center, HorizontalAlignment = HorizontalAlignment.Center };
        var import = new Button { Content = "Import backup", Style = LibraryActions.Style("TzTonalButton") };
        import.Click += (_, _) => _ = Log.Guard("library-import", SettingsPage.RestoreAsync);
        var explore = new Button { Content = "Browse", Style = LibraryActions.Style("TzAccentButton") };
        explore.Click += (_, _) => _ = App.MainWindow.NavigateRootAsync("browse");
        emptyActions = new ButtonRow(explore, import) { HorizontalAlignment = HorizontalAlignment.Center, Margin = new Thickness(0, Tz.Space.Small, 0, 0) };
        emptyState = new StackPanel { Spacing = Tz.Space.Small, MaxWidth = Tz.Measure.Message, HorizontalAlignment = HorizontalAlignment.Center, VerticalAlignment = VerticalAlignment.Center, Visibility = Visibility.Collapsed };
        emptyState.Children.Add(new FontIcon { Glyph = Icons.Library, FontFamily = LibraryActions.Symbols, FontSize = Tz.Icon.Empty, Foreground = LibraryActions.Brush("TextFillColorTertiaryBrush"), Margin = new Thickness(0, 0, 0, Tz.Space.Small) });
        emptyState.Children.Add(emptyTitle);
        emptyState.Children.Add(emptyBody);
        emptyState.Children.Add(emptyActions);

        selectionCount = new TextBlock { Style = LibraryActions.Style("TzBodyStrong"), VerticalAlignment = VerticalAlignment.Center, Margin = new Thickness(Tz.Space.Large, 0, Tz.Space.Small, 0), MinWidth = Tz.Measure.Tiny };
        AutomationProperties.SetLiveSetting(selectionCount, Microsoft.UI.Xaml.Automation.Peers.AutomationLiveSetting.Polite);
        var markRead = Command(Icons.Check, "Mark read");
        markRead.Click += (_, _) => _ = Log.Guard("next-library-bulk", () => SetSelectedReadAsync(true));
        var markUnread = Command(Icons.Undo2, "Mark unread");
        markUnread.Click += (_, _) => _ = Log.Guard("next-library-bulk", () => SetSelectedReadAsync(false));
        var setCategories = Command(Icons.Tag, "Set categories");
        setCategories.Click += (_, _) => _ = Log.Guard("next-library-bulk", () => ShowBulkCategoriesAsync(setCategories));
        var remove = Command(Icons.Trash2, "Remove");
        remove.Click += (_, _) => _ = Log.Guard("next-library-bulk", RemoveSelectedAsync);
        var cancel = Command(Icons.Close, "Cancel");
        cancel.Click += (_, _) => SetSelecting(false);
        selectionCommands = [markRead, markUnread, setCategories, remove];
        var bulk = new CommandBar
        {
            DefaultLabelPosition = CommandBarDefaultLabelPosition.Right,
            Background = new SolidColorBrush(Microsoft.UI.Colors.Transparent),
            OverflowButtonVisibility = CommandBarOverflowButtonVisibility.Collapsed,
        };
        foreach (var command in selectionCommands)
        {
            bulk.PrimaryCommands.Add(command);
        }
        bulk.PrimaryCommands.Add(new AppBarSeparator());
        bulk.PrimaryCommands.Add(cancel);
        var bulkRow = new StackPanel { Orientation = Orientation.Horizontal };
        bulkRow.Children.Add(selectionCount);
        bulkRow.Children.Add(bulk);
        selectionBar = new Border
        {
            Child = bulkRow,
            Background = Tz.Floating,
            BorderBrush = LibraryActions.Brush("CardStrokeColorDefaultBrush"),
            BorderThickness = new Thickness(Tz.Space.Hairline),
            CornerRadius = Design.Tz.Radius("TzFloatingRadius"),
            Padding = new Thickness(Tz.Space.XSmall),
            HorizontalAlignment = HorizontalAlignment.Center,
            VerticalAlignment = VerticalAlignment.Bottom,
            Margin = new Thickness(0, 0, 0, Tz.Space.Section),
            Shadow = new ThemeShadow(),
            Translation = new System.Numerics.Vector3(0, 0, 32),
            Visibility = Visibility.Collapsed,
        };
        AutomationProperties.SetName(selectionBar, "Selection commands");

        var content = new Grid();
        content.Children.Add(grid);
        content.Children.Add(listPane);
        content.Children.Add(emptyState);
        content.Children.Add(loadingRing);
        content.Children.Add(selectionBar);

        var root = new Grid
        {
            RowDefinitions =
            {
                new RowDefinition { Height = GridLength.Auto },
                new RowDefinition { Height = GridLength.Auto },
                new RowDefinition(),
            },
        };
        root.Children.Add(header);
        Grid.SetRow(refreshBar, 1);
        root.Children.Add(refreshBar);
        Grid.SetRow(content, 2);
        root.Children.Add(content);
        Content = root;

        BuildSortMenu();
        BuildListHeader();
        ApplyView();
        UpdateFilterLabel();
        KeyDown += OnKeyDown;

        AppHost.TilesResized += (_, _) => grid.TileWidthSetting = Services.Settings.TileWidth;
        searchDebounce = DispatcherQueue.CreateTimer();
        searchDebounce.Interval = TimeSpan.FromMilliseconds(150);
        searchDebounce.IsRepeating = false;
        searchDebounce.Tick += (_, _) =>
        {
            if (shown)
            {
                _ = Log.Guard("next-library", () => ApplyFilterAsync(animate: false));
            }
        };

        EnsureModel();
        AppHost.EngineReady += OnEngineReady;
        Ui.ReaderClosed += (_, _) => model?.ReaderClosed();
        App.MainWindow.Shell.ContentClassChanged += (_, _) => ApplyWidthClass();
        Loaded += (_, _) => ApplyWidthClass();
        ApplyWidthClass();
        filter = App.MainWindow.SearchText.Trim();
        App.MainWindow.SearchChanged += (_, text) =>
        {
            filter = text.Trim();
            searchDebounce.Stop();
            searchDebounce.Start();
        };
    }

    internal StackPanel Tools { get; }

    private void ApplyWidthClass()
    {
        var pad = Tz.Space.Page(App.MainWindow.Shell.ContentClass);
        header.Margin = new Thickness(pad, Tz.Space.PageTop, pad, Tz.Space.Compact);
        refreshBar.Margin = new Thickness(pad, Tz.Space.XSmall, pad, Tz.Space.XSmall);
        listHeader.Margin = new Thickness(pad, 0, pad, 0);
        list.Padding = new Thickness(pad, 0, pad, Tz.Space.ListEnd);
        if (listHeader.ColumnDefinitions.Count > 0)
        {
            LibraryListRow.Fit(listHeader);
        }
        foreach (var row in rows.Values)
        {
            row.Fit();
        }
        grid.SetSidePadding(pad);
    }

    public void OnShown()
    {
        shown = true;
        EnsureModel();
        model?.Activate();
        if (model is { Loaded: true } && filter != appliedFilter)
        {
            _ = Log.Guard("next-library", () => ApplyFilterAsync(animate: false));
        }
    }

    public void OnHidden()
    {
        shown = false;
        model?.Deactivate();
    }

    private void EnsureModel()
    {
        if (model is not null || Services.Engine is not { } engine)
        {
            return;
        }
        model = new Tsuzuki.Presentation.LibraryViewModel(engine.Library, engine.Sources.DisplayName, new DispatcherUi(DispatcherQueue), () => Ui.ReaderOpen, downloaded: engine.Downloads.DownloadedMangaIds);
        _ = model.SetQueryAsync(CurrentQuery());
        model.Changed += (_, change) => OnModelChanged(change);
        engine.Downloads.Changed += (_, _) =>
        {
            if (FilterTokens.Contains("downloaded"))
            {
                Ui.Enqueue(DispatcherQueue, () => _ = Log.Guard("next-library", () => ApplyFilterAsync(animate: false)), "next-library-downloads");
            }
        };
        if (shown)
        {
            model.Activate();
        }
    }

    public IEnumerable<FrameworkElement> CoversOf(long mangaId)
    {
        var listMode = Services.Settings.LibraryView == "list";
        foreach (var container in realized)
        {
            if (rows.TryGetValue(container, out var row) && row.Data?.MangaId == mangaId)
            {
                yield return row.CoverElement;
            }
        }
        if (listMode)
        {
            yield break;
        }
        foreach (var (tile, _) in grid.RealizedTiles())
        {
            if (tile.Data?.MangaId == mangaId)
            {
                yield return tile.CoverElement;
            }
        }
    }

    private void OnEngineReady(object? sender, EventArgs e)
    {
        EnsureModel();
        model?.Invalidate();
    }

    private void BuildCategories()
    {
        var uncategorized = all.Any(e => e.CategoryUids.Count == 0);
        App.MainWindow.Shell.Pane.SetCategories(categories, uncategorized);
        var selected = Services.Settings.LibraryCategory;
        if (selected is long uid && (uid == 0 ? !uncategorized || categories.Count == 0 : categories.All(c => c.Uid != uid)))
        {
            Services.Settings.LibraryCategory = null;
            Services.Settings.Save();
        }
        UpdateCategoryTitle();
    }

    private void UpdateCategoryTitle()
    {
        pageTitle.Text = Services.Settings.LibraryCategory switch
        {
            null => categories.Count == 0 ? "Library" : "All",
            0 => "Uncategorized",
            var uid => categories.FirstOrDefault(c => c.Uid == uid)?.Name ?? "Library",
        };
        ToolTipService.SetToolTip(pageTitle, pageTitle.Text);
        // This page also refreshes in the background, while another one is open.
        if (App.MainWindow.Nav.CurrentRoot == "library")
        {
            App.MainWindow.Shell.Pane.Select("library");
        }
    }

    internal Task SelectCategoryAsync()
    {
        UpdateCategoryTitle();
        return ApplyFilterAsync(animate: true);
    }

    private void BuildSortMenu()
    {
        sortMenu.Items.Clear();
        foreach (var (key, label) in Sorts)
        {
            var item = new ToggleMenuFlyoutItem { Text = label, IsChecked = Services.Settings.LibrarySort == key };
            item.Click += (_, _) => SetSort(key);
            sortMenu.Items.Add(item);
        }
        var current = Sorts.FirstOrDefault(s => s.Key == Services.Settings.LibrarySort).Label ?? Sorts[0].Label;
        AutomationProperties.SetName(sortButton, $"Sort, {current}");
        ToolTipService.SetToolTip(sortButton, $"Sort: {current}");
    }

    private void SetSort(string key)
    {
        Services.Settings.LibrarySort = key;
        Services.Settings.Save();
        BuildSortMenu();
        BuildListHeader();
        _ = Log.Guard("next-library", () => ApplyFilterAsync(animate: true));
    }

    private void BuildListHeader()
    {
        listHeader.Children.Clear();
        (string Label, string? Sort)[] columns = [("Title", "title"), ("Source", "source"), ("Unread", "unread"), ("Last read", "recent"), ("Progress", "progress"), ("Next chapter", null)];
        for (var i = 0; i < columns.Length; i++)
        {
            var (label, sort) = columns[i];
            FrameworkElement cell;
            if (sort is null)
            {
                cell = new TextBlock { Text = label, Style = LibraryActions.Style("TzCaption"), Foreground = LibraryActions.Brush("TextFillColorSecondaryBrush"), VerticalAlignment = VerticalAlignment.Center };
            }
            else
            {
                var active = Services.Settings.LibrarySort == sort;
                var panel = new StackPanel { Orientation = Orientation.Horizontal, Spacing = Tz.Space.Compact };
                panel.Children.Add(new TextBlock { Text = label, Style = LibraryActions.Style("TzCaption"), Foreground = LibraryActions.Brush(active ? "TextFillColorPrimaryBrush" : "TextFillColorSecondaryBrush") });
                if (active)
                {
                    panel.Children.Add(new FontIcon { Glyph = sort == "title" ? Icons.ChevronUp : Icons.ChevronDown, FontFamily = LibraryActions.Symbols, FontSize = Tz.Icon.Tiny });
                }
                var button = new Button
                {
                    Content = panel,
                    Background = new SolidColorBrush(Microsoft.UI.Colors.Transparent),
                    BorderThickness = new Thickness(0),
                    Padding = new Thickness(Tz.Space.XSmall, Tz.Space.Tiny, Tz.Space.XSmall, Tz.Space.Tiny),
                    Margin = new Thickness(-Tz.Space.XSmall, 0, 0, 0),
                };
                AutomationProperties.SetName(button, active ? $"{label}, sorted" : $"Sort by {label}");
                button.Click += (_, _) => SetSort(sort);
                cell = button;
            }
            Grid.SetColumn(cell, i + 1);
            listHeader.Children.Add(cell);
        }
        LibraryListRow.Fit(listHeader);
    }

    private void BuildMoreMenu()
    {
        moreMenu.Items.Clear();
        var listMode = Services.Settings.LibraryView == "list";
        foreach (var (label, view, titles) in new[] { ("Covers only", "grid", false), ("Covers with titles", "grid", true), ("List", "list", grid.Titles) })
        {
            var item = new RadioMenuFlyoutItem { Text = label, GroupName = "LibraryView", IsChecked = view == "list" ? listMode : !listMode && grid.Titles == titles };
            item.Click += (_, _) => SetView(view, titles);
            moreMenu.Items.Add(item);
        }
        moreMenu.Items.Add(new MenuFlyoutSeparator());
        var select = new ToggleMenuFlyoutItem { Text = "Select titles", IsChecked = selecting };
        select.Click += (_, _) => SetSelecting(!selecting);
        moreMenu.Items.Add(select);
        var refresh = new MenuFlyoutItem { Text = "Check for new chapters", IsEnabled = !refreshing };
        refresh.Click += (_, _) => _ = Log.Guard("next-library-refresh", RefreshFromSourcesAsync);
        moreMenu.Items.Add(refresh);
    }

    internal void SetView(string view, bool titles)
    {
        Services.Settings.LibraryView = view;
        Services.Settings.LibraryTitles = titles;
        Services.Settings.Save();
        grid.Titles = titles;
        ApplyView();
        if (source.Count > 0)
        {
            StaggerRealized(view == "list" ? 16 : 28);
        }
    }

    private void ApplyView()
    {
        var listMode = Services.Settings.LibraryView == "list";
        grid.Visibility = listMode ? Visibility.Collapsed : Visibility.Visible;
        listPane.Visibility = listMode ? Visibility.Visible : Visibility.Collapsed;
        if (selecting)
        {
            if (listMode)
            {
                list.SelectedItems.Clear();
            }
            else
            {
                grid.ClearSelection();
            }
            ApplySelectionMode();
        }
    }

    private HashSet<string> FilterTokens => Services.Settings.LibraryFilter.Split(';', StringSplitOptions.RemoveEmptyEntries).ToHashSet();

    private void SetFilterToken(string prefix, string? token)
    {
        var tokens = FilterTokens;
        tokens.RemoveWhere(t => t == prefix || t.StartsWith(prefix + "=", StringComparison.Ordinal));
        if (token is not null)
        {
            tokens.Add(token);
        }
        Services.Settings.LibraryFilter = string.Join(';', tokens.Order(StringComparer.Ordinal));
        Services.Settings.Save();
        UpdateFilterLabel();
        _ = Log.Guard("next-library", () => ApplyFilterAsync(animate: true));
    }

    private static long? TokenValue(HashSet<string> tokens, string prefix) =>
        tokens.FirstOrDefault(t => t.StartsWith(prefix + "=", StringComparison.Ordinal)) is { } t && long.TryParse(t[(prefix.Length + 1)..], out var value) ? value : null;

    private void UpdateFilterLabel()
    {
        var active = FilterTokens.Count;
        filterButton.Foreground = LibraryActions.Brush(active == 0 ? "TzTextSecondary" : "TzAccent");
        AutomationProperties.SetName(filterButton, active == 0 ? "Filter" : $"Filter, {active} active");
        ToolTipService.SetToolTip(filterButton, active == 0 ? "Filter titles" : $"Filter titles, {active} active");
    }

    private void BuildFilterMenu()
    {
        filterMenu.Items.Clear();
        var tokens = FilterTokens;
        var unread = new ToggleMenuFlyoutItem { Text = "Unread only", IsChecked = tokens.Contains("unread") };
        unread.Click += (_, _) => SetFilterToken("unread", unread.IsChecked ? "unread" : null);
        var readable = new ToggleMenuFlyoutItem { Text = "Readable on this PC", IsChecked = tokens.Contains("readable") };
        readable.Click += (_, _) => SetFilterToken("readable", readable.IsChecked ? "readable" : null);
        var downloadedOnly = new ToggleMenuFlyoutItem { Text = "Downloaded", IsChecked = tokens.Contains("downloaded") };
        downloadedOnly.Click += (_, _) => SetFilterToken("downloaded", downloadedOnly.IsChecked ? "downloaded" : null);
        var merged = new ToggleMenuFlyoutItem { Text = "Merged", IsChecked = tokens.Contains("merged") };
        merged.Click += (_, _) => SetFilterToken("merged", merged.IsChecked ? "merged" : null);
        filterMenu.Items.Add(unread);
        filterMenu.Items.Add(readable);
        filterMenu.Items.Add(downloadedOnly);
        filterMenu.Items.Add(merged);
        filterMenu.Items.Add(new MenuFlyoutSeparator());

        var status = TokenValue(tokens, "status");
        var statusMenu = new MenuFlyoutSubItem { Text = status is { } st ? $"Status: {Statuses.FirstOrDefault(x => (long)x.Status == st).Label}" : "Status" };
        var anyStatus = new ToggleMenuFlyoutItem { Text = "Any status", IsChecked = status is null };
        anyStatus.Click += (_, _) => SetFilterToken("status", null);
        statusMenu.Items.Add(anyStatus);
        foreach (var (value, label) in Statuses)
        {
            var item = new ToggleMenuFlyoutItem { Text = label, IsChecked = status == (long)value };
            item.Click += (_, _) => SetFilterToken("status", $"status={(long)value}");
            statusMenu.Items.Add(item);
        }
        filterMenu.Items.Add(statusMenu);

        var sourceId = TokenValue(tokens, "source");
        var names = all.Select(e => e.Source).Distinct()
            .Select(id => (Id: id, Name: Services.Engine?.Sources.DisplayName(id) ?? id.ToString()))
            .OrderBy(x => x.Name, StringComparer.CurrentCultureIgnoreCase)
            .ToList();
        var sourceMenu = new MenuFlyoutSubItem { Text = sourceId is { } sid && names.FirstOrDefault(n => n.Id == sid).Name is { } chosen ? $"Source: {chosen}" : "Source" };
        var anySource = new ToggleMenuFlyoutItem { Text = "Any source", IsChecked = sourceId is null };
        anySource.Click += (_, _) => SetFilterToken("source", null);
        sourceMenu.Items.Add(anySource);
        foreach (var (id, name) in names)
        {
            var item = new ToggleMenuFlyoutItem { Text = name, IsChecked = sourceId == id };
            item.Click += (_, _) => SetFilterToken("source", $"source={id}");
            sourceMenu.Items.Add(item);
        }
        filterMenu.Items.Add(sourceMenu);

        if (tokens.Count > 0)
        {
            filterMenu.Items.Add(new MenuFlyoutSeparator());
            var clear = new MenuFlyoutItem { Text = "Clear filters", Icon = LibraryActions.Glyph(Icons.Close) };
            clear.Click += (_, _) =>
            {
                Services.Settings.LibraryFilter = string.Empty;
                Services.Settings.Save();
                UpdateFilterLabel();
                _ = Log.Guard("next-library", () => ApplyFilterAsync(animate: true));
            };
            filterMenu.Items.Add(clear);
        }
    }

    private Tsuzuki.Presentation.LibraryQuery CurrentQuery()
    {
        var tokens = FilterTokens;
        return new Tsuzuki.Presentation.LibraryQuery(
            Services.Settings.LibraryCategory,
            filter,
            Services.Settings.LibrarySort,
            tokens.Contains("unread"),
            tokens.Contains("readable"),
            TokenValue(tokens, "status"),
            TokenValue(tokens, "source"),
            tokens.Contains("downloaded"),
            tokens.Contains("merged"));
    }

    private Task ApplyFilterAsync(bool animate)
    {
        if (model is null)
        {
            return Task.CompletedTask;
        }
        animateNext |= animate;
        return model.SetQueryAsync(CurrentQuery());
    }

    private void OnModelChanged(Tsuzuki.Presentation.LibraryViewChange change)
    {
        if (!DispatcherQueue.HasThreadAccess)
        {
            Ui.Enqueue(DispatcherQueue, () => OnModelChanged(change), "next-library-model");
            return;
        }
        if (model is not { } current)
        {
            return;
        }
        all = current.All;
        categories = current.Categories;
        loaded = current.Loaded;
        if (change.Kind is Tsuzuki.Presentation.LibraryViewChangeKind.Loaded or Tsuzuki.Presentation.LibraryViewChangeKind.Updated)
        {
            BuildCategories();
        }
        if (loaded)
        {
            loadingRing.IsActive = false;
            loadingRing.Visibility = Visibility.Collapsed;
        }
        var animate = loaded && (animateNext || firstLoad);
        if (loaded)
        {
            animateNext = false;
            firstLoad = false;
        }
        var items = current.Visible.Select(ToTile).ToList();
        var text = current.Query.Search;
        var tokens = FilterTokens;
        var nextShape = $"{current.Query.Sort}|{current.Query.Category?.ToString() ?? "-"}|{Services.Settings.LibraryFilter}";
        if (shape.Length > 0 && nextShape == shape)
        {
            SyncIncremental(source, items);
        }
        else
        {
            shape = nextShape;
            source.ReplaceAll(items);
        }
        appliedFilter = text;
        var empty = all.Count == 0;
        emptyState.Visibility = items.Count == 0 && loaded ? Visibility.Visible : Visibility.Collapsed;
        listHeader.Visibility = items.Count == 0 ? Visibility.Collapsed : Visibility.Visible;
        emptyTitle.Text = empty ? "Your library is empty" : "Nothing here";
        emptyBody.Text = empty
            ? "Find something to read, or bring your library in from a backup."
            : text.Length > 0 ? $"No titles match “{text}”." : tokens.Count > 0 ? "No titles match these filters." : "No titles in this category yet.";
        emptyActions.Visibility = empty ? Visibility.Visible : Visibility.Collapsed;
        UpdateSelectionBar();
        if (animate && items.Count > 0)
        {
            StaggerRealized(Services.Settings.LibraryView == "list" ? 16 : 28);
        }
    }

    private static TileData ToTile(LibraryEntry e)
    {
        var (read, total) = LibraryActions.Progress(e);
        var caption = total == 0 ? "No chapters yet"
            : read == 0 ? $"{total:N0} chapters"
            : e.UnreadCount == 0 ? $"Caught up, {total:N0} ch."
            : $"Ch. {read:N0} of {total:N0}";
        return new TileData(e.MangaId, e.Title, e.ThumbnailUrl, caption, e.UnreadCount, !e.Readable, e.IsMerged, Tag: e, InLibrary: true, Source: e.Source) { CoverSource = e.CoverSource };
    }

    private static bool SameTile(TileData a, TileData b) =>
        a.MangaId == b.MangaId && a.Title == b.Title && a.Caption == b.Caption && a.Badge == b.Badge
        && a.ThumbnailUrl == b.ThumbnailUrl && a.SourceMissing == b.SourceMissing && a.Merged == b.Merged && Equals(a.Tag, b.Tag);

    private static void SyncIncremental(BulkObservableCollection<TileData> current, IReadOnlyList<TileData> targets)
    {
        var targetMap = new Dictionary<long, (int Index, TileData Tile)>(targets.Count);
        for (var i = 0; i < targets.Count; i++)
        {
            targetMap[targets[i].MangaId] = (i, targets[i]);
        }
        var kept = 0;
        for (var i = 0; i < current.Count; i++)
        {
            if (targetMap.ContainsKey(current[i].MangaId))
            {
                kept++;
            }
        }
        var churn = current.Count - kept + targets.Count - kept;
        if (churn * 4 > Math.Max(current.Count, targets.Count))
        {
            current.ReplaceAll(targets);
            return;
        }
        for (var i = current.Count - 1; i >= 0; i--)
        {
            if (!targetMap.ContainsKey(current[i].MangaId))
            {
                current.RemoveAt(i);
            }
        }
        for (var i = 0; i < targets.Count; i++)
        {
            var target = targets[i];
            if (i < current.Count && current[i].MangaId == target.MangaId)
            {
                if (!SameTile(current[i], target))
                {
                    current[i] = target;
                }
                continue;
            }
            var existingIndex = -1;
            for (var j = i + 1; j < current.Count; j++)
            {
                if (current[j].MangaId == target.MangaId)
                {
                    existingIndex = j;
                    break;
                }
            }
            if (existingIndex >= 0)
            {
                current.Move(existingIndex, i);
                if (!SameTile(current[i], target))
                {
                    current[i] = target;
                }
            }
            else
            {
                current.Insert(i, target);
            }
        }
    }

    private void StaggerRealized(int take)
    {
        Ui.Enqueue(DispatcherQueue, DispatcherQueuePriority.Low, () =>
        {
            var listMode = Services.Settings.LibraryView == "list";
            List<UIElement> visible;
            if (listMode)
            {
                visible = realized.Where(rows.ContainsKey)
                    .Select(c => (Element: (UIElement)rows[c], Index: list.IndexFromContainer(c)))
                    .Where(x => x.Index >= 0)
                    .OrderBy(x => x.Index)
                    .Take(take)
                    .Select(x => x.Element)
                    .ToList();
            }
            else
            {
                visible = grid.RealizedTilesInVisualOrder()
                    .Where(x => x.Index >= 0)
                    .Take(take)
                    .Select(x => (UIElement)x.Tile)
                    .ToList();
            }
            _ = Motion.Stagger(visible, TimeSpan.FromMilliseconds(18), rise: 12);
        }, "next-library-stagger");
    }

    private void OnListContainerChanging(ListViewBase sender, ContainerContentChangingEventArgs args)
    {
        if (args.ItemContainer is not { } container || container.ContentTemplateRoot is not Grid host)
        {
            return;
        }
        if (!rows.TryGetValue(container, out var row))
        {
            row = new LibraryListRow();
            row.Clicked += (_, r) => OpenDetails(r.Data, r.CoverElement);
            host.Children.Add(row);
            rows[container] = row;
        }
        args.Handled = true;
        if (args.InRecycleQueue)
        {
            realized.Remove(container);
            return;
        }
        row.Data = (TileData)args.Item;
        row.SelectionActive = selecting;
        container.IsTabStop = selecting;
        realized.Add(container);
    }

    private static void OpenDetails(TileData? data, FrameworkElement cover)
    {
        if (data is not null)
        {
            _ = Log.Guard("next-library-open", () => AppNav.OpenDetailsAsync(data.MangaId, cover));
        }
    }

    private void SetSelecting(bool on)
    {
        if (selecting == on)
        {
            return;
        }
        selecting = on;
        ApplySelectionMode();
        UpdateSelectionBar();
        if (on)
        {
            selectionBar.Visibility = Visibility.Visible;
            if (!Motion.Reduced)
            {
                _ = Motion.FadeIn(selectionBar, Motion.Short4, 12);
            }
        }
        else
        {
            selectionBar.Visibility = Visibility.Collapsed;
        }
    }

    private void ApplySelectionMode()
    {
        var listMode = Services.Settings.LibraryView == "list";
        grid.SelectionActive = selecting && !listMode;
        list.SelectionMode = selecting && listMode ? ListViewSelectionMode.Multiple : ListViewSelectionMode.None;
        foreach (var container in rows.Keys)
        {
            rows[container].SelectionActive = selecting;
            ((Control)container).IsTabStop = selecting;
        }
    }

    private List<TileData> Selected =>
        Services.Settings.LibraryView == "list"
            ? list.SelectedItems.OfType<TileData>().ToList()
            : grid.SelectedItems is { Count: > 0 } selected ? [.. selected] : [];

    private void UpdateSelectionBar()
    {
        if (!selecting)
        {
            return;
        }
        var count = Selected.Count;
        selectionCount.Text = count == 0 ? "None selected" : $"{count:N0} selected";
        foreach (var command in selectionCommands)
        {
            command.IsEnabled = count > 0;
        }
    }

    private void OnKeyDown(object sender, KeyRoutedEventArgs e)
    {
        if (e.Key == VirtualKey.Escape && selecting)
        {
            e.Handled = true;
            SetSelecting(false);
        }
    }

    private async Task SetSelectedReadAsync(bool read)
    {
        if (Services.Engine is not { } engine || Selected is not { Count: > 0 } selected)
        {
            return;
        }
        List<long> ids = [];
        foreach (var data in selected)
        {
            ids.AddRange((await engine.Library.GetChaptersAsync(data.MangaId)).Where(c => c.Read != read).Select(c => c.ChapterId));
        }
        if (ids.Count > 0)
        {
            await engine.Library.SetChaptersReadAsync(ids, read);
        }
        Toasts.Show(read ? $"Marked {selected.Count:N0} {Titles(selected.Count)} as read" : $"Marked {selected.Count:N0} {Titles(selected.Count)} as unread", null, read ? Icons.CheckCheck : Icons.Check, seconds: 3);
        SetSelecting(false);
    }

    private async Task ShowBulkCategoriesAsync(FrameworkElement anchor)
    {
        if (Services.Engine is not { } engine || Selected is not { Count: > 0 } selected)
        {
            return;
        }
        var current = await engine.Library.GetCategoriesAsync();
        var members = selected.ToDictionary(d => d.MangaId, d => (d.Tag as LibraryEntry)?.CategoryUids.ToHashSet() ?? []);
        var menu = new MenuFlyout { Placement = FlyoutPlacementMode.Top };
        async Task ApplyAsync(long uid, bool add)
        {
            foreach (var (mangaId, set) in members)
            {
                if (add ? set.Add(uid) : set.Remove(uid))
                {
                    await engine.Library.SetMangaCategoriesAsync(mangaId, set.ToList());
                }
            }
        }
        foreach (var category in current.OrderBy(c => c.Order))
        {
            var item = new ToggleMenuFlyoutItem { Text = category.Name, IsChecked = members.Values.All(s => s.Contains(category.Uid)) };
            item.Click += (_, _) => _ = Log.Guard("next-library-categories", () => ApplyAsync(category.Uid, item.IsChecked));
            menu.Items.Add(item);
        }
        if (current.Count > 0)
        {
            menu.Items.Add(new MenuFlyoutSeparator());
        }
        var create = new MenuFlyoutItem { Text = "New category…", Icon = LibraryActions.Glyph(Icons.Plus) };
        create.Click += (_, _) => _ = Log.Guard("next-library-categories", async () =>
        {
            var name = await Dialogs.PromptAsync("New category", "Name", "Create");
            if (!string.IsNullOrWhiteSpace(name))
            {
                var category = await engine.Library.CreateCategoryAsync(name.Trim());
                await ApplyAsync(category.Uid, true);
            }
        });
        menu.Items.Add(create);
        menu.ShowAt(anchor);
    }

    private async Task RemoveSelectedAsync()
    {
        if (Services.Engine is not { } engine || Selected is not { Count: > 0 } selected)
        {
            return;
        }
        var title = selected.Count == 1 ? selected[0].Title : $"{selected.Count:N0} titles";
        if (!await Dialogs.ConfirmDestructiveAsync($"Remove {title} from library?", "Your reading progress is kept." + (AppHost.PhonePaired ? " Your phone drops them from its library at the next sync." : string.Empty), "Remove", "Keep"))
        {
            return;
        }
        foreach (var data in selected)
        {
            await engine.Library.SetFavoriteAsync(data.MangaId, false);
        }
        Toasts.Show($"Removed {title} from your library", null, Icons.Close);
        SetSelecting(false);
    }

    private static string Titles(int count) => count == 1 ? "title" : "titles";

    private async Task RefreshFromSourcesAsync()
    {
        if (Services.Engine is null || refreshing)
        {
            return;
        }
        refreshing = true;
        refreshProgress.IsIndeterminate = true;
        refreshBar.Message = string.Empty;
        refreshBar.IsOpen = true;
        var progress = new Progress<(int Done, int Total)>(p =>
        {
            if (p.Total > 0)
            {
                refreshProgress.IsIndeterminate = false;
                refreshProgress.Maximum = p.Total;
                refreshProgress.Value = p.Done;
                refreshBar.Message = $"{p.Done:N0} of {p.Total:N0}";
            }
        });
        try
        {
            await LibraryUpdater.CheckNowAsync(progress);
        }
        finally
        {
            refreshing = false;
            refreshBar.IsOpen = false;
        }
    }

    private static AppBarButton Command(string glyph, string label)
    {
        var button = new AppBarButton { Label = label, Icon = LibraryActions.Glyph(glyph) };
        AutomationProperties.SetName(button, label);
        ToolTipService.SetToolTip(button, label);
        return button;
    }

    private static DataTemplate EmptyTemplate() => (DataTemplate)XamlReader.Load(
        """<DataTemplate xmlns="http://schemas.microsoft.com/winfx/2006/xaml/presentation"><Grid /></DataTemplate>""");

    private static Style ContainerStyle(Type type, Thickness margin)
    {
        var style = new Style(type);
        style.Setters.Add(new Setter(FrameworkElement.MarginProperty, margin));
        style.Setters.Add(new Setter(Control.PaddingProperty, new Thickness(0)));
        style.Setters.Add(new Setter(Control.IsTabStopProperty, false));
        style.Setters.Add(new Setter(Control.HorizontalContentAlignmentProperty, HorizontalAlignment.Stretch));
        style.Setters.Add(new Setter(Control.VerticalContentAlignmentProperty, VerticalAlignment.Top));
        return style;
    }
}
