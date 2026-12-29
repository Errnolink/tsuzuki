using System.Collections.ObjectModel;
using System.Collections.Specialized;
using System.ComponentModel;
using System.Numerics;
using Microsoft.UI.Text;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Controls.Primitives;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Shapes;
using Tsuzuki.App.Controls;
using Tsuzuki.App.Design;
using Tsuzuki.App.Navigation;
using Tsuzuki.App.Pages;
using Tsuzuki.Core.Library;
using Tsuzuki.Core.Sources;
using Tsuzuki.Presentation;
using Windows.ApplicationModel.DataTransfer;
using Windows.Foundation;
using Windows.System;
using Windows.UI;

namespace Tsuzuki.App.Next;

internal static class DetailsTheme
{
    public static readonly FontFamily Symbols = (FontFamily)Application.Current.Resources["TzIconFont"];

    public static Brush Brush(string key) => (Brush)Application.Current.Resources[key];

    public static Style Style(string key) => (Style)Application.Current.Resources[key];

    public static FontIcon Icon(string glyph, double size = 16) => new() { Glyph = glyph, FontFamily = Symbols, FontSize = size };
}

public sealed partial class DetailsPage : TzPage, ITzPage, ITransitionPage, ITransitionSkip
{
    private static double PadX => Tz.Space.Page(App.MainWindow.Shell.ContentClass);
    private static double BodyTop => Tz.Space.CoverTop;

    private readonly long mangaId;
    private readonly DetailsTransition transition;
    private readonly DetailsHeaderStyle headerStyle = Services.Settings.TitleHeader ?? Tz.Layout.TitleHeader;
    private double? coverRatio;
    private readonly Task<DetailsSnapshot?> snapshot;
    private readonly GroupCollection rows = [];
    private readonly HashSet<string> selectedKeys = [];
    private readonly HashSet<string> expandedKeys = [];
    private readonly DetailsViewModel model;

    private readonly Grid root = new();
    private readonly CoverGlow glow = new() { VerticalAlignment = VerticalAlignment.Top };
    private readonly ScrollView scroller = new() { HorizontalScrollMode = ScrollingScrollMode.Disabled, HorizontalScrollBarVisibility = ScrollingScrollBarVisibility.Hidden, VerticalScrollBarVisibility = ScrollingScrollBarVisibility.Auto };
    private readonly StackPanel body = new() { Padding = new Thickness(PadX, BodyTop, PadX, Tz.Space.ListEnd) };
    private readonly Grid header = new() { ColumnSpacing = Tz.Space.Block };
    private readonly Border coverFrame = new() { CornerRadius = Design.Tz.Radius("TzCoverRadius"), VerticalAlignment = VerticalAlignment.Top, BorderThickness = new Thickness(Tz.Space.Hairline) };
    private readonly CoverImage headerCover = new() { DecodeWidth = 330 };
    private readonly Grid actions = new() { ColumnSpacing = Tz.Space.Small, Margin = new Thickness(0, Tz.Space.Medium, 0, 0) };
    private readonly StackPanel coverGhost = new() { Spacing = Tz.Space.Small, HorizontalAlignment = HorizontalAlignment.Center, VerticalAlignment = VerticalAlignment.Center, Visibility = Visibility.Collapsed };
    private readonly Grid info = new() { RowDefinitions = { new RowDefinition { Height = GridLength.Auto }, new RowDefinition { Height = new GridLength(1, GridUnitType.Star) } }, VerticalAlignment = VerticalAlignment.Top };
    private readonly StackPanel facts = new();
    private readonly TextBlock synopsis = new() { TextWrapping = TextWrapping.Wrap, TextTrimming = TextTrimming.WordEllipsis, MaxLines = 3, MaxWidth = Tz.Measure.Sheet, Margin = new Thickness(0, Tz.Space.Large, 0, 0), Visibility = Visibility.Collapsed };
    private readonly TextBlock titleText = new() { TextWrapping = TextWrapping.Wrap, MaxLines = 2, TextTrimming = TextTrimming.WordEllipsis };
    private readonly WrapPanel authors = new() { HorizontalSpacing = Tz.Space.Compact };
    private readonly Button continueButton = new() { MinHeight = Tz.Size.Action, Padding = new Thickness(Tz.Space.Large, 0, Tz.Space.Large, 0) };
    private readonly TextBlock continueText = new() { Text = "Start reading", VerticalAlignment = VerticalAlignment.Center, TextTrimming = TextTrimming.CharacterEllipsis };
    private readonly ToggleButton libraryButton = new();
    private readonly FontIcon libraryIcon = DetailsTheme.Icon(Icons.Plus, Tz.Icon.Medium);
    private readonly Button downloadButton = new();
    private readonly Button trackingButton = new();
    private readonly FontIcon trackingIcon = DetailsTheme.Icon(Icons.ListChecks, Tz.Icon.Medium);
    private readonly Ellipse trackingDot = new() { Width = Tz.Size.Dot, Height = Tz.Size.Dot, Fill = DetailsTheme.Brush("TzAccent"), HorizontalAlignment = HorizontalAlignment.Right, VerticalAlignment = VerticalAlignment.Top, Margin = new Thickness(0, 0, -Tz.Space.Hairline, 0), Visibility = Visibility.Collapsed };
    private readonly Button overflowButton = new();
    private readonly Grid toolbar = new() { ColumnSpacing = Tz.Space.Medium, Margin = new Thickness(0, Tz.Space.Medium, 0, 0) };
    private readonly StackPanel chapterTools = new() { Orientation = Orientation.Horizontal, Spacing = Tz.Space.Compact, VerticalAlignment = VerticalAlignment.Center };
    private readonly SelectorBar tabs = new() { Margin = new Thickness(-Tz.Space.Medium, 0, 0, 0), VerticalAlignment = VerticalAlignment.Center };
    private readonly SelectorBarItem chaptersTab = new() { Text = "Chapters", IsSelected = true, FontSize = Tz.Type.Caption };
    private readonly SelectorBarItem aboutTab = new() { Text = "About", FontSize = Tz.Type.Caption };
    private readonly StackPanel chaptersPanel = new();
    private readonly StackPanel aboutPanel = new() { Spacing = Tz.Space.Section, Visibility = Visibility.Collapsed, MaxWidth = Tz.Measure.Text, HorizontalAlignment = HorizontalAlignment.Left, Margin = new Thickness(0, Tz.Space.Medium, 0, 0) };
    private readonly TextBlock chapterSub = new() { Margin = new Thickness(0, Tz.Space.XSmall, 0, 0), VerticalAlignment = VerticalAlignment.Center, TextTrimming = TextTrimming.CharacterEllipsis };
    private readonly ToggleButton unreadOnly = Compact(new ToggleButton { Content = "Unread only" });
    private readonly Button groupFilter = Compact(new Button());
    private readonly TextBlock groupText = new() { Text = "All groups", MaxWidth = Tz.Measure.Field, TextTrimming = TextTrimming.CharacterEllipsis, VerticalAlignment = VerticalAlignment.Center };
    private readonly MenuFlyout groupMenu = new() { Placement = FlyoutPlacementMode.BottomEdgeAlignedRight };
    private readonly Button sortButton = Compact(new Button());
    private readonly FontIcon sortIcon = DetailsTheme.Icon(Icons.ArrowDown, Tz.Icon.Small);
    private readonly TextBlock sortText = new() { Text = "Newest first", VerticalAlignment = VerticalAlignment.Center };
    private readonly TextBox jumpBox = Compact(new TextBox { Width = Tz.Measure.Short, PlaceholderText = "Go to chapter" });
    private readonly Grid columnHeader = ChapterColumns.Header();
    private readonly ItemsRepeater chapterList = new() { Layout = new StackLayout { Spacing = 0 } };
    private readonly StackPanel skeleton = new() { Spacing = Tz.Space.Compact, Visibility = Visibility.Collapsed, Margin = new Thickness(0, Tz.Space.Compact, 0, 0) };
    private readonly TextBlock chapterMessage = new() { TextWrapping = TextWrapping.Wrap, Margin = new Thickness(Tz.Space.Medium, Tz.Space.Large, 0, 0), Visibility = Visibility.Collapsed };
    private readonly StackPanel stickyHost = new() { VerticalAlignment = VerticalAlignment.Top };
    private readonly Grid stickyBar = new() { Height = Tz.Size.StickyBar, ColumnSpacing = Tz.Space.Medium, Opacity = 0, IsHitTestVisible = false, Padding = new Thickness(PadX, 0, PadX, 0), BorderThickness = new Thickness(0, 0, 0, Tz.Space.Hairline) };
    private readonly CoverImage stickyCover = new() { DecodeWidth = 64 };
    private readonly TextBlock stickyTitle = new() { VerticalAlignment = VerticalAlignment.Center, TextTrimming = TextTrimming.CharacterEllipsis, MaxLines = 1 };
    private readonly Button stickyContinue = new() { Height = Tz.Size.ControlSmall, Padding = new Thickness(Tz.Space.Medium, 0, Tz.Space.Medium, 0), VerticalAlignment = VerticalAlignment.Center };
    private readonly TextBlock stickyContinueText = new() { Text = "Start reading" };
    private readonly Border stickyColumns = new() { Visibility = Visibility.Collapsed, Padding = new Thickness(PadX, 0, PadX, 0), BorderThickness = new Thickness(0, 0, 0, Tz.Space.Hairline) };
    private readonly Border selectionHost = new() { VerticalAlignment = VerticalAlignment.Bottom, HorizontalAlignment = HorizontalAlignment.Center, Margin = new Thickness(0, 0, 0, Tz.Space.Section), CornerRadius = Design.Tz.Radius("TzFloatingRadius"), BorderThickness = new Thickness(Tz.Space.Hairline), Padding = new Thickness(Tz.Space.Medium, 0, Tz.Space.XSmall, 0), Visibility = Visibility.Collapsed };
    private readonly TextBlock selectionCount = new() { VerticalAlignment = VerticalAlignment.Center, Margin = new Thickness(Tz.Space.XSmall, 0, Tz.Space.Medium, 0) };
    private readonly CommandBar selectionBar = new() { DefaultLabelPosition = CommandBarDefaultLabelPosition.Right, OverflowButtonVisibility = CommandBarOverflowButtonVisibility.Collapsed, Background = new SolidColorBrush(Microsoft.UI.Colors.Transparent), IsDynamicOverflowEnabled = false };
    private readonly AppBarButton selectionPrevious = new() { Label = "Mark previous as read", Icon = DetailsTheme.Icon(Icons.ListChecks) };

