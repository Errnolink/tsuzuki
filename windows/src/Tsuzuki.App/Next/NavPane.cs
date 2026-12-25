using System.Numerics;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Shapes;
using Tsuzuki.App.Controls;
using Tsuzuki.App.Design;

namespace Tsuzuki.App.Next;

public sealed partial class NavPane : Grid
{
    private static readonly TimeSpan IndicatorSlide = TimeSpan.FromMilliseconds(167);

    private sealed record PaneItem(string Key, string Label, Button Button, TextBlock Text);

    private sealed record Counter(TextBlock Text, Ellipse Dot);

    private readonly Dictionary<string, PaneItem> items = [];
    private readonly List<(long Id, PaneItem Item)> sourceItems = [];
    private readonly StackPanel top = new();
    private readonly StackPanel footer = new();
    private readonly StackPanel sources = new() { Visibility = Visibility.Collapsed };
    private readonly ScrollViewer scroller;
    private readonly Border indicator;
    private readonly Button chevron = ToolButton.Create(Icons.ChevronDown, "Show sources");
    private readonly Counter updatesCounter;
    private readonly Counter downloadsCounter;
    private readonly Ellipse statusDot = new() { Width = Tz.Size.Dot, Height = Tz.Size.Dot, VerticalAlignment = VerticalAlignment.Center, HorizontalAlignment = HorizontalAlignment.Center };
    private readonly TextBlock statusText = ShellTheme.Text(string.Empty, "TzCaption");
    private readonly Grid statusRow;
    private string? selected;
    private long? selectedSource;
    private bool compact;
    private bool sourcesOpen;
    private int updates;
    private int downloads;
    private FrameworkElement? indicatorTarget;
    private Vector3 indicatorAt = new(float.NaN);

    public event EventHandler<string>? Navigate;
    public event EventHandler<long>? SourceInvoked;