    private MangaDetails? manga;
    private IReadOnlyList<ChapterRow> chapters = [];
    private IReadOnlyList<ChapterGroup> groups = [];
    private ChapterGroup? next;
    private string? groupFilterValue;
    private IReadOnlyList<string> scanlators = [];
    private string? anchorKey;
    private bool newestFirst = true;
    private bool stickyShown;
    private string? subBeforeRefresh;
    private int rowsSignature;
    private string? accentUrl;

    public DetailsPage(long mangaId, TransitionOrigin origin, Task<DetailsSnapshot?> snapshot)
    {
        this.mangaId = mangaId;
        this.snapshot = snapshot;
        var engine = Services.Engine!;
        model = new DetailsViewModel(mangaId, engine.Library, (id, details) => engine.Refresher.RefreshAsync(id, details), new DispatcherUi(DispatcherQueue), () => Ui.ReaderOpen);
        model.Changed += (_, change) => OnModelChanged(change);
        transition = new DetailsTransition(this, mangaId, origin);
        PointerPressed += (_, _) => SkipTransition();
        BuildLayout();
        coverRatio = transition.KnownRatio;
        ApplyWidthClass();
        SizeChanged += (_, _) => ApplyCoverShape();
        headerCover.ImageLoaded += (_, _) =>
        {
            if (coverRatio is null && CoverImage.RatioOf(headerCover.Url) is { } decoded)
            {
                coverRatio = decoded;
                ApplyCoverShape();
            }
        };
        if (transition.Tile is { } data)
        {
            headerCover.SourceId = data.CoverSource;
            SetTitle(data.Title);
        }
        if (transition.FromLibrary)
        {
            SetLibraryState(true);
        }
        if (transition.Cover is { Source: { } source } image)
        {
            headerCover.SourceId = image.SourceId;
            SetCover(image.Url, source);
        }
        else if (transition.Tile is { ThumbnailUrl: { } thumbnail })
        {
            SetCover(thumbnail);
        }
        if (CoverColors.TintOf(transition.Cover?.Bitmap, transition.Cover?.Url ?? transition.Tile?.ThumbnailUrl) is { } knownTint)
        {
            ShowGlow(knownTint);
        }
        DismissDrag.Attach(this, header, () => scroller.VerticalOffset < 1);
        BindSnapshotHeader();
        Loaded += OnLoadedWatch;
        Unloaded += OnUnloadedWatch;
    }

    public long MangaId => mangaId;

    public static Task<DetailsSnapshot?> Fetch(long mangaId)
    {
        if (Services.Engine is not { } engine)
        {
            return Task.FromResult<DetailsSnapshot?>(null);
        }
        return Task.Run(async () =>
        {
            try
            {
                return await FetchCore(engine, mangaId);
            }
            catch (Exception e)
            {
                Log.Error("details fetch", e);
                return null;
            }
        });
    }

    private static async Task<DetailsSnapshot?> FetchCore(Tsuzuki.Core.Engine engine, long mangaId)
    {
        var m = await engine.Library.GetMangaAsync(mangaId);
        if (m is null)
        {
            return null;
        }
        if (string.IsNullOrWhiteSpace(m.ThumbnailUrl) && m.MergedRefs.Count > 0)
        {
            foreach (var reference in m.MergedRefs)
            {
                var childId = await engine.Library.FindMangaIdAsync(reference.Source, reference.Url);
                if (childId is not { } id)
                {
                    continue;
                }
                var child = await engine.Library.GetMangaAsync(id);
                if (!string.IsNullOrWhiteSpace(child?.ThumbnailUrl))
                {
                    m = m with { ThumbnailUrl = child.ThumbnailUrl, CoverSource = Tsuzuki.Core.Storage.MergeStoreSwitch.Enabled ? child.CoverSource : m.CoverSource };
                    break;
                }
            }
        }
        var chs = await engine.Library.GetChaptersAsync(mangaId);
        return new DetailsSnapshot(m, chs);
    }

    private void BuildLayout()
    {
        root.Background = DetailsTheme.Brush("SolidBackgroundFillColorBaseBrush");

        coverFrame.BorderBrush = DetailsTheme.Brush("CardStrokeColorDefaultBrush");
        coverFrame.Background = DetailsTheme.Brush("TzCardBackground");
        coverGhost.Children.Add(new FontIcon { Glyph = Icons.Image, FontFamily = DetailsTheme.Symbols, FontSize = Tz.Icon.Empty, Foreground = DetailsTheme.Brush("TextFillColorTertiaryBrush") });
        coverGhost.Children.Add(new TextBlock { Text = "No cover", Style = DetailsTheme.Style("TzCaption"), Foreground = DetailsTheme.Brush("TextFillColorTertiaryBrush"), HorizontalAlignment = HorizontalAlignment.Center });
        var coverGrid = new Grid();
        coverGrid.Children.Add(headerCover);
        coverGrid.Children.Add(coverGhost);
        coverFrame.Child = coverGrid;
        ShowGlow(null);
        AutomationProperties.SetAccessibilityView(coverFrame, Microsoft.UI.Xaml.Automation.Peers.AccessibilityView.Raw);

        synopsis.Style = DetailsTheme.Style("TzBody");
        synopsis.Foreground = DetailsTheme.Brush("TextFillColorSecondaryBrush");
        titleText.Style = DetailsTheme.Style("TzDisplay");
        titleText.MaxLines = 2;
        titleText.TextWrapping = TextWrapping.Wrap;
        titleText.TextTrimming = TextTrimming.WordEllipsis;
        AutomationProperties.SetHeadingLevel(titleText, Microsoft.UI.Xaml.Automation.Peers.AutomationHeadingLevel.Level1);
        facts.Children.Add(titleText);
        facts.Children.Add(authors);
        facts.Children.Add(synopsis);
        info.Children.Add(facts);
        BuildActions();
        actions.VerticalAlignment = VerticalAlignment.Bottom;
        Grid.SetRow(actions, 1);
        info.Children.Add(actions);

        header.Children.Add(glow);
        header.Children.Add(coverFrame);
        header.Children.Add(info);
        ApplyHeaderArrangement(App.MainWindow.Shell.ContentClass);

        tabs.Items.Add(chaptersTab);
        tabs.Items.Add(aboutTab);
        AutomationProperties.SetName(tabs, "Details sections");
        tabs.SelectionChanged += (_, _) => ShowTab(tabs.SelectedItem == aboutTab);

        BuildChaptersPanel();
        toolbar.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        toolbar.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        toolbar.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        toolbar.Children.Add(tabs);
        Grid.SetColumn(chapterSub, 1);
        toolbar.Children.Add(chapterSub);
        Grid.SetColumn(chapterTools, 2);
        toolbar.Children.Add(chapterTools);

        body.Children.Add(header);
        body.Children.Add(toolbar);
        body.Children.Add(chaptersPanel);
        body.Children.Add(aboutPanel);

        scroller.Content = body;
        scroller.ViewChanged += (_, _) => UpdateSticky();
        body.SizeChanged += (_, _) => UpdateSticky();
        root.Children.Add(scroller);

        BuildSticky();
        root.Children.Add(stickyHost);
        BuildSelectionBar();
        root.Children.Add(selectionHost);
        root.PreviewKeyDown += OnRootKeyDown;
        Content = root;
    }

    private void BuildActions()
    {
        continueButton.Style = DetailsTheme.Style("TzAccentButton");
        continueButton.Content = IconText(DetailsTheme.Icon(Icons.Play, Tz.Icon.Medium), continueText);
        continueText.FontWeight = FontWeights.SemiBold;
        AutomationProperties.SetName(continueButton, "Start reading");
        continueButton.Click += (_, _) => _ = Log.Guard("next-details-continue", () => ContinueAsync(ReaderSource(continueButton)));
        var round = new CornerRadius(Tz.Size.Action / 2);
        continueButton.CornerRadius = round;
        foreach (var secondary in new Control[] { libraryButton, downloadButton, trackingButton, overflowButton })
        {
            secondary.Style = DetailsTheme.Style("TzTonalButton");
            secondary.CornerRadius = round;
            secondary.Width = secondary.Height = Tz.Size.Action;
            secondary.Padding = new Thickness(0);
        }

        libraryButton.Content = libraryIcon;
        AutomationProperties.SetName(libraryButton, "Add to library");
        libraryButton.Click += (_, _) => _ = Log.Guard("next-details-library", ToggleLibraryAsync);

        downloadButton.Content = DetailsTheme.Icon(Icons.ArrowDownToLine, Tz.Icon.Medium);
        AutomationProperties.SetName(downloadButton, "Download chapters");
        ToolTipService.SetToolTip(downloadButton, "Download chapters");
        var downloads = new MenuFlyout { Placement = FlyoutPlacementMode.BottomEdgeAlignedLeft };
        downloads.Opening += (_, _) => DownloadActions.FillSeriesMenu(downloads.Items, groups);
        downloadButton.Flyout = downloads;

        var trackingIconHost = new Grid { Width = Tz.Size.Glyph, VerticalAlignment = VerticalAlignment.Center };
        trackingIconHost.Children.Add(trackingIcon);
        trackingIconHost.Children.Add(trackingDot);
        trackingButton.Content = trackingIconHost;
        AutomationProperties.SetName(trackingButton, "Tracking");
        ToolTipService.SetToolTip(trackingButton, "Tracking");
        trackingButton.Flyout = TrackingFlyout.Create(mangaId, () => manga?.Title ?? string.Empty, HighestRead, UpdateTrackedState);

        overflowButton.Content = DetailsTheme.Icon(Icons.More, Tz.Icon.Large);
        ToolTipService.SetToolTip(overflowButton, "More actions");
        AutomationProperties.SetName(overflowButton, "More actions");
        overflowButton.Click += (_, _) => ShowOverflow(overflowButton);

        FrameworkElement[] ordered = [continueButton, libraryButton, downloadButton, trackingButton, overflowButton];
        for (var i = 0; i < ordered.Length; i++)
        {
            actions.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            Grid.SetColumn(ordered[i], i);
            actions.Children.Add(ordered[i]);
        }
        actions.SizeChanged += (_, e) =>
        {
            var others = (ordered.Length - 1) * (Tz.Size.Action + actions.ColumnSpacing);
            var icon = Tz.Icon.Medium + Tz.Space.Small;
            continueText.MaxWidth = Math.Max(0, e.NewSize.Width - others - icon - 2 * Tz.Space.Large);
        };
    }

    private void ApplyWidthClass()
    {
        var c = App.MainWindow.Shell.ContentClass;
        var pad = Tz.Space.Page(c);
        body.Padding = new Thickness(pad, BodyTop, pad, Tz.Space.ListEnd);
        stickyBar.Padding = new Thickness(pad, 0, Tz.Size.CaptionButtons + Tz.Space.Small, 0);
        stickyColumns.Padding = new Thickness(pad, 0, pad, 0);
        var narrow = c == Tsuzuki.Presentation.WidthClass.Narrow;
        ApplyHeaderArrangement(c);
        ApplyCoverShape();
        ShowSynopsis();
        sortText.Visibility = narrow ? Visibility.Collapsed : Visibility.Visible;
        FitChapterColumns(narrow);
        ShowGroupFilter();
        UpdateSticky();
    }

    private void ArrangeSections()
    {
        var about = tabs.SelectedItem == aboutTab;
        aboutPanel.Visibility = about ? Visibility.Visible : Visibility.Collapsed;
        chaptersPanel.Visibility = about ? Visibility.Collapsed : Visibility.Visible;
        chapterSub.Visibility = chapterTools.Visibility = chaptersPanel.Visibility;
    }

    private void ShowSynopsis() =>
        synopsis.Visibility = synopsis.Text.Length > 0 && App.MainWindow.Shell.ContentClass != Tsuzuki.Presentation.WidthClass.Narrow
            ? Visibility.Visible
            : Visibility.Collapsed;

    private static T Compact<T>(T control) where T : Control
    {
        control.Height = Tz.Size.ControlSmall;
        control.MinHeight = 0;
        control.CornerRadius = Design.Tz.Radius("TzControlRadius");
        control.FontSize = Tz.Type.Caption;
        control.VerticalAlignment = VerticalAlignment.Center;
        control.Background = new SolidColorBrush(Microsoft.UI.Colors.Transparent);
        control.Foreground = DetailsTheme.Brush("TextFillColorSecondaryBrush");
        if (control is TextBox)
        {
            control.Padding = new Thickness(Tz.Space.Small, Tz.Space.XSmall, Tz.Space.Small, 0);
            control.Resources["TextControlBorderThemeThickness"] = new Thickness(Tz.Space.Hairline);
            control.Resources["TextControlBorderThemeThicknessFocused"] = new Thickness(Tz.Space.Hairline);
            foreach (var key in new[] { "TextControlBorderBrush", "TextControlBorderBrushPointerOver" })
            {
                control.Resources[key] = DetailsTheme.Brush("ControlStrokeColorDefaultBrush");
            }
        }
        else
        {
            control.Padding = new Thickness(Tz.Space.Small, 0, Tz.Space.Small, 0);
            control.BorderThickness = new Thickness(0);
        }
        return control;
    }

    private void ApplyHeaderArrangement(Tsuzuki.Presentation.WidthClass c)
    {
        var centred = headerStyle == DetailsHeaderStyle.Centred;
        header.RowDefinitions.Clear();
        header.ColumnDefinitions.Clear();
        header.ColumnSpacing = c == Tsuzuki.Presentation.WidthClass.Narrow ? Tz.Space.Large : Tz.Space.Block;
        var side = centred ? HorizontalAlignment.Center : HorizontalAlignment.Left;
        foreach (var element in new FrameworkElement[] { titleText, synopsis, authors, coverFrame, glow })
        {
            element.HorizontalAlignment = side;
        }
        titleText.TextAlignment = synopsis.TextAlignment = centred ? TextAlignment.Center : TextAlignment.Left;
        actions.HorizontalAlignment = centred ? HorizontalAlignment.Center : HorizontalAlignment.Stretch;
        if (centred)
        {
            header.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
            header.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
        }
        else
        {
            header.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            header.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        }
        Grid.SetRow(info, centred ? 1 : 0);
        Grid.SetColumn(info, centred ? 0 : 1);
        info.Margin = new Thickness(0, Tz.Space.Large, 0, 0);
    }

    private int groupCount;

    private void ShowGroupFilter() =>
        groupFilter.Visibility = groupCount > 1 && App.MainWindow.Shell.ContentClass != Tsuzuki.Presentation.WidthClass.Narrow ? Visibility.Visible : Visibility.Collapsed;

    private void FitChapterColumns(bool narrow)
    {
        ChapterColumns.Fit(columnHeader, narrow);
        if (stickyColumns.Child is Grid stickyGrid)
        {
            ChapterColumns.Fit(stickyGrid, narrow);
        }
        for (var i = 0; i < rows.Count; i++)
        {
            if (chapterList.TryGetElement(i) is ChapterTableRow row)
            {
                row.Fit(narrow);
            }
        }
    }

    private double PageWidth() => ActualWidth > 1 ? ActualWidth : App.MainWindow.Nav.Host.ActualWidth;

    private double HighestRead() =>
        groups.Where(g => g.Read && g.Number > 0).Select(g => g.Number).DefaultIfEmpty(0).Max();

    private void UpdateTrackedState(int count)
    {
        trackingDot.Visibility = count > 0 ? Visibility.Visible : Visibility.Collapsed;
        ToolTipService.SetToolTip(trackingButton, count > 0 ? "Tracking, " + count + " tracker" + (count == 1 ? string.Empty : "s") : "Tracking");
    }

    private async Task RefreshTrackingAsync()
    {
        if (Services.Engine is not { } engine)
        {
            return;
        }
        var tracks = await engine.Tracking.GetAsync(mangaId);
        UpdateTrackedState(tracks.Count);
    }

    private static StackPanel IconText(FrameworkElement icon, TextBlock text)
    {
        var panel = new StackPanel { Orientation = Orientation.Horizontal, Spacing = Tz.Space.Small };
        icon.VerticalAlignment = VerticalAlignment.Center;
        panel.Children.Add(icon);
        panel.Children.Add(text);
        return panel;
    }



    private void BuildChaptersPanel()
    {
        chapterSub.Style = DetailsTheme.Style("TzCaption");
        chapterSub.Foreground = DetailsTheme.Brush("TextFillColorSecondaryBrush");

        AutomationProperties.SetName(unreadOnly, "Unread only, off");
        unreadOnly.Click += (_, _) =>
        {
            A11y.NameToggle(unreadOnly, "Unread only");
            BindChapters(animate: false);
        };
        groupText.FontSize = Tz.Type.Caption;
        sortText.FontSize = Tz.Type.Caption;
        groupFilter.Content = new StackPanel { Orientation = Orientation.Horizontal, Spacing = Tz.Space.Small, Children = { groupText, DetailsTheme.Icon(Icons.ChevronDown, Tz.Icon.Tiny) } };
        groupFilter.Flyout = groupMenu;
        groupMenu.Opening += (_, _) => BuildGroupMenu();
        ShowGroupChoice();
        sortButton.Content = IconText(sortIcon, sortText);
        AutomationProperties.SetName(sortButton, "Sort: newest first");
        sortButton.Click += (_, _) =>
        {
            newestFirst = !newestFirst;
            sortText.Text = newestFirst ? "Newest first" : "Oldest first";
            sortIcon.Glyph = newestFirst ? Icons.ArrowDown : Icons.ArrowUp;
            AutomationProperties.SetName(sortButton, "Sort: " + sortText.Text.ToLowerInvariant());
            ToolTipService.SetToolTip(sortButton, sortText.Text);
            BindChapters(animate: false);
        };
        ToolTipService.SetToolTip(sortButton, sortText.Text);
        AutomationProperties.SetName(jumpBox, "Go to chapter number, then press Enter");
        jumpBox.KeyDown += (_, e) =>
        {
            if (e.Key == VirtualKey.Enter && double.TryParse(jumpBox.Text, System.Globalization.NumberStyles.AllowDecimalPoint, System.Globalization.CultureInfo.CurrentCulture, out var number))
            {
                e.Handled = true;
                JumpTo(number);
            }
        };

        chapterTools.Children.Add(unreadOnly);
        chapterTools.Children.Add(groupFilter);
        chapterTools.Children.Add(sortButton);
        chapterTools.Children.Add(jumpBox);

        columnHeader.Visibility = Visibility.Collapsed;
        // Rows light up a little past the gutter, while their text starts on it.
        chapterList.Margin = ChapterColumns.Outset;

        chapterList.ItemTemplate = new ChapterTableFactory(g => selectedKeys.Contains(GroupKey(g)), () => selectedKeys.Count > 0, g => expandedKeys.Contains(GroupKey(g)), () => App.MainWindow.Shell.ContentClass == Tsuzuki.Presentation.WidthClass.Narrow, WireRow);
        chapterList.ItemsSource = rows;
        chapterList.XYFocusKeyboardNavigation = XYFocusKeyboardNavigationMode.Enabled;
        chapterList.TabFocusNavigation = KeyboardNavigationMode.Once;
        AutomationProperties.SetName(chapterList, "Chapters");

        chapterMessage.Style = DetailsTheme.Style("TzBody");
        chapterMessage.Foreground = DetailsTheme.Brush("TextFillColorSecondaryBrush");

        chaptersPanel.Children.Add(columnHeader);
        chaptersPanel.Children.Add(chapterList);
        chaptersPanel.Children.Add(skeleton);
        chaptersPanel.Children.Add(chapterMessage);
    }