    public NavPane()
    {
        RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
        RowDefinitions.Add(new RowDefinition { Height = new GridLength(1, GridUnitType.Star) });
        RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
        Children.Add(BuildHeader());
        Padding = new Thickness(0, Tz.Space.XSmall, 0, 0);
        AutomationProperties.SetName(this, "Navigation");
        AutomationProperties.SetLandmarkType(this, Microsoft.UI.Xaml.Automation.Peers.AutomationLandmarkType.Navigation);

        top.XYFocusKeyboardNavigation = XYFocusKeyboardNavigationMode.Enabled;
        footer.XYFocusKeyboardNavigation = XYFocusKeyboardNavigationMode.Enabled;

        AddItem(top, "home", Icons.House, "Home");
        updatesCounter = AddCounter(AddItem(top, "updates", Icons.Bell, "Updates"));

        var browse = MakeItem("browse", Icons.Globe, "Browse");
        chevron.HorizontalAlignment = HorizontalAlignment.Right;
        chevron.Margin = new Thickness(0, 0, Tz.Space.Small, 0);
        chevron.Click += (_, _) => SetSourcesOpen(!sourcesOpen);
        var browseRow = new Grid();
        browseRow.Children.Add(browse.Button);
        browseRow.Children.Add(chevron);
        top.Children.Add(browseRow);
        top.Children.Add(sources);
        UpdateChevron();
        top.Children.Add(MakeItem("extensions", Icons.Puzzle, "Extensions", child: true).Button);
        BuildLibrary();
        AddItem(top, "history", Icons.History, "History");
        downloadsCounter = AddCounter(AddItem(top, "downloads", Icons.ArrowDownToLine, "Downloads"));
        AddItem(footer, "settings", Icons.Settings, "Settings");

        AddItem(footer, "devices", Icons.Smartphone, "Devices");
        footer.Children.Add(BuildCommands());

        statusRow = new Grid { Margin = new Thickness(Tz.Space.XSmall, Tz.Space.Compact, Tz.Space.Medium, Tz.Space.Medium), MinHeight = Tz.Size.Badge };
        statusRow.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(Tz.Size.NavIcon) });
        statusRow.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        statusText.Foreground = ShellTheme.Brush("TextFillColorSecondaryBrush");
        statusText.VerticalAlignment = VerticalAlignment.Center;
        Grid.SetColumn(statusText, 1);
        statusRow.Children.Add(statusDot);
        statusRow.Children.Add(statusText);

        var footerHost = new StackPanel();
        footerHost.Children.Add(new Border { Height = Tz.Space.Hairline, Margin = new Thickness(Tz.Space.Medium, Tz.Space.XSmall, Tz.Space.Medium, Tz.Space.XSmall), Background = ShellTheme.Brush("DividerStrokeColorDefaultBrush") });
        footerHost.Children.Add(footer);
        footerHost.Children.Add(statusRow);
        Grid.SetRow(footerHost, 2);

        scroller = new ScrollViewer
        {
            Content = top,
            HorizontalScrollBarVisibility = ScrollBarVisibility.Disabled,
            VerticalScrollBarVisibility = ScrollBarVisibility.Auto,
        };
        scroller.ViewChanged += (_, _) => PlaceIndicator(animate: false);

        indicator = new Border
        {
            Width = Tz.Size.Progress,
            Height = Tz.Size.GlyphBox,
            CornerRadius = Design.Tz.Radius("TzHairlineRadius"),
            Background = ShellTheme.Brush("AccentFillColorDefaultBrush"),
            HorizontalAlignment = HorizontalAlignment.Left,
            VerticalAlignment = VerticalAlignment.Top,
            IsHitTestVisible = false,
            Opacity = 0,
        };
        Grid.SetRowSpan(indicator, 3);
        Grid.SetRow(scroller, 1);
        ApplyGroups();

        Children.Add(scroller);
        Children.Add(footerHost);
        Children.Add(indicator);
        LayoutUpdated += (_, _) => PlaceIndicator(animate: false);
        SetStatus(SyncChipState.Starting, "Starting sync", "starting");
    }

    public bool Compact
    {
        get => compact;
        set
        {
            if (compact == value)
            {
                return;
            }
            compact = value;
            ApplyCompact();
        }
    }

    public string Label(string key) => items.TryGetValue(key, out var item) ? item.Label : key;

    public void Select(string key)
    {
        selected = key;
        ShowUpdatesCounter();
        if (key == "browse" && Services.Settings.BrowseSource is { } source)
        {
            selectedSource = source;
        }
        ApplySelection(animate: true);
    }

    public void SelectSource(long sourceId)
    {
        selectedSource = sourceId;
        selected = "browse";
        ShowUpdatesCounter();
        ApplySelection(animate: true);
    }

    public void SetSources(IReadOnlyList<(long Id, string Label, string? IconUrl)> list)
    {
        sources.Children.Clear();
        sourceItems.Clear();
        foreach (var (id, label, iconUrl) in list)
        {
            var button = ItemButton(ItemRow(SourceIcon(iconUrl), label, child: true, out var text), label);
            ToolTipService.SetToolTip(button, label);
            AutomationProperties.SetName(button, $"Browse {label}");
            button.Click += (_, _) => SourceInvoked?.Invoke(this, id);
            sources.Children.Add(button);
            sourceItems.Add((id, new PaneItem("source", label, button, text)));
        }
        ApplyGroups();
        ApplySelection(animate: false);
    }

    public void SetDownloads(int count)
    {
        downloads = count;
        Show(downloadsCounter, count);
        var button = items["downloads"].Button;
        AutomationProperties.SetName(button, count > 0 ? $"Downloads, {count} in the queue" : "Downloads");
        if (compact)
        {
            ToolTipService.SetToolTip(button, count > 0 ? $"Downloads, {count} in the queue" : "Downloads");
        }
    }

    // Updates already spells out the unread count in its page heading.
    private void ShowUpdatesCounter() => Show(updatesCounter, selected == "updates" ? 0 : updates);

    public void SetUpdates(int count)
    {
        updates = count;
        ShowUpdatesCounter();
        var button = items["updates"].Button;
        AutomationProperties.SetName(button, count > 0 ? $"Updates, {count} unread" : "Updates");
        if (compact)
        {
            ToolTipService.SetToolTip(button, count > 0 ? $"Updates, {count} unread" : "Updates");
        }
    }

    public void SetStatus(SyncChipState state, string status, string description)
    {
        statusRow.Visibility = state == SyncChipState.Error ? Visibility.Visible : Visibility.Collapsed;
        statusText.Text = status;
        statusDot.Fill = statusText.Foreground = ShellTheme.Brush("SystemFillColorCriticalBrush");
        ToolTipService.SetToolTip(statusRow, "Phone sync: " + description);
        AutomationProperties.SetName(statusRow, "Phone sync: " + description);
    }

    private static Counter AddCounter(PaneItem item)
    {
        var text = ShellTheme.Text(string.Empty, "TzCaption");
        text.VerticalAlignment = VerticalAlignment.Center;
        text.Margin = new Thickness(0, 0, Tz.Space.Medium, 0);
        text.Visibility = Visibility.Collapsed;
        Grid.SetColumn(text, 2);
        // Centred on the icon's top right corner.
        var dot = new Ellipse
        {
            Width = Tz.Size.Mark,
            Height = Tz.Size.Mark,
            Fill = ShellTheme.Brush("AccentFillColorDefaultBrush"),
            HorizontalAlignment = HorizontalAlignment.Center,
            VerticalAlignment = VerticalAlignment.Center,
            Margin = new Thickness(Tz.Size.GlyphBox, 0, 0, Tz.Size.GlyphBox),
            Visibility = Visibility.Collapsed,
        };
        var content = (Grid)item.Button.Content;
        content.Children.Add(text);
        content.Children.Add(dot);
        return new Counter(text, dot);
    }

    private void Show(Counter counter, int count)
    {
        counter.Text.Text = count.ToString(System.Globalization.CultureInfo.CurrentCulture);
        counter.Text.Visibility = count > 0 && !compact ? Visibility.Visible : Visibility.Collapsed;
        counter.Dot.Visibility = count > 0 && compact ? Visibility.Visible : Visibility.Collapsed;
    }

    private PaneItem AddItem(Panel host, string key, string glyph, string label)
    {
        var item = MakeItem(key, glyph, label);
        host.Children.Add(item.Button);
        return item;
    }

    private static Grid ItemRow(FrameworkElement icon, string label, bool child, out TextBlock text)
    {
        var grid = new Grid { Margin = new Thickness(child ? Tz.Size.NavIcon : 0, 0, child ? Tz.Space.Small : 0, 0) };
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(Tz.Size.NavIcon) });
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        icon.HorizontalAlignment = HorizontalAlignment.Center;
        icon.VerticalAlignment = VerticalAlignment.Center;
        text = ShellTheme.Text(label, "TzBody");
        text.VerticalAlignment = VerticalAlignment.Center;
        text.Margin = new Thickness(0, Tz.Space.Tiny, 0, -Tz.Space.Tiny);
        Grid.SetColumn(text, 1);
        grid.Children.Add(icon);
        grid.Children.Add(text);
        return grid;
    }

    private static FrameworkElement SourceIcon(string? url)
    {
        var book = ShellTheme.Glyph(Icons.Book, Tz.Icon.Medium);
        if (url is null)
        {
            return book;
        }
        var picture = new CoverImage { Width = Tz.Size.GlyphBox, Height = Tz.Size.GlyphBox, DecodeWidth = (int)Tz.Size.GlyphBox, Opacity = 0, Url = url };
        picture.ImageLoaded += (_, _) =>
        {
            book.Visibility = Visibility.Collapsed;
            picture.Opacity = 1;
        };
        return new Grid { Children = { book, picture } };
    }

    private PaneItem MakeItem(string key, string glyph, string label, bool child = false)
    {
        var row = ItemRow(ShellTheme.Glyph(glyph, child ? Tz.Icon.Medium : Tz.Icon.Large), label, child, out var text);
        var button = ItemButton(row, label);
        button.Tag = key;
        button.Click += OnItemClick;
        var item = new PaneItem(key, label, button, text);
        items[key] = item;
        return item;
    }

    private static Button ItemButton(UIElement content, string label)
    {
        var button = ShellTheme.Subtle(new Button
        {
            MinHeight = Tz.Size.NavItem,
            Margin = new Thickness(Tz.Space.XSmall, Tz.Space.Hairline, Tz.Space.XSmall, Tz.Space.Hairline),
            Padding = new Thickness(0),
            CornerRadius = Design.Tz.Radius("TzControlRadius"),
            HorizontalAlignment = HorizontalAlignment.Stretch,
            HorizontalContentAlignment = HorizontalAlignment.Stretch,
            VerticalContentAlignment = VerticalAlignment.Stretch,
            Content = content,
        });
        button.Resources["ButtonForeground"] = ShellTheme.Brush("TextFillColorPrimaryBrush");
        AutomationProperties.SetName(button, label);
        return button;
    }

    private void OnItemClick(object sender, RoutedEventArgs e)
    {
        if (sender is Button { Tag: string key })
        {
            if (key == "library" && compact)
            {
                OpenCategories();
                return;
            }
            if (key == "browse")
            {
                if (compact)
                {
                    var menu = new MenuFlyout();
                    var browse = new MenuFlyoutItem { Text = "Browse" };
                    browse.Click += (_, _) => Navigate?.Invoke(this, "browse");
                    menu.Items.Add(browse);
                    foreach (var (id, source) in sourceItems)
                    {
                        var choice = new MenuFlyoutItem { Text = source.Label };
                        choice.Click += (_, _) => SourceInvoked?.Invoke(this, id);
                        menu.Items.Add(choice);
                    }
                    var extensions = new MenuFlyoutItem { Text = "Extensions" };
                    extensions.Click += (_, _) => Navigate?.Invoke(this, "extensions");
                    menu.Items.Add(extensions);
                    menu.ShowAt(items[key].Button);
                    return;
                }
                SetSourcesOpen(true);
            }
            Navigate?.Invoke(this, key);
        }
    }

    private void SetSourcesOpen(bool open)
    {
        sourcesOpen = open;
        ApplyGroups();
        UpdateChevron();
        ApplySelection(animate: false);
    }

    private void UpdateChevron()
    {
        ((FontIcon)chevron.Content).Glyph = sourcesOpen ? Icons.ChevronUp : Icons.ChevronDown;
        var label = sourcesOpen ? "Hide sources" : "Show sources";
        AutomationProperties.SetName(chevron, label);
        ToolTipService.SetToolTip(chevron, label);
    }

    private void ApplyCompact()
    {
        foreach (var item in items.Values)
        {
            item.Text.Visibility = compact ? Visibility.Collapsed : Visibility.Visible;
            ToolTipService.SetToolTip(item.Button, compact ? item.Label : null);
        }
        ApplyGroups();
        statusText.Visibility = compact ? Visibility.Collapsed : Visibility.Visible;
        SetUpdates(updates);
        SetDownloads(downloads);
        ApplySelection(animate: false);
    }

    private void ApplySelection(bool animate)
    {
        var fill = ShellTheme.Brush("SubtleFillColorSecondaryBrush");
        var none = new SolidColorBrush(Microsoft.UI.Colors.Transparent);
        var sourceTarget = selected == "browse" && sourcesOpen && !compact
            ? sourceItems.FirstOrDefault(s => s.Id == selectedSource).Item
            : null;
        var category = selected == "library" && categoryList.Visibility == Visibility.Visible
            ? categoryButtons.FirstOrDefault(c => c.Uid == Services.Settings.LibraryCategory).Button : null;
        FrameworkElement? target = category;
        foreach (var (uid, button) in categoryButtons)
        {
            button.Background = button == category ? fill : none;
            AutomationProperties.SetItemStatus(button, button == category ? "Current category" : string.Empty);
        }
        foreach (var item in items.Values)
        {
            var on = (item.Key == selected || (selected == "extensions" && item.Key == "browse" && (compact || !sourcesOpen)))
                && item.Button.Visibility == Visibility.Visible && sourceTarget is null && category is null;
            item.Button.Background = on ? fill : none;
            AutomationProperties.SetItemStatus(item.Button, item.Key == selected ? "Current page" : string.Empty);
            if (on)
            {
                target = item.Button;
            }
        }
        foreach (var (_, item) in sourceItems)
        {
            var on = item == sourceTarget;
            item.Button.Background = on ? fill : none;
            AutomationProperties.SetItemStatus(item.Button, on ? "Current source" : string.Empty);
            if (on)
            {
                target = item.Button;
            }
        }
        indicatorTarget = target;
        PlaceIndicator(animate);
    }

    private void PlaceIndicator(bool animate)
    {
        if (indicatorTarget is not { } target || target.XamlRoot is null || target.ActualHeight <= 0)
        {
            indicator.Opacity = 0;
            indicatorAt = new(float.NaN);
            return;
        }
        var origin = target.TransformToVisual(this).TransformPoint(default);
        // The marker is laid out inside the padding, the transform is measured from the outer edge.
        var to = new Vector3((float)origin.X, (float)(origin.Y - Padding.Top + (target.ActualHeight - indicator.Height) / 2), 0);
        if (to == indicatorAt)
        {
            return;
        }
        var visual = Motion.VisualOf(indicator);
        var first = float.IsNaN(indicatorAt.X);
        var from = indicatorAt;
        indicatorAt = to;
        indicator.Opacity = 1;
        if (!animate || first || Motion.Reduced)
        {
            visual.StopAnimation("Translation");
            visual.Properties.InsertVector3("Translation", to);
            return;
        }
        visual.StartAnimation("Translation", Motion.Vector3(visual.Compositor, from, to, IndicatorSlide, Curve.StandardDecelerate));
    }
}