    private void BuildSticky()
    {
        stickyBar.Background = DetailsTheme.Brush("AcrylicBackgroundFillColorDefaultBrush");
        stickyBar.BorderBrush = DetailsTheme.Brush("DividerStrokeColorDefaultBrush");
        stickyBar.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        stickyBar.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        stickyBar.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        var thumb = new Border { Width = Tz.Layout.MiniCover, Height = Tz.Layout.MiniCoverHeight, CornerRadius = Design.Tz.Radius("TzCoverRadiusSmall"), VerticalAlignment = VerticalAlignment.Center, Child = stickyCover };
        stickyBar.Children.Add(thumb);
        stickyTitle.Style = DetailsTheme.Style("TzBodyStrong");
        Grid.SetColumn(stickyTitle, 1);
        stickyBar.Children.Add(stickyTitle);
        stickyContinue.Style = DetailsTheme.Style("TzAccentButton");
        stickyContinue.Content = IconText(DetailsTheme.Icon(Icons.Play, Tz.Icon.Small), stickyContinueText);
        AutomationProperties.SetName(stickyContinue, "Start reading");
        stickyContinue.Click += (_, _) => _ = Log.Guard("next-details-continue", () => ContinueAsync(stickyContinue));
        Grid.SetColumn(stickyContinue, 2);
        stickyBar.Children.Add(stickyContinue);
        stickyBar.Visibility = Visibility.Collapsed;

        stickyColumns.Background = DetailsTheme.Brush("AcrylicBackgroundFillColorDefaultBrush");
        stickyColumns.BorderBrush = DetailsTheme.Brush("DividerStrokeColorDefaultBrush");
        stickyColumns.Child = ChapterColumns.Header();
        stickyColumns.IsHitTestVisible = false;
        AutomationProperties.SetAccessibilityView(stickyColumns, Microsoft.UI.Xaml.Automation.Peers.AccessibilityView.Raw);

        stickyHost.Children.Add(stickyBar);
        stickyHost.Children.Add(stickyColumns);
    }

    private void BuildSelectionBar()
    {
        selectionHost.Background = Tz.Floating;
        selectionHost.BorderBrush = DetailsTheme.Brush("SurfaceStrokeColorFlyoutBrush");
        var shadow = new ThemeShadow();
        shadow.Receivers.Add(scroller);
        selectionHost.Shadow = shadow;
        selectionHost.Translation = new Vector3(0, 0, 32);
        selectionCount.Style = DetailsTheme.Style("TzBodyStrong");

        var markRead = new AppBarButton { Label = "Mark read", Icon = DetailsTheme.Icon(Icons.Check) };
        markRead.Click += (_, _) => _ = Log.Guard("next-details-select-read", () => MarkSelectedAsync(true));
        var markUnread = new AppBarButton { Label = "Mark unread", Icon = DetailsTheme.Icon(Icons.Undo2) };
        markUnread.Click += (_, _) => _ = Log.Guard("next-details-select-unread", () => MarkSelectedAsync(false));
        selectionPrevious.Click += (_, _) => _ = Log.Guard("next-details-select-previous", MarkPreviousOfSelectionAsync);
        var download = new AppBarButton { Label = "Download", Icon = DetailsTheme.Icon(Icons.ArrowDownToLine) };
        download.Click += (_, _) => _ = Log.Guard("next-details-select-download", async () =>
        {
            await DownloadActions.DownloadAsync([.. SelectedGroups().Select(g => g.Primary)]);
            ClearSelection();
        });
        var selectAll = new AppBarButton { Label = "Select all", Icon = DetailsTheme.Icon(Icons.SquareCheck) };
        selectAll.Click += (_, _) => SelectAll();
        var clear = new AppBarButton { Label = "Cancel", Icon = DetailsTheme.Icon(Icons.Close) };
        clear.Click += (_, _) => ClearSelection();
        foreach (var button in new[] { markRead, markUnread, selectionPrevious, download, selectAll, clear })
        {
            AutomationProperties.SetName(button, button.Label);
            selectionBar.PrimaryCommands.Add(button);
        }
        selectionBar.Content = selectionCount;
        AutomationProperties.SetName(selectionBar, "Selected chapters");
        selectionHost.Child = selectionBar;
    }

    private void WireRow(ChapterTableRow row)
    {
        row.OpenRequested += (s, args) =>
        {
            var view = (ChapterTableRow)s!;
            if (view.Group is { } group)
            {
                _ = Log.Guard("next-details-open", () => MangaActions.OpenGroupAsync(mangaId, group, ReaderSource(view)));
            }
        };
        row.SelectRequested += (_, e) => Select(e);
        row.ExpandRequested += (s, _) =>
        {
            if (((ChapterTableRow)s!).Group is { } group && !expandedKeys.Remove(GroupKey(group)))
            {
                expandedKeys.Add(GroupKey(group));
            }
            BindChapters(animate: false);
        };
        row.ToggleReadRequested += (s, args) =>
        {
            if (((ChapterTableRow)s!).Group is { } group)
            {
                _ = Log.Guard("next-details-mark", () => MarkAsync([group], !group.Finished));
            }
        };
        row.DownloadRequested += (s, args) =>
        {
            if (((ChapterTableRow)s!).Group is { } group)
            {
                _ = Log.Guard("next-details-download", () => DownloadActions.DownloadAsync([group.Primary]));
            }
        };
        row.MenuRequested += (s, anchor) => ShowChapterMenu((ChapterTableRow)s!, anchor);
    }

    public static string GroupKey(ChapterGroup group) =>
        group.Nested ? "c:" + group.Primary.ChapterId
        : group.Number >= 0 ? "n:" + Math.Round(group.Number, 3).ToString(System.Globalization.CultureInfo.InvariantCulture) : "u:" + group.Primary.Url;

    private void SetTitle(string title)
    {
        if (titleText.Text == title)
        {
            return;
        }
        titleText.Text = title;
        ToolTipService.SetToolTip(titleText, title);
        stickyTitle.Text = title;
    }

    private void SetLibraryState(bool inLibrary)
    {
        libraryButton.IsChecked = inLibrary;
        ToolTipService.SetToolTip(libraryButton, inLibrary ? "In library" : "Add to library");
        libraryIcon.Glyph = inLibrary ? Icons.Check : Icons.Plus;
        AutomationProperties.SetName(libraryButton, inLibrary ? "In library, select to remove" : "Add to library");
    }

    private void BindSnapshotHeader()
    {
        if (manga is null && snapshot.IsCompletedSuccessfully && snapshot.Result is { } data)
        {
            manga = data.Manga;
            BindHeader();
        }
    }

    private void SetCover(string? url, ImageSource? initialSource = null)
    {
        if (initialSource is not null)
        {
            headerCover.SetSource(initialSource, url);
        }
        else
        {
            headerCover.Url = url;
        }
        stickyCover.SourceId = headerCover.SourceId;
        stickyCover.Url = url;
        coverGhost.Visibility = string.IsNullOrWhiteSpace(url) ? Visibility.Visible : Visibility.Collapsed;
    }

    private void ShowGlow(CoverTint? tint) =>
        glow.Show(tint, ActualTheme == ElementTheme.Light || (ActualTheme == ElementTheme.Default && Application.Current.RequestedTheme == ApplicationTheme.Light));

    private void BuildSkeleton()
    {
        skeleton.Children.Clear();
        List<UIElement> ghosts = [];
        for (var i = 0; i < 6; i++)
        {
            var ghost = new Border { Height = Tz.Size.Control, CornerRadius = Design.Tz.Radius("TzControlRadius"), Background = DetailsTheme.Brush("ControlFillColorSecondaryBrush"), Opacity = 1 - i * 0.14 };
            skeleton.Children.Add(ghost);
            ghosts.Add(ghost);
        }
        skeleton.Visibility = Visibility.Visible;
        Design.Skeleton.Pulse(ghosts);
    }

    private void ShowMessage(string? text)
    {
        chapterMessage.Text = text ?? string.Empty;
        chapterMessage.Visibility = text is null ? Visibility.Collapsed : Visibility.Visible;
    }

    private async Task LoadAsync(Task chaptersAfter)
    {
        if (Services.Engine is null)
        {
            return;
        }
        if (!snapshot.IsCompleted && await Task.WhenAny(snapshot, Task.Delay(100)) != snapshot)
        {
            BuildSkeleton();
        }
        var data = await snapshot;
        if (data is null)
        {
            skeleton.Visibility = Visibility.Collapsed;
            ShowMessage("This title is no longer in your library.");
            return;
        }
        if (manga is null)
        {
            manga = data.Manga;
            BindHeader();
        }
        chapters = data.Chapters;
        await chaptersAfter;
        BindChapters(animate: true);
        await model.StartAsync(snapshot);
    }

    private void OnModelChanged(DetailsChange change)
    {
        if (Services.Engine is not { } engine)
        {
            return;
        }
        switch (change.Kind)
        {
            case DetailsChangeKind.RefreshStarted:
                subBeforeRefresh = chapterSub.Text;
                chapterSub.Text = "Checking for new chapters…";
                break;
            case DetailsChangeKind.Refreshed:
                manga = model.Manga ?? manga;
                BindHeader();
                chapters = model.Chapters;
                BindChapters(animate: chapters.Count > 0 && rows.Count == 0);
                if (change.Result is null && chapters.Count == 0)
                {
                    ShowMessage(manga is not null && !engine.Sources.IsReadable(manga.Source) && manga.Source != LibraryRefresher.MergedSourceId && !HoldsReadableSource(engine)
                        ? MissingSource.Describe(engine, manga.Source).Title + "."
                        : "No chapters yet.");
                }
                UpdateChapterSub();
                break;
            case DetailsChangeKind.RefreshFailed:
                chapterSub.Text = subBeforeRefresh ?? chapterSub.Text;
                if (chapters.Count == 0)
                {
                    skeleton.Visibility = Visibility.Collapsed;
                    ShowMessage("Couldn't reach the source. Check your connection and try again.");
                }
                UpdateChapterSub();
                break;
            case DetailsChangeKind.LibraryChanged:
                manga = model.Manga ?? manga;
                chapters = model.Chapters;
                BindHeader();
                BindChapters(animate: false);
                break;
        }
    }

    private Task RefreshAsync(bool includeDetails) => model.RefreshAsync(includeDetails);

    private bool HoldsReadableSource(Tsuzuki.Core.Engine engine) =>
        Tsuzuki.Core.Storage.MergeStoreSwitch.Enabled && manga is not null && manga.MergedRefs.Any(r => engine.Sources.IsReadable(r.Source));

    private long BrowseSource()
    {
        if (manga is null || Services.Engine is not { } engine)
        {
            return 0;
        }
        var candidates = new[] { manga.Source }.Concat(manga.MergedRefs.Select(r => r.Source));
        return candidates.FirstOrDefault(id => id != LibraryRefresher.MergedSourceId && engine.Sources.Get(id) is not null && engine.Sources.IsReadable(id));
    }

    private void BindHeader()
    {
        if (manga is null || Services.Engine is not { } engine)
        {
            return;
        }
        var merged = manga.MergedRefs.Count > 0;

        SetTitle(manga.Title);
        var people = People(manga);
        ShowAuthors(people);
        headerCover.SourceId = Tsuzuki.Core.Storage.MergeStoreSwitch.Enabled && manga.Source != LibraryRefresher.MergedSourceId ? manga.CoverSource : merged ? manga.MergedRefs.FirstOrDefault(r => r.IsInfoManga)?.Source ?? manga.Source : manga.Source;
        if (headerCover.Url != manga.ThumbnailUrl)
        {
            SetCover(manga.ThumbnailUrl);
        }

        var (rating, description) = SplitDescription(manga.Description);
        synopsis.Text = description;
        ShowSynopsis();
        var missingSource = manga.Source != LibraryRefresher.MergedSourceId && !engine.Sources.IsReadable(manga.Source) && !HoldsReadableSource(engine);

        SetLibraryState(manga.Favorite);
        _ = Log.Guard("next-details-tracking-state", RefreshTrackingAsync);
        BindAbout(engine, description, rating, people, missingSource);
        if (accentUrl != manga.ThumbnailUrl)
        {
            accentUrl = manga.ThumbnailUrl;
            _ = Log.Guard("next-details-accent", () => ApplyAccentAsync(manga.ThumbnailUrl, manga.CoverSource));
        }
    }

    private void ShowAuthors(List<string> people)
    {
        authors.Children.Clear();
        var source = BrowseSource();
        var sourceName = source == 0 ? null : Services.Engine!.Sources.DisplayName(source);
        for (var i = 0; i < people.Count; i++)
        {
            var person = people[i];
            var text = new TextBlock { Text = i < people.Count - 1 ? person + "," : person, FontSize = Tz.Type.Subtitle, LineHeight = Tz.Type.SubtitleLine };
            if (source == 0)
            {
                text.Foreground = DetailsTheme.Brush("TextFillColorSecondaryBrush");
                authors.Children.Add(text);
                continue;
            }
            var link = new HyperlinkButton { Content = text, Padding = new Thickness(0), MinHeight = 0, BorderThickness = new Thickness(0) };
            var name = $"Search {sourceName} for {person}";
            ToolTipService.SetToolTip(link, name);
            AutomationProperties.SetName(link, name);
            link.Click += (_, _) => _ = Log.Guard("next-details-author", () => AppNav.OpenBrowseAsync(source, person));
            authors.Children.Add(link);
        }
    }

    private static List<string> People(MangaDetails m) =>
        new[] { m.Author, m.Artist }
            .Where(p => !string.IsNullOrWhiteSpace(p))
            .SelectMany(p => p!.Split(',', StringSplitOptions.TrimEntries | StringSplitOptions.RemoveEmptyEntries))
            .Distinct(StringComparer.OrdinalIgnoreCase)
            .ToList();

    private static IEnumerable<string> Genres(MangaDetails m) =>
        m.Genres
            .Where(g => !g.StartsWith("Content Rating:", StringComparison.OrdinalIgnoreCase) && !g.StartsWith("Original Language:", StringComparison.OrdinalIgnoreCase))
            .Select(g => g.IndexOf(": ", StringComparison.Ordinal) is var i and >= 0 ? g[(i + 2)..] : g)
            .Distinct(StringComparer.OrdinalIgnoreCase);

    private static (string? Rating, string Description) SplitDescription(string? raw)
    {
        var lines = (raw ?? string.Empty).Trim().Split('\n');
        string? rating = null;
        var noise = 0;
        while (noise < lines.Length)
        {
            var line = lines[noise].Trim();
            if (line.StartsWith("Rating:", StringComparison.OrdinalIgnoreCase))
            {
                var value = line["Rating:".Length..].Trim();
                rating = value.Length > 0 ? value : null;
            }
            else if (!line.StartsWith("Bookmarks:", StringComparison.OrdinalIgnoreCase))
            {
                break;
            }
            noise++;
        }
        return (rating, string.Join('\n', lines.Skip(noise)).Trim());
    }

    private UIElement Tag(string genre, long browseSource, string? browseName)
    {
        if (browseSource == 0)
        {
            var plain = new Border
            {
                CornerRadius = Design.Tz.Radius("TzControlRadius"),
                Padding = new Thickness(Tz.Space.Small, Tz.Space.Tiny, Tz.Space.Small, Tz.Space.XSmall),
                Background = DetailsTheme.Brush("SubtleFillColorSecondaryBrush"),
                Child = new TextBlock { Text = genre, Style = DetailsTheme.Style("TzCaption"), Foreground = DetailsTheme.Brush("TextFillColorSecondaryBrush") },
            };
            return plain;
        }
        var button = new HyperlinkButton
        {
            Content = new TextBlock { Text = genre, Style = DetailsTheme.Style("TzCaption") },
            Padding = new Thickness(Tz.Space.Small, Tz.Space.Tiny, Tz.Space.Small, Tz.Space.XSmall),
            MinHeight = 0,
            CornerRadius = Design.Tz.Radius("TzControlRadius"),
            Background = DetailsTheme.Brush("SubtleFillColorSecondaryBrush"),
        };
        ToolTipService.SetToolTip(button, $"Search {browseName} for {genre}");
        AutomationProperties.SetName(button, $"Search {browseName} for {genre}");
        button.Click += (_, _) => _ = Log.Guard("next-details-genre", () => AppNav.OpenBrowseAsync(browseSource, genre));
        return button;
    }

    private void BindAbout(Tsuzuki.Core.Engine engine, string description, string? rating, IReadOnlyList<string> people, bool missingSource)
    {
        aboutPanel.Children.Clear();
        if (description.Length > 0)
        {
            aboutPanel.Children.Add(Section("Description", new TextBlock
            {
                Text = description,
                Style = DetailsTheme.Style("TzBody"),
                TextWrapping = TextWrapping.Wrap,
                IsTextSelectionEnabled = true,
            }));
        }
        var genres = Genres(manga!).ToList();
        if (genres.Count > 0)
        {
            var browseSource = BrowseSource();
            var browseName = browseSource != 0 ? engine.Sources.DisplayName(browseSource) : null;
            var tags = new WrapPanel { HorizontalSpacing = Tz.Space.Compact, VerticalSpacing = Tz.Space.Compact };
            foreach (var genre in genres)
            {
                tags.Children.Add(Tag(genre, browseSource, browseName));
            }
            aboutPanel.Children.Add(Section("Genres", tags));
        }
        var facts = new Grid { ColumnSpacing = Tz.Space.Section, RowSpacing = Tz.Space.Small };
        facts.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(Tz.Measure.Short) });
        facts.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        void Fact(string label, string value)
        {
            var row = facts.RowDefinitions.Count;
            facts.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
            var key = new TextBlock { Text = label, Style = DetailsTheme.Style("TzBody"), Foreground = DetailsTheme.Brush("TextFillColorSecondaryBrush") };
            var text = new TextBlock { Text = value, Style = DetailsTheme.Style("TzBody"), TextWrapping = TextWrapping.Wrap, IsTextSelectionEnabled = true };
            Grid.SetRow(key, row);
            Grid.SetRow(text, row);
            Grid.SetColumn(text, 1);
            facts.Children.Add(key);
            facts.Children.Add(text);
        }
        if (manga!.Author is { Length: > 0 } author)
        {
            Fact("Author", author);
        }
        if (manga.Artist is { Length: > 0 } artist && !string.Equals(artist, manga.Author, StringComparison.OrdinalIgnoreCase))
        {
            Fact("Artist", artist);
        }
        else if (people.Count > 0 && manga.Author is not { Length: > 0 })
        {
            Fact("People", string.Join(", ", people));
        }
        if (rating is not null)
        {
            Fact("Rating", rating);
        }
        Fact("Source", manga.Source == LibraryRefresher.MergedSourceId || Tsuzuki.Core.Storage.MergeStoreSwitch.HoldsSources(manga) ? "Merged title" : engine.Sources.DisplayName(manga.Source));
        if (manga.MergedRefs.Count > 0)
        {
            var sources = manga.MergedRefs.Select(r => engine.Sources.DisplayName(r.Source)).Distinct().ToList();
            Fact("Merged from", string.Join(", ", sources));
        }
        if (manga.Favorite && manga.DateAdded > 0)
        {
            Fact("Added", Format.Date(manga.DateAdded));
        }
        aboutPanel.Children.Add(Section("Information", facts));
        if (missingSource)
        {
            var (missingTitle, missingBody) = MissingSource.Describe(engine, manga.Source);
            aboutPanel.Children.Add(new InfoBar
            {
                IsOpen = true,
                IsClosable = false,
                Severity = InfoBarSeverity.Informational,
                Title = missingTitle,
                Message = missingBody,
                ActionButton = MissingSource.CanOffer(manga.Source) ? GetExtension(manga.Source) : null,
            });
        }
    }

    private static Button GetExtension(long sourceId)
    {
        var button = new Button { Content = "Get extension" };
        button.Click += (_, _) => _ = Log.Guard("details-get-extension", () => MissingSource.OfferAsync(sourceId));
        return button;
    }

    private static StackPanel Section(string title, UIElement content)
    {
        var panel = new StackPanel { Spacing = Tz.Space.Small };
        var heading = new TextBlock { Text = title, Style = DetailsTheme.Style("TzSubtitle") };
        AutomationProperties.SetHeadingLevel(heading, Microsoft.UI.Xaml.Automation.Peers.AutomationHeadingLevel.Level2);
        panel.Children.Add(heading);
        panel.Children.Add(content);
        return panel;
    }

    private void ShowTab(bool about)
    {
        ArrangeSections();
        if (about)
        {
            ClearSelection();
        }
        _ = Motion.FadeIn(about ? aboutPanel : chaptersPanel, Motion.Short4, Motion.Reduced ? 0 : 12);
        UpdateSticky();
    }

    private async Task ApplyAccentAsync(string? url, long sourceId)
    {
        var tint = await CoverColors.TintAsync(url, sourceId);
        if (url != accentUrl)
        {
            return;
        }
        ShowGlow(tint);
    }


    private void BindChapters(bool animate)
    {
        groups = ChapterGrouping.Group(chapters, mangaId);
        next = ChapterGrouping.NextToRead(groups);
        BindGroupFilter();
        IEnumerable<ChapterGroup> visible = groups;
        if (unreadOnly.IsChecked == true)
        {
            visible = visible.Where(g => !g.Read && (g.Primary.Readable || g.Alternates.Any(a => a.Readable)));
        }
        if (groupFilterValue is { } scan)
        {
            visible = visible.Where(g => g.Primary.Scanlator?.Trim() == scan || g.Alternates.Any(a => a.Scanlator?.Trim() == scan));
        }
        if (!newestFirst)
        {
            visible = visible.Reverse();
        }
        var list = visible
            .SelectMany(g => expandedKeys.Contains(GroupKey(g)) && g.Alternates.Count > 0
                ? g.Alternates.Select(a => new ChapterGroup(a, [], Nested: true)).Prepend(g)
                : new[] { g })
            .ToList();
        var known = groups.SelectMany(g => g.Alternates.Select(a => "c:" + a.ChapterId).Prepend(GroupKey(g))).ToHashSet();
        expandedKeys.IntersectWith(known);
        if (selectedKeys.RemoveWhere(k => !known.Contains(k)) > 0)
        {
            UpdateSelectionBar();
        }
        var signature = Signature(list);
        var changed = signature != rowsSignature || rows.Count != list.Count;
        if (changed)
        {
            rowsSignature = signature;
            ApplyRows(list);
        }
        columnHeader.Visibility = groups.Count > 0 ? Visibility.Visible : Visibility.Collapsed;
        UpdateChapterSub();
        if (chapters.Count > 0)
        {
            skeleton.Visibility = Visibility.Collapsed;
            ShowMessage(list.Count == 0 ? "No chapters match these filters." : null);
            if (animate && changed)
            {
                _ = Motion.FadeIn(chapterList, Motion.Medium2, Motion.Reduced ? 0 : 12);
            }
        }
        else if (!model.Refreshing)
        {
            skeleton.Visibility = Visibility.Collapsed;
        }
        UpdateContinue();
    }

    private void BindGroupFilter()
    {
        var names = chapters
            .Select(c => c.Scanlator?.Trim())
            .Where(s => !string.IsNullOrEmpty(s))
            .Select(s => s!)
            .Distinct(StringComparer.Ordinal)
            .OrderBy(s => s, StringComparer.CurrentCultureIgnoreCase)
            .ToList();
        groupCount = names.Count;
        ShowGroupFilter();
        if (names.SequenceEqual(scanlators))
        {
            return;
        }
        scanlators = names;
        if (groupFilterValue is not null && !names.Contains(groupFilterValue))
        {
            groupFilterValue = null;
        }
        ShowGroupChoice();
    }

    private void BuildGroupMenu()
    {
        groupMenu.Items.Clear();
        foreach (var name in scanlators.Prepend(null))
        {
            var item = new RadioMenuFlyoutItem { Text = name ?? "All groups", GroupName = "ChapterGroup", IsChecked = name == groupFilterValue };
            item.Click += (_, _) =>
            {
                groupFilterValue = name;
                ShowGroupChoice();
                BindChapters(animate: false);
            };
            groupMenu.Items.Add(item);
        }
    }

    private void ShowGroupChoice()
    {
        groupText.Text = groupFilterValue ?? "All groups";
        AutomationProperties.SetName(groupFilter, "Scanlation group, " + groupText.Text);
    }

    private int GroupSignature(ChapterGroup group)
    {
        var c = group.Primary;
        var hash = new HashCode();
        hash.Add(expandedKeys.Contains(GroupKey(group)));
        hash.Add(c.ChapterId);
        hash.Add(c.Name);
        hash.Add(c.Scanlator);
        hash.Add(c.DateUpload);
        hash.Add(c.PageCount);
        hash.Add(c.Readable);
        hash.Add(c.ExternalUrl);
        hash.Add(group.Read);
        foreach (var copy in group.Alternates)
        {
            hash.Add(copy.ChapterId);
            hash.Add(copy.LastPageRead);
        }
        hash.Add(c.LastPageRead);
        return hash.ToHashCode();
    }

    private int Signature(List<ChapterGroup> list)
    {
        var hash = new HashCode();
        hash.Add(list.Count);
        foreach (var group in list)
        {
            hash.Add(GroupKey(group));
            hash.Add(GroupSignature(group));
        }
        return hash.ToHashCode();
    }

    private void ApplyRows(List<ChapterGroup> target)
    {
        if (rows.Count == 0)
        {
            rows.ReplaceAll(target);
            return;
        }
        var targetKeys = new HashSet<string>(target.Select(GroupKey));
        var currentKeys = new HashSet<string>(rows.Select(GroupKey));
        var keptCurrent = rows.Select(GroupKey).Where(targetKeys.Contains);
        var keptTarget = target.Select(GroupKey).Where(currentKeys.Contains);
        if (targetKeys.Count != target.Count || currentKeys.Count != rows.Count || !keptCurrent.SequenceEqual(keptTarget))
        {
            rows.ReplaceAll(target);
            return;
        }
        for (var i = rows.Count - 1; i >= 0; i--)
        {
            if (!targetKeys.Contains(GroupKey(rows[i])))
            {
                rows.RemoveAt(i);
            }
        }
        for (var i = 0; i < target.Count; i++)
        {
            if (i < rows.Count && GroupKey(rows[i]) == GroupKey(target[i]))
            {
                if (GroupSignature(rows[i]) != GroupSignature(target[i]))
                {
                    rows[i] = target[i];
                }
            }
            else
            {
                rows.Insert(i, target[i]);
            }
        }
    }

    private void UpdateChapterSub()
    {
        if (model.Refreshing)
        {
            return;
        }
        var unread = groups.Count(g => !g.Read);
        var count = groups.Count == 1 ? "1 chapter" : $"{groups.Count} chapters";
        chapterSub.Text = groups.Count == 0 ? string.Empty : unread == 0 ? count + ", all read" : $"{count}, {unread} unread";
    }

    private void UpdateContinue()
    {
        string label;
        string shortLabel;
        string glyph = Icons.Play;
        if (next is null)
        {
            label = "No chapters";
            shortLabel = label;
            continueButton.IsEnabled = false;
            stickyContinue.IsEnabled = false;
        }
        else
        {
            continueButton.IsEnabled = true;
            stickyContinue.IsEnabled = true;
            var number = next.Number >= 0 ? "chapter " + Format.ChapterNumber(next.Number) : next.Primary.Name;
            var anyRead = groups.Any(g => g.LastReadAt > 0 || g.Read);
            if (next.InProgress)
            {
                label = $"Continue {number}";
                shortLabel = "Continue";
            }
            else if (groups.All(g => g.Read))
            {
                label = "Read again from " + number;
                shortLabel = "Read again";
                glyph = Icons.Refresh;
            }
            else if (anyRead)
            {
                label = "Continue " + number;
                shortLabel = "Continue";
            }
            else
            {
                label = "Start at " + number;
                shortLabel = "Start reading";
            }
        }
        continueText.Text = shortLabel;
        ToolTipService.SetToolTip(continueButton, label);
        ((FontIcon)((StackPanel)continueButton.Content).Children[0]).Glyph = glyph;
        AutomationProperties.SetName(continueButton, label);
        stickyContinueText.Text = shortLabel;
        AutomationProperties.SetName(stickyContinue, label);
    }

    private async Task ContinueAsync(FrameworkElement from)
    {
        if (next is not null)
        {
            await MangaActions.OpenGroupAsync(mangaId, next, from);
        }
    }

    private FrameworkElement ReaderSource(FrameworkElement fallback) => ContainerTransform.IsShown(coverFrame) ? coverFrame : fallback;

    private void ShowChapterMenu(ChapterTableRow row, FrameworkElement anchor)
    {
        if (row.Group is not { } group)
        {
            return;
        }
        var menu = new MenuFlyout();
        var primary = group.Primary;
        var resume = !primary.Read && primary.LastPageRead > 0;
        var open = new MenuFlyoutItem { Text = resume ? "Continue reading from here" : "Read", Icon = DetailsTheme.Icon(Icons.Play) };
        open.IsEnabled = primary.Readable && primary.ExternalUrl is null;
        open.Click += (_, _) => _ = AppNav.OpenReaderAsync(mangaId, primary.ChapterId, primary.Read ? 0 : primary.LastPageRead, ReaderSource(row));
        menu.Items.Add(open);
        menu.Items.Add(new MenuFlyoutSeparator());
        var toggle = new MenuFlyoutItem { Text = group.Finished ? "Mark as unread" : "Mark as read", Icon = DetailsTheme.Icon(group.Finished ? Icons.Undo2 : Icons.Check) };
        toggle.Click += (_, _) => _ = Log.Guard("next-details-mark", () => MarkAsync([group], !group.Finished));
        menu.Items.Add(toggle);
        var before = PreviousUnread(group).Count;
        var previous = new MenuFlyoutItem { Text = before > 0 ? $"Mark previous {before} as read" : "Mark previous as read", Icon = DetailsTheme.Icon(Icons.ListChecks), IsEnabled = before > 0 };
        previous.Click += (_, _) => _ = Log.Guard("next-details-mark-previous", () => MarkPreviousAsync(group));
        menu.Items.Add(previous);
        var select = new MenuFlyoutItem { Text = selectedKeys.Contains(GroupKey(group)) ? "Deselect" : "Select", Icon = DetailsTheme.Icon(Icons.ListChecks) };
        select.Click += (_, _) => Select(new ChapterRowClick(row, Toggle: true, Range: false));
        menu.Items.Add(select);
        menu.Items.Add(DownloadActions.ChapterItem(group));
        if (group.Alternates.Count > 0)
        {
            menu.Items.Add(new MenuFlyoutSeparator());
            foreach (var copy in new[] { group.Primary }.Concat(group.Alternates))
            {
                var item = new MenuFlyoutItem { Text = "Read " + (copy.Scanlator ?? "unknown group") + (copy.Readable ? string.Empty : " (extension not installed)") };
                item.IsEnabled = copy.Readable && copy.ExternalUrl is null;
                item.Click += (_, _) => _ = AppNav.OpenReaderAsync(mangaId, copy.ChapterId, copy.Read ? 0 : copy.LastPageRead, ReaderSource(row));
                menu.Items.Add(item);
            }
        }
        if (group.Primary.Url.StartsWith("/chapter/", StringComparison.Ordinal))
        {
            menu.Items.Add(new MenuFlyoutSeparator());
            var web = new MenuFlyoutItem { Text = "Open chapter on MangaDex", Icon = DetailsTheme.Icon(Icons.ExternalLink) };
            web.Click += (_, _) => _ = Log.Guard("next-details-web", async () => await Launcher.LaunchUriAsync(new Uri("https://mangadex.org" + group.Primary.Url)));
            menu.Items.Add(web);
        }
        menu.ShowAt(anchor);
    }

    private List<ChapterGroup> PreviousUnread(ChapterGroup group) =>
        group.Number < 0 ? [] : groups.Where(g => g.Number >= 0 && g.Number < group.Number && !g.Read).ToList();

    private async Task MarkPreviousAsync(ChapterGroup group)
    {
        var targets = PreviousUnread(group);
        if (targets.Count == 0)
        {
            Toasts.Show("Nothing to mark", "Every earlier chapter is already read.", Icons.CheckCheck, seconds: 3);
            return;
        }
        var title = targets.Count == 1 ? "Mark previous 1 chapter as read?" : $"Mark previous {targets.Count} chapters as read?";
        if (!await Dialogs.ConfirmAsync(title, "Everything before this chapter is marked read.", "Mark as read"))
        {
            return;
        }
        await MarkAsync(targets, true);
    }

    private async Task MarkAsync(IReadOnlyList<ChapterGroup> targets, bool read)
    {
        if (Services.Engine is not { } engine || targets.Count == 0)
        {
            return;
        }
        var ids = targets.SelectMany(g => new[] { g.Primary }.Concat(g.Alternates)).Select(c => c.ChapterId).ToList();
        await engine.Library.SetChaptersReadAsync(ids, read);
    }

    private List<ChapterGroup> SelectedGroups() => groups.Where(g => selectedKeys.Contains(GroupKey(g))).ToList();

    private async Task MarkSelectedAsync(bool read)
    {
        var targets = SelectedGroups();
        ClearSelection();
        await MarkAsync(targets, read);
    }

    private async Task MarkPreviousOfSelectionAsync()
    {
        var latest = SelectedGroups().Where(g => g.Number >= 0).MaxBy(g => g.Number);
        if (latest is null)
        {
            return;
        }
        ClearSelection();
        await MarkPreviousAsync(latest);
    }

    private void Select(ChapterRowClick click)
    {
        if (click.Row.Group is not { } group)
        {
            return;
        }
        var key = GroupKey(group);
        if (click.Range && anchorKey is not null)
        {
            var keys = rows.Select(GroupKey).ToList();
            var from = keys.IndexOf(anchorKey);
            var to = keys.IndexOf(key);
            if (from >= 0 && to >= 0)
            {
                for (var i = Math.Min(from, to); i <= Math.Max(from, to); i++)
                {
                    selectedKeys.Add(keys[i]);
                }
            }
            else
            {
                selectedKeys.Add(key);
                anchorKey = key;
            }
        }
        else
        {
            if (!selectedKeys.Remove(key))
            {
                selectedKeys.Add(key);
            }
            anchorKey = key;
        }
        RefreshSelection();
    }

    private void SelectAll()
    {
        foreach (var group in rows)
        {
            selectedKeys.Add(GroupKey(group));
        }
        RefreshSelection();
    }

    private void ClearSelection()
    {
        if (selectedKeys.Count == 0)
        {
            return;
        }
        selectedKeys.Clear();
        anchorKey = null;
        RefreshSelection();
    }

    private void RefreshSelection()
    {
        var mode = selectedKeys.Count > 0;
        for (var i = 0; i < rows.Count; i++)
        {
            if (chapterList.TryGetElement(i) is ChapterTableRow row && row.Group is { } group)
            {
                row.SetSelection(selectedKeys.Contains(GroupKey(group)), mode);
            }
        }
        UpdateSelectionBar();
    }

    private void UpdateSelectionBar()
    {
        var count = selectedKeys.Count;
        var show = count > 0;
        selectionCount.Text = count == 1 ? "1 selected" : $"{count} selected";
        selectionPrevious.IsEnabled = SelectedGroups().Any(g => g.Number >= 0 && PreviousUnread(g).Count > 0);
        if (show == (selectionHost.Visibility == Visibility.Visible))
        {
            return;
        }
        selectionHost.Visibility = show ? Visibility.Visible : Visibility.Collapsed;
        if (show)
        {
            _ = Motion.FadeIn(selectionHost, Motion.Short4, Motion.Reduced ? 0 : 12);
        }
    }

    private void OnRootKeyDown(object sender, KeyRoutedEventArgs e)
    {
        if (e.Key == VirtualKey.Escape && selectedKeys.Count > 0)
        {
            e.Handled = true;
            ClearSelection();
        }
        else if (e.Key == VirtualKey.A && chaptersPanel.Visibility == Visibility.Visible
                 && Microsoft.UI.Input.InputKeyboardSource.GetKeyStateForCurrentThread(VirtualKey.Control).HasFlag(Windows.UI.Core.CoreVirtualKeyStates.Down)
                 && FocusManager.GetFocusedElement(XamlRoot) is ChapterTableRow)
        {
            e.Handled = true;
            SelectAll();
        }
    }

    private void JumpTo(double number)
    {
        if (groups.Count == 0)
        {
            return;
        }
        var target = groups.Where(g => g.Number >= 0).MinBy(g => Math.Abs(g.Number - number));
        if (target is null)
        {
            Toasts.Show("No numbered chapters", null, Icons.Search, seconds: 3);
            return;
        }
        var key = GroupKey(target);
        if (!rows.Any(g => GroupKey(g) == key))
        {
            unreadOnly.IsChecked = false;
            A11y.NameToggle(unreadOnly, "Unread only");
            groupFilterValue = null;
            ShowGroupChoice();
            BindChapters(animate: false);
        }
        var index = rows.Select(GroupKey).ToList().IndexOf(key);
        if (index < 0)
        {
            return;
        }
        if (chapterList.GetOrCreateElement(index) is ChapterTableRow row)
        {
            row.UpdateLayout();
            row.StartBringIntoView(new BringIntoViewOptions { VerticalAlignmentRatio = 0.35, AnimationDesired = !Motion.Reduced });
            row.Focus(FocusState.Keyboard);
        }
    }

    private async Task ToggleLibraryAsync()
    {
        if (Services.Engine is not { } engine || manga is null)
        {
            SetLibraryState(manga?.Favorite ?? false);
            return;
        }
        if (manga.Favorite)
        {
            await MangaActions.RemoveFromLibraryAsync(mangaId, manga.Title);
        }
        else
        {
            await engine.Library.SetFavoriteAsync(mangaId, true);
            Toasts.Show("Added to your library", glyph: Icons.Library);
        }
        manga = await engine.Library.GetMangaAsync(mangaId) ?? manga;
        BindHeader();
    }

    private void SetPreferredGroup(string? name)
    {
        if (name is null)
        {
            Services.Settings.PreferredGroups.Remove(mangaId);
        }
        else
        {
            Services.Settings.PreferredGroups[mangaId] = name;
        }
        Services.Settings.Save();
        BindChapters(animate: false);
    }

    private void ShowOverflow(FrameworkElement anchor)
    {
        var menu = new MenuFlyout { Placement = FlyoutPlacementMode.BottomEdgeAlignedLeft };
        var allRead = new MenuFlyoutItem { Text = "Mark all as read", Icon = DetailsTheme.Icon(Icons.Check), IsEnabled = groups.Any(g => !g.Read) };
        allRead.Click += (_, _) => _ = Log.Guard("next-details-mark", () => MangaActions.MarkAllReadAsync(mangaId));
        menu.Items.Add(allRead);
        var allUnread = new MenuFlyoutItem { Text = "Mark all as unread", Icon = DetailsTheme.Icon(Icons.Undo2), IsEnabled = groups.Any(g => g.Read || g.InProgress) };
        allUnread.Click += (_, _) => _ = Log.Guard("next-details-mark", () => MarkAsync(groups, false));
        menu.Items.Add(allUnread);
        menu.Items.Add(new MenuFlyoutSeparator());
        var refresh = new MenuFlyoutItem { Text = "Refresh from source", Icon = DetailsTheme.Icon(Icons.Refresh), IsEnabled = !model.Refreshing };
        refresh.Click += (_, _) => _ = Log.Guard("next-details-refresh", () => RefreshAsync(includeDetails: true));
        menu.Items.Add(refresh);
        if (manga?.Favorite == true)
        {
            var categories = new MenuFlyoutItem { Text = "Categories…", Icon = DetailsTheme.Icon(Icons.Tag) };
            categories.Click += (_, _) => _ = Log.Guard("next-details-categories", () => MangaActions.ShowCategoriesAsync(mangaId, overflowButton));
            menu.Items.Add(categories);
        }
        if (groups.Any(g => g.Alternates.Count > 0) && scanlators.Count > 1)
        {
            Services.Settings.PreferredGroups.TryGetValue(mangaId, out var current);
            var preferred = new MenuFlyoutSubItem { Text = "Preferred group", Icon = DetailsTheme.Icon(Icons.Users) };
            var automatic = new RadioMenuFlyoutItem { Text = "Automatic", GroupName = "preferred-group", IsChecked = current is null };
            automatic.Click += (_, _) => SetPreferredGroup(null);
            preferred.Items.Add(automatic);
            preferred.Items.Add(new MenuFlyoutSeparator());
            foreach (var name in scanlators)
            {
                var count = chapters.Count(c => string.Equals(c.Scanlator?.Trim(), name, StringComparison.Ordinal));
                var item = new RadioMenuFlyoutItem
                {
                    Text = $"{name}, {count} {(count == 1 ? "chapter" : "chapters")}",
                    GroupName = "preferred-group",
                    IsChecked = string.Equals(current, name, StringComparison.OrdinalIgnoreCase),
                };
                item.Click += (_, _) => SetPreferredGroup(name);
                preferred.Items.Add(item);
            }
            menu.Items.Add(preferred);
        }
        var merged = manga is { Source: LibraryRefresher.MergedSourceId, MergedRefs.Count: > 0 } || (manga is not null && Tsuzuki.Core.Storage.MergeStoreSwitch.HoldsSources(manga));
        var merge = new MenuFlyoutItem { Text = merged ? "Merged sources…" : "Merge with another title…", Icon = new FontIcon { Glyph = Icons.Merge, FontFamily = (FontFamily)Application.Current.Resources["TzIconFont"] } };
        merge.Click += (_, _) => _ = Log.Guard("next-details-merge", () => MergeSheet.ShowAsync(mangaId, coverFrame));
        menu.Items.Add(merge);
        if (WebTarget() is { } web)
        {
            var open = new MenuFlyoutItem { Text = "Open on " + web.Name, Icon = DetailsTheme.Icon(Icons.ExternalLink) };
            open.Click += (_, _) => _ = Log.Guard("next-details-web", async () => await Launcher.LaunchUriAsync(web.Url));
            menu.Items.Add(open);
        }
        var copy = new MenuFlyoutItem { Text = "Copy title", Icon = DetailsTheme.Icon(Icons.Copy) };
        copy.Click += (_, _) =>
        {
            var package = new DataPackage();
            package.SetText(manga?.Title ?? titleText.Text);
            Clipboard.SetContent(package);
            Toasts.Show("Copied", "Title", Icons.Copy, seconds: 2);
        };
        menu.Items.Add(copy);
        if (manga?.Favorite == true)
        {
            menu.Items.Add(new MenuFlyoutSeparator());
            var remove = new MenuFlyoutItem { Text = "Remove from library", Icon = DetailsTheme.Icon(Icons.Trash2), Foreground = DetailsTheme.Brush("SystemFillColorCriticalBrush") };
            remove.Click += (_, _) => _ = Log.Guard("next-details-remove", async () =>
            {
                if (Services.Engine is not { } engine || manga is null)
                {
                    return;
                }
                await MangaActions.RemoveFromLibraryAsync(mangaId, manga.Title);
                manga = await engine.Library.GetMangaAsync(mangaId) ?? manga;
                BindHeader();
            });
            menu.Items.Add(remove);
        }
        menu.ShowAt(anchor);
    }

    private (Uri Url, string Name)? WebTarget()
    {
        if (manga is null || Services.Engine is not { } engine)
        {
            return null;
        }
        var candidates = new[] { (manga.Source, manga.Url) }.Concat(manga.MergedRefs.Select(r => (r.Source, r.Url)));
        foreach (var (sourceId, url) in candidates)
        {
            if (engine.Sources.Get(sourceId) is not { } source)
            {
                continue;
            }
            try
            {
                return (source.WebUrl(url), source.Name);
            }
            catch (ArgumentException)
            {
            }
        }
        return null;
    }

    private void UpdateSticky()
    {
        if (header.ActualHeight <= 0)
        {
            return;
        }
        var offset = scroller.VerticalOffset;
        SetSticky(offset >= body.Padding.Top + header.ActualHeight);
        var columnsTop = chaptersPanel.Visibility == Visibility.Visible && columnHeader.Visibility == Visibility.Visible
            ? columnHeader.TransformToVisual(body).TransformPoint(new Point(0, 0)).Y
            : double.MaxValue;
        var columnsShown = offset + stickyBar.Height > columnsTop;
        stickyColumns.Visibility = columnsShown ? Visibility.Visible : Visibility.Collapsed;
    }

    private void SetSticky(bool show)
    {
        if (show == stickyShown)
        {
            return;
        }
        stickyShown = show;
        // The window's drag area covers this bar and would swallow clicks on its button.
        App.MainWindow.ReserveTitleBar(show ? Tz.Size.CaptionButtons + stickyContinue.ActualWidth + Tz.Space.Large : 0);
        stickyBar.Visibility = Visibility.Visible;
        stickyBar.IsHitTestVisible = show;
        stickyBar.Opacity = 1;
        var v = Motion.VisualOf(stickyBar);
        var c = v.Compositor;
        v.StartAnimation("Opacity", Motion.Scalar(c, show ? 0 : 1, show ? 1 : 0, Motion.Short4, show ? Curve.StandardDecelerate : Curve.StandardAccelerate));
        if (!Motion.Reduced)
        {
            v.StartAnimation("Translation", Motion.Vector3(c, new(0, show ? -8 : 0, 0), new(0, show ? 0 : -8, 0), Motion.Short4, Curve.StandardDecelerate));
        }
        AutomationProperties.SetAccessibilityView(stickyBar, show ? Microsoft.UI.Xaml.Automation.Peers.AccessibilityView.Content : Microsoft.UI.Xaml.Automation.Peers.AccessibilityView.Raw);
        stickyContinue.IsTabStop = show;
    }

    private void OnLoadedWatch(object sender, RoutedEventArgs e)
    {
        App.MainWindow.Shell.ContentClassChanged += OnContentClass;
        if (Services.AutoTrack is { } linker)
        {
            linker.Bound -= OnAutoBound;
            linker.Bound += OnAutoBound;
        }
        if (Services.Engine is not { } engine)
        {
            return;
        }
        model.Activate();
        engine.Downloads.Changed -= OnDownloadsChanged;
        engine.Downloads.Changed += OnDownloadsChanged;
        Ui.ReaderClosed -= OnReaderClosed;
        Ui.ReaderClosed += OnReaderClosed;
    }

    private void OnUnloadedWatch(object sender, RoutedEventArgs e)
    {
        App.MainWindow.Shell.ContentClassChanged -= OnContentClass;
        App.MainWindow.ReserveTitleBar(0);
        if (Services.AutoTrack is { } linker)
        {
            linker.Bound -= OnAutoBound;
        }
        if (Services.Engine is { } engine)
        {
            engine.Downloads.Changed -= OnDownloadsChanged;
        }
        model.Deactivate();
        Ui.ReaderClosed -= OnReaderClosed;
    }

    private void OnContentClass(object? sender, EventArgs e) => ApplyWidthClass();

    private void OnAutoBound(object? sender, (long MangaId, Tsuzuki.Core.Tracking.ITracker Tracker) bound)
    {
        if (bound.MangaId != mangaId) return;
        Ui.Enqueue(DispatcherQueue, async () =>
        {
            if (!IsLoaded || trackingButton.Flyout?.IsOpen == true) return;
            Toasts.Show(
                "Linked to " + bound.Tracker.Name,
                manga?.Title,
                Icons.Check,
                actionLabel: "Undo",
                action: lead => _ = Log.Guard("autotrack-undo", async () =>
                {
                    await Services.AutoTrack!.UndoAsync(mangaId, bound.Tracker.Id);
                    await RefreshTrackingAsync();
                }),
                seconds: 6);
            await RefreshTrackingAsync();
        }, "autotrack-details-refresh");
    }

    private bool downloadsDirty;

    private void OnDownloadsChanged(object? sender, EventArgs e)
    {
        if (downloadsDirty)
        {
            return;
        }
        downloadsDirty = true;
        Ui.Enqueue(DispatcherQueue, Microsoft.UI.Dispatching.DispatcherQueuePriority.Low, () =>
        {
            downloadsDirty = false;
            for (var i = 0; i < rows.Count; i++)
            {
                if (chapterList.TryGetElement(i) is ChapterTableRow row)
                {
                    row.BindDownload();
                }
            }
        }, "next-details-downloads");
    }

    private void OnReaderClosed(object? sender, EventArgs e) => model.ReaderClosed();

    private HeroParts Parts(bool landsOnCover) => landsOnCover
        ? new([info], [toolbar, chaptersPanel, aboutPanel, glow, stickyHost, selectionHost])
        : new([], [header, toolbar, chaptersPanel, aboutPanel, stickyHost, selectionHost]);

    private void ApplyCoverShape()
    {
        var (width, height) = DetailsHeaderLayout.CoverSize(headerStyle, App.MainWindow.Shell.ContentClass, PageWidth() - 2 * PadX, coverRatio);
        coverFrame.Width = glow.Width = width;
        coverFrame.Height = glow.Height = height;
        // The buttons sit a little above the lower edge of the cover.
        info.MinHeight = headerStyle == DetailsHeaderStyle.Centred ? 0 : Math.Max(0, height - Tz.Space.Large - Tz.Space.Section);
    }

    private Rect LandingCover() =>
        ContainerTransform.ToRect(DetailsHeaderLayout.Cover(headerStyle, App.MainWindow.Shell.ContentClass, PageWidth(), PadX, PadX, BodyTop, coverRatio));

    public async Task EnterAsync(FrameworkElement? below)
    {
        DevHarness.Mark("next details enter");
        await transition.EnterAsync(below, snapshot, BindSnapshotHeader, LandingCover, Parts, flight => _ = Log.Guard("next-details", () => LoadAsync(flight)));
        headerCover.RefreshQuietly();
    }

    public Task ExitAsync(FrameworkElement? below)
    {
        DevHarness.Mark("next details exit");
        return transition.ExitAsync(below, ContainerTransform.BoundsIn(coverFrame, this), Parts);
    }

    public void SkipTransition() => transition.Skip();

    private sealed partial class GroupCollection : ObservableCollection<ChapterGroup>
    {
        public void ReplaceAll(IEnumerable<ChapterGroup> items)
        {
            Items.Clear();
            foreach (var item in items)
            {
                Items.Add(item);
            }
            OnPropertyChanged(new PropertyChangedEventArgs(nameof(Count)));
            OnPropertyChanged(new PropertyChangedEventArgs("Item[]"));
            OnCollectionChanged(new NotifyCollectionChangedEventArgs(NotifyCollectionChangedAction.Reset));
        }
    }
}
