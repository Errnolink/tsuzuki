using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Controls.Primitives;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Tsuzuki.App.Design;
using Tsuzuki.Core.Library;
using Tsuzuki.Core.Reader;
using DispatcherQueuePriority = Microsoft.UI.Dispatching.DispatcherQueuePriority;

namespace Tsuzuki.App.Reader;

public sealed partial class ReaderPage
{
    private static readonly int[] AutoHideChoices = [2000, 4000, 8000, 0];
    private static readonly string[] BackgroundChoices = ["black", "gray", "white"];

    private readonly NextThumbnails thumbnails = new();
    private Grid? nextTop;
    private Grid? nextBottom;
    private Grid? nextDrag;
    private ColumnDefinition? nextCaption;
    private TextBlock? nextTitle;
    private TextBlock? nextSubtitle;
    private FontIcon? nextFullIcon;
    private Button? nextPrev;
    private Button? nextNext;
    private FontIcon? nextPrevIcon;
    private FontIcon? nextNextIcon;
    private Grid? navRow;
    private Button? goToButton;
    private ScrollView? filmScroll;
    private ItemsRepeater? filmRepeater;
    private FilmFactory? filmFactory;
    private Slider? nextSlider;
    private Grid? explorer;
    private ItemsRepeater? explorerRepeater;
    private ThumbFactory? explorerFactory;
    private TextBlock? explorerTitle;
    private bool syncingSettings;

    private FrameworkElement ChromeTop => nextTop!;
    private FrameworkElement ChromeBottom => nextBottom!;
    private UIElement ActiveDragArea => nextDrag!;
    private Slider ActiveSlider => nextSlider!;
    private float TopShift => (float)(nextTop?.ActualHeight > 0 ? nextTop.ActualHeight : Tz.Size.ReaderTop);
    private float BottomShift => (float)Math.Max(TopShift, nextBottom.ActualHeight);
    private double BottomRevealZone => chromeVisible ? nextBottom.ActualHeight : TopShift;
    private bool ExplorerOpen => explorer?.Visibility == Visibility.Visible;

    private static FontFamily SymbolFont => (FontFamily)Application.Current.Resources["TzIconFont"];

    private static Style TextStyle(string key) => (Style)Application.Current.Resources[key];

    private static FontIcon Icon(string glyph, double size = 16) => new() { Glyph = glyph, FontFamily = SymbolFont, FontSize = size };

    private static Button IconButton(string glyph, string name)
    {
        var button = Design.ToolButton.Create(glyph, name);
        button.Foreground = Design.Theme.Brush("TzOnImage");
        return button;
    }

    private void BuildNextChrome()
    {
        HintBar.Margin = new Thickness(0, 0, 0, Tz.Space.ListEnd);
        var bar = Design.Theme.Brush("TzReaderChrome");
        var stroke = Design.Theme.Brush("TzOnImageStroke");

        var back = IconButton(Icons.ArrowLeft, "Close reader (Esc)");
        back.Click += (_, _) => _ = CloseAsync();
        nextTitle = new TextBlock { Style = TextStyle("TzBodyStrong"), VerticalAlignment = VerticalAlignment.Center, TextWrapping = TextWrapping.NoWrap, TextTrimming = TextTrimming.CharacterEllipsis, MaxWidth = Tz.Measure.Message };
        nextSubtitle = new TextBlock { Style = TextStyle("TzCaption"), VerticalAlignment = VerticalAlignment.Center, TextWrapping = TextWrapping.NoWrap, TextTrimming = TextTrimming.CharacterEllipsis, Visibility = Visibility.Collapsed };
        var heading = new StackPanel { Orientation = Orientation.Horizontal, Spacing = Tz.Space.Medium, VerticalAlignment = VerticalAlignment.Center, Margin = new Thickness(Tz.Space.Compact, 0, 0, 0), Children = { nextTitle, nextSubtitle } };
        Root.SizeChanged += (_, _) => nextTitle.MaxWidth = Math.Clamp(Root.ActualWidth - 480, 100, Tz.Measure.Message);
        nextDrag = new Grid { Background = new SolidColorBrush(Microsoft.UI.Colors.Transparent) };
        var readingMode = IconButton(Icons.BookOpen, "Reading mode");
        readingMode.Content = new FontIcon { Glyph = Icons.BookOpen, FontFamily = (FontFamily)Application.Current.Resources["TzIconFont"], FontSize = Tz.Icon.Medium };
        readingMode.Click += (_, _) => CycleReadingMode();
        var gear = IconButton(Icons.Settings, "Reader settings");
        gear.Flyout = BuildSettingsFlyout();
        var full = IconButton(Icons.Maximize, "Full screen (F11)");
        nextFullIcon = (FontIcon)full.Content;
        full.Click += (_, _) => ToggleFullscreen();
        var actions = new StackPanel { Orientation = Orientation.Horizontal, Spacing = Tz.Space.Tiny, VerticalAlignment = VerticalAlignment.Center, Margin = new Thickness(0), Children = { readingMode, gear, full } };
        nextCaption = new ColumnDefinition { Width = new GridLength(Tz.Size.CaptionButtons + Tz.Space.Medium) };
        var captionHeight = App.MainWindow.AppWindow.TitleBar.Height / (Root.XamlRoot?.RasterizationScale ?? 1);
        nextTop = new Grid
        {
            Name = "ReaderTop",
            Height = captionHeight,
            VerticalAlignment = VerticalAlignment.Top,
            Padding = new Thickness(Tz.Space.Small, 0, 0, 0),
            ColumnSpacing = Tz.Space.XSmall,
            Background = bar,
            BorderBrush = stroke,
            BorderThickness = new Thickness(0, 0, 0, Tz.Space.Hairline),
            RequestedTheme = ElementTheme.Dark,
            ColumnDefinitions =
            {
                new ColumnDefinition { Width = GridLength.Auto },
                new ColumnDefinition { Width = GridLength.Auto },
                new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) },
                new ColumnDefinition { Width = GridLength.Auto },
                nextCaption,
            },
            Children = { back, heading, nextDrag, actions },
        };
        Grid.SetColumn(heading, 1);
        Grid.SetColumn(nextDrag, 2);
        Grid.SetColumn(actions, 3);

        filmFactory = new FilmFactory(this, thumbnails);
        filmRepeater = new ItemsRepeater
        {
            ItemTemplate = filmFactory,
            Layout = new StackLayout { Orientation = Orientation.Horizontal, Spacing = Tz.Space.Compact },
            XYFocusKeyboardNavigation = XYFocusKeyboardNavigationMode.Enabled,
            TabFocusNavigation = KeyboardNavigationMode.Once,
        };
        AutomationProperties.SetName(filmRepeater, "Filmstrip");
        filmScroll = new ScrollView
        {
            Content = filmRepeater,
            ContentOrientation = ScrollingContentOrientation.Horizontal,
            HorizontalScrollMode = ScrollingScrollMode.Enabled,
            VerticalScrollMode = ScrollingScrollMode.Disabled,
            HorizontalScrollBarVisibility = ScrollingScrollBarVisibility.Auto,
            VerticalScrollBarVisibility = ScrollingScrollBarVisibility.Hidden,
            Height = Tz.Size.FilmHeight + Tz.Space.XSmall,
            HorizontalAlignment = HorizontalAlignment.Center,
            Visibility = Services.Settings.ReaderFilmstrip ? Visibility.Visible : Visibility.Collapsed,
        };

        nextSlider = new Slider
        {
            Style = (Style)Application.Current.Resources["TzReaderSlider"],
            Minimum = 1,
            Maximum = 1,
            StepFrequency = 1,
            TickPlacement = TickPlacement.Inline,
            IsThumbToolTipEnabled = false,
            VerticalAlignment = VerticalAlignment.Center,
            Margin = new Thickness(Tz.Space.Compact, 0, Tz.Space.Compact, 0),
        };
        AutomationProperties.SetName(nextSlider, "Page");
        nextSlider.ValueChanged += (_, e) => OnSliderChanged(e.NewValue, e.OldValue);
        WireScrubber(nextSlider, vertical: false);
        goToButton = new Button
        {
            Style = (Style)Application.Current.Resources["TzGhostButton"],
            Content = string.Empty,
            Padding = new Thickness(Tz.Space.Small, 0, Tz.Space.Small, 0),
            VerticalAlignment = VerticalAlignment.Center,
        };
        ToolTipService.SetToolTip(goToButton, "Go to page (G)");
        AutomationProperties.SetName(goToButton, "Go to page (G)");
        goToButton.Click += (_, _) => ShowGoTo();

        nextPrev = IconButton(Icons.SkipBack, "Previous chapter ([)");
        nextPrev.Click += (_, _) => _ = GoChapterAsync(-1);
        nextPrevIcon = (FontIcon)nextPrev.Content;
        nextPrevIcon.MirroredWhenRightToLeft = true;
        nextNext = IconButton(Icons.SkipForward, "Next chapter (])");
        nextNext.Click += (_, _) => _ = NextChapterAsync();
        nextNextIcon = (FontIcon)nextNext.Content;
        nextNextIcon.MirroredWhenRightToLeft = true;

        navRow = new Grid
        {
            ColumnSpacing = Tz.Space.Small,
            ColumnDefinitions = { new ColumnDefinition(), new ColumnDefinition(), new ColumnDefinition(), new ColumnDefinition() },
            Children = { nextPrev, nextSlider, goToButton, nextNext },
        };

        Grid.SetRow(navRow, 1);
        nextBottom = new Grid
        {
            Name = "ReaderBottom",
            VerticalAlignment = VerticalAlignment.Bottom,
            Padding = new Thickness(Tz.Space.Medium, Tz.Space.XSmall, Tz.Space.Medium, Tz.Space.XSmall),
            RowSpacing = Tz.Space.Tiny,
            Background = bar,
            BorderBrush = stroke,
            BorderThickness = new Thickness(0, Tz.Space.Hairline, 0, 0),
            RequestedTheme = ElementTheme.Dark,
            RowDefinitions = { new RowDefinition { Height = GridLength.Auto }, new RowDefinition { Height = GridLength.Auto } },
            Children = { filmScroll, navRow },
        };

        Root.Children.Insert(Root.Children.IndexOf(HintBar), nextBottom);
        Root.Children.Insert(Root.Children.IndexOf(HintBar), nextTop);
        Root.SizeChanged += (_, _) => AlignTopChrome();
        BuildPreviewControls();
        Root.SizeChanged += (_, _) => ApplyBarsClass();
        ApplyBarsClass();
        ApplyBackground();
        ApplyAutoHide();
        ApplyNextState();
    }

    private void AlignTopChrome()
    {
        if (nextTop is not { } top || Root.XamlRoot is null)
        {
            return;
        }
        var captionHeight = App.MainWindow.AppWindow.TitleBar.Height / Root.XamlRoot.RasterizationScale;
        if (captionHeight > 0 && Math.Abs(top.Height - captionHeight) > 0.5)
        {
            top.Height = captionHeight;
        }
    }

    private void ApplyBarsClass()
    {
        var paged = layout != ReaderLayout.Strip;
        nextBottom!.Visibility = paged ? Visibility.Visible : Visibility.Collapsed;
        filmScroll!.Visibility = paged && Services.Settings.ReaderFilmstrip ? Visibility.Visible : Visibility.Collapsed;
        LayoutRail();
    }

    private void CycleReadingMode() => SetLayout(layout switch
    {
        ReaderLayout.Single => ReaderLayout.Double,
        ReaderLayout.Double => ReaderLayout.Strip,
        _ => ReaderLayout.Single,
    });

    private void ArrangeBarRow(bool rightToLeft)
    {
        if (navRow is null) return;
        var order = Tsuzuki.Presentation.ReaderBarOrder.For(rightToLeft).LeftToRight;
        for (var i = 0; i < order.Length; i++)
        {
            FrameworkElement part = order[i] switch
            {
                Tsuzuki.Presentation.ReaderBarPart.PrevChapter => nextPrev!,
                Tsuzuki.Presentation.ReaderBarPart.Track => nextSlider!,
                Tsuzuki.Presentation.ReaderBarPart.Position => goToButton!,
                _ => nextNext!,
            };
            Grid.SetColumn(part, i);
            navRow.ColumnDefinitions[i].Width = part == nextSlider ? new GridLength(1, GridUnitType.Star) : GridLength.Auto;
        }
    }

    private Flyout BuildSettingsFlyout()
    {
        var layoutChoice = new RadioButtons { Header = "Layout", Items = { "Single page", "Two pages", "Long strip" } };
        var directionChoice = new RadioButtons { Header = "Reading direction", Items = { "Right to left", "Left to right" } };
        var fitChoice = new RadioButtons { Header = "Fit", Items = { "Fit to screen", "Fit width", "Original size" } };
        var offsetSwitch = new ToggleSwitch { Header = "Offset page pairs by one" };
        var backgroundChoice = new RadioButtons { Header = "Background", Items = { "Black", "Dark gray", "White" } };
        var hideChoice = new ComboBox { Header = "Hide controls after", Items = { "2 seconds", "4 seconds", "8 seconds", "Never" }, MinWidth = Tz.Measure.Field };
        var wheelChoice = new ComboBox { Header = "Wheel scroll (long strip)", Items = { "System", "Quarter page", "Half page", "Full page" }, MinWidth = Tz.Measure.Field };
        var sideChoice = new ComboBox { Header = "Scroll slider", Items = { "Left", "Right" } };
        sideChoice.SelectionChanged += (_, _) =>
        {
            if (syncingSettings || sideChoice.SelectedIndex < 0) return;
            Services.Settings.StripSliderLeft = sideChoice.SelectedIndex == 0;
            Services.Settings.Save();
            LayoutRail();
        };
        var copiesChoice = new RadioButtons { Header = "Scanlation group" };
        var filmstripItem = new ToggleMenuFlyoutItem { Text = "Filmstrip (S)" };
        var explorerItem = new MenuFlyoutItem { Text = "Page thumbnails (T)" };
        AutomationProperties.SetName(layoutChoice, "Layout");
        AutomationProperties.SetName(directionChoice, "Reading direction");
        AutomationProperties.SetName(fitChoice, "Fit");
        AutomationProperties.SetName(offsetSwitch, "Offset page pairs by one");
        AutomationProperties.SetName(backgroundChoice, "Background");
        AutomationProperties.SetName(hideChoice, "Hide controls after");
        AutomationProperties.SetName(copiesChoice, "Scanlation group");
        filmstripItem.Click += (_, _) =>
        {
            ToggleFilmstrip();
            filmstripItem.IsChecked = Services.Settings.ReaderFilmstrip;
        };
        explorerItem.Click += (_, _) => ToggleExplorer();

        void Sync()
        {
            syncingSettings = true;
            layoutChoice.SelectedIndex = layout switch { ReaderLayout.Single => 0, ReaderLayout.Double => 1, _ => 2 };
            directionChoice.SelectedIndex = rightToLeft ? 0 : 1;
            fitChoice.SelectedIndex = fit switch { PageFit.Screen => 0, PageFit.Width => 1, _ => 2 };
            offsetSwitch.IsOn = spreadOffset;
            backgroundChoice.SelectedIndex = Math.Max(0, Array.IndexOf(BackgroundChoices, Services.Settings.ReaderBackground));
            hideChoice.SelectedIndex = Math.Max(0, Array.IndexOf(AutoHideChoices, Services.Settings.ReaderAutoHideMs));
            wheelChoice.SelectedIndex = Math.Min(3, Math.Max(0, Services.Settings.ReaderWheelScroll));
            var copies = CurrentCopies();
            if (copies.Count > 1)
            {
                copiesChoice.Items.Clear();
                foreach (var copy in copies)
                {
                    copiesChoice.Items.Add(copy.Scanlator ?? "Unknown group");
                }
                copiesChoice.SelectedIndex = copies.FindIndex(c => c.ChapterId == chapter!.ChapterId);
                copiesChoice.Visibility = Visibility.Visible;
            }
            else
            {
                copiesChoice.Items.Clear();
                copiesChoice.Visibility = Visibility.Collapsed;
            }
            filmstripItem.IsChecked = Services.Settings.ReaderFilmstrip;
            var paged = layout != ReaderLayout.Strip;
            filmstripItem.Visibility = paged ? Visibility.Visible : Visibility.Collapsed;
            sideChoice.Visibility = paged ? Visibility.Collapsed : Visibility.Visible;
            sideChoice.SelectedIndex = Services.Settings.StripSliderLeft ? 0 : 1;
            directionChoice.IsEnabled = paged;
            fitChoice.IsEnabled = paged;
            offsetSwitch.IsEnabled = layout == ReaderLayout.Double;
            syncingSettings = false;
        }

        layoutChoice.SelectionChanged += (_, _) =>
        {
            if (!syncingSettings && layoutChoice.SelectedIndex >= 0)
            {
                SetLayout(layoutChoice.SelectedIndex switch { 0 => ReaderLayout.Single, 1 => ReaderLayout.Double, _ => ReaderLayout.Strip });
                Sync();
            }
        };
        directionChoice.SelectionChanged += (_, _) =>
        {
            if (!syncingSettings && directionChoice.SelectedIndex >= 0 && (directionChoice.SelectedIndex == 0) != rightToLeft)
            {
                ToggleDirection();
                Sync();
            }
        };
        fitChoice.SelectionChanged += (_, _) =>
        {
            if (!syncingSettings && fitChoice.SelectedIndex >= 0)
            {
                SetFit(fitChoice.SelectedIndex switch { 0 => PageFit.Screen, 1 => PageFit.Width, _ => PageFit.Original });
                Sync();
            }
        };
        offsetSwitch.Toggled += (_, _) =>
        {
            if (!syncingSettings && offsetSwitch.IsOn != spreadOffset)
            {
                ToggleOffset();
                Sync();
            }
        };
        backgroundChoice.SelectionChanged += (_, _) =>
        {
            if (!syncingSettings && backgroundChoice.SelectedIndex >= 0)
            {
                Services.Settings.ReaderBackground = BackgroundChoices[backgroundChoice.SelectedIndex];
                Services.Settings.Save();
                ApplyBackground();
            }
        };
        hideChoice.SelectionChanged += (_, _) =>
        {
            if (!syncingSettings && hideChoice.SelectedIndex >= 0)
            {
                Services.Settings.ReaderAutoHideMs = AutoHideChoices[hideChoice.SelectedIndex];
                Services.Settings.Save();
                ApplyAutoHide();
            }
        };
        wheelChoice.SelectionChanged += (_, _) =>
        {
            if (!syncingSettings && wheelChoice.SelectedIndex >= 0)
            {
                Services.Settings.ReaderWheelScroll = wheelChoice.SelectedIndex;
                Services.Settings.Save();
                UpdateStripWheelOwnership();
            }
        };
        copiesChoice.SelectionChanged += (_, _) =>
        {
            if (!syncingSettings && copiesChoice.SelectedIndex >= 0)
            {
                var copies = CurrentCopies();
                if (copiesChoice.SelectedIndex < copies.Count)
                {
                    _ = Log.Guard("reader switch copy", () => SwitchCopyAsync(copies[copiesChoice.SelectedIndex]));
                }
            }
        };

        var flyout = new Flyout
        {
            Placement = FlyoutPlacementMode.BottomEdgeAlignedRight,
            Content = new StackPanel
            {
                Spacing = Tz.Space.Large,
                Width = Tz.Measure.Menu,
                Children = { layoutChoice, directionChoice, fitChoice, offsetSwitch, sideChoice, backgroundChoice, hideChoice, wheelChoice, copiesChoice, filmstripItem, explorerItem },
            },
        };
        flyout.Opening += (_, _) => Sync();
        flyout.Closed += (_, _) => Focus(FocusState.Programmatic);
        return flyout;
    }

    private static Windows.UI.Color ResourceColor(string key) => Application.Current.Resources[key] switch
    {
        Windows.UI.Color color => color,
        SolidColorBrush brush => brush.Color,
        _ => Microsoft.UI.Colors.Transparent,
    };

    private void ApplyBackground()
    {
        var choice = Services.Settings.ReaderBackground;
        var light = choice == "white";
        if (current == this)
        {
            App.MainWindow.SetCaptionContrast(chromeVisible || !light);
        }
        Ground.Background = new SolidColorBrush(choice switch
        {
            "gray" => Design.Theme.Color("TzReaderChrome"),
            "white" => ResourceColor("TzOnImageColor"),
            _ => ResourceColor("TzOnImageScrimBase"),
        });
        var ink = new SolidColorBrush(light ? ResourceColor("TzReaderBackground") : ResourceColor("TzOnImageColor"));
        MessageTitle.Foreground = ink;
        LoadingRing.Foreground = ink;
        MessageBody.Foreground = Design.Theme.Brush(light ? "TzOnImageScrim" : "TzOnImageSecondary");
    }

    private void ApplyAutoHide()
    {
        var ms = Services.Settings.ReaderAutoHideMs;
        chromeTimer.Interval = TimeSpan.FromMilliseconds(ms > 0 ? ms : 2400);
        if (ms > 0 && chromeVisible)
        {
            chromeTimer.Stop();
            chromeTimer.Start();
        }
    }

    private bool AutoHideEnabled => Services.Settings.ReaderAutoHideMs > 0;

    private void ApplyNextState()
    {
        if (nextBottom is not null)
        {
            ApplyBarsClass();
            RebuildFilm();
            StepStage(animate: false);
        }
        var flow = rightToLeft && layout != ReaderLayout.Strip ? FlowDirection.RightToLeft : FlowDirection.LeftToRight;
        ArrangeBarRow(flow == FlowDirection.RightToLeft);
        if (nextSlider is not null)
        {
            nextSlider.FlowDirection = flow;
        }
        if (nextPrevIcon is not null && nextNextIcon is not null)
        {
            nextPrevIcon.FlowDirection = flow;
            nextNextIcon.FlowDirection = flow;
        }
        if (filmScroll is not null)
        {
            filmScroll.FlowDirection = flow;
        }
        if (explorerRepeater is not null)
        {
            explorerRepeater.FlowDirection = flow;
        }
        if (pages.Count > 0)
        {
            var (first, second) = layout == ReaderLayout.Strip ? (index, null) : SpreadFor(index);
            UpdateThumbPosition(first, second);
        }
    }

    private void UpdateNextTitle()
    {
        if (nextTitle is null || nextSubtitle is null || chapter is not { } current)
        {
            return;
        }
        var number = current.ChapterNumber >= 0 ? "Ch. " + Format.ChapterNumber(current.ChapterNumber) : current.Name;
        nextTitle.Text = manga?.Title is { Length: > 0 } title ? title : number;
        nextSubtitle.Text = current.ChapterNumber >= 0 ? "Chapter " + Format.ChapterNumber(current.ChapterNumber) : current.Name;
        nextSubtitle.Visibility = nextTitle.Text == number ? Visibility.Collapsed : Visibility.Visible;
    }

    private List<ChapterRow> CurrentCopies()
    {
        var position = CurrentGroupIndex();
        if (position < 0)
        {
            return [];
        }
        var group = session.Ascending[position];
        return new[] { group.Primary }.Concat(group.Alternates).Where(c => c.Readable && c.ExternalUrl is null).ToList();
    }

    private async Task SwitchCopyAsync(ChapterRow copy)
    {
        if (loadingChapter || chapter?.ChapterId == copy.ChapterId)
        {
            return;
        }
        Flash(copy.Scanlator ?? "Unknown group");
        await LoadChapterAsync(copy.ChapterId, index);
    }

    private void ToggleFilmstrip()
    {
        if (filmScroll is null || layout == ReaderLayout.Strip) return;
        var show = !Services.Settings.ReaderFilmstrip;
        Services.Settings.ReaderFilmstrip = show;
        Services.Settings.Save();
        ApplyBarsClass();
        Flash(show ? "Filmstrip on" : "Filmstrip off");
        SetChrome(true);
        ApplyNextState();
    }

    private void ResetThumbnails()
    {
        if (filmRepeater is not null)
        {
            filmRepeater.ItemsSource = null;
        }
        if (explorerRepeater is not null)
        {
            explorerRepeater.ItemsSource = null;
        }
        CancelPreview();
        filmFactory?.Reset();
        explorerFactory?.Reset();
        if (pages.Count == 0 || chapter is null)
        {
            thumbnails.Clear();
            goToButton!.Content = string.Empty;
            return;
        }
        thumbnails.Load(pages, chapter.Source);
        RebuildFilm();
        if (explorerRepeater is not null)
        {
            explorerRepeater.ItemsSource = Enumerable.Range(0, pages.Count).ToList();
        }
        if (nextSlider is not null)
        {
            nextSlider.TickFrequency = Math.Max(1, pages.Count - 1);
        }
    }

    private void UpdateThumbPosition(int first, int? second)
    {
        var last = second ?? first;
        explorerFactory?.SetCurrent(first, last);
        if (layout == ReaderLayout.Strip) return;
        goToButton!.Content = second is int end ? $"{first + 1}–{end + 1} of {pages.Count}" : $"{first + 1} of {pages.Count}";
        AutomationProperties.SetName(goToButton, $"{goToButton.Content}, go to page");
        HighlightFilm(first);
    }

    private void OnSliderChanged(double value, double previous)
    {
        var target = (int)value - 1;
        if (!suppressSlider && !loadingChapter && target != index && pages.Count > 0 && Math.Abs(value - previous) > 0.5)
        {
            JumpToPage(target);
        }
    }

    private void JumpToPage(int page)
    {
        if (loadingChapter || pages.Count == 0)
        {
            return;
        }
        page = Math.Clamp(page, 0, pages.Count - 1);
        if (layout == ReaderLayout.Strip)
        {
            index = page;
            ScrollStripTo(page);
            UpdatePageLabels(page, null);
            QueueProgress(page);
        }
        else
        {
            _ = GoToPageAsync(page, animate: false);
        }
    }

    private void ToggleExplorer()
    {
        if (ExplorerOpen)
        {
            CloseExplorer();
        }
        else
        {
            OpenExplorer();
        }
    }

    private void OpenExplorer()
    {
        if (pages.Count == 0 || loadingChapter || chapter is null)
        {
            return;
        }
        HideGoTo(refocus: false);
        if (explorer is null)
        {
            BuildExplorer();
        }
        explorerTitle!.Text = $"{ChapterTitle(chapter)}, {pages.Count} pages";
        explorerRepeater!.ItemsSource ??= Enumerable.Range(0, pages.Count).ToList();
        var (first, second) = layout == ReaderLayout.Strip ? (index, null) : SpreadFor(index);
        explorerFactory!.SetCurrent(first, second ?? first);
        explorer!.Visibility = Visibility.Visible;
        if (!Motion.Reduced)
        {
            _ = Motion.FadeIn(explorer, Motion.Short4);
        }
        DispatcherQueue.TryEnqueue(DispatcherQueuePriority.Low, () =>
        {
            if (!ExplorerOpen || first >= pages.Count)
            {
                return;
            }
            var element = explorerRepeater.GetOrCreateElement(first);
            element.UpdateLayout();
            element.StartBringIntoView(new BringIntoViewOptions { VerticalAlignmentRatio = 0.4, AnimationDesired = false });
            if (element is Control control)
            {
                control.Focus(FocusState.Keyboard);
            }
        });
    }

    private void CloseExplorer()
    {
        if (explorer is null)
        {
            return;
        }
        explorer.Visibility = Visibility.Collapsed;
        Focus(FocusState.Programmatic);
    }

    private void BuildExplorer()
    {
        explorerFactory = new ThumbFactory(thumbnails, Tz.Size.ExplorerWidth, Tz.Size.ExplorerHeight, page =>
        {
            CloseExplorer();
            JumpToPage(page);
        }, Tz.Radius("TzCoverRadius"));
        explorerRepeater = new ItemsRepeater
        {
            ItemTemplate = explorerFactory,
            Layout = new UniformGridLayout
            {
                MinItemWidth = Tz.Size.ExplorerWidth,
                MinItemHeight = Tz.Size.ExplorerHeight,
                MinRowSpacing = Tz.Space.Medium,
                MinColumnSpacing = Tz.Space.Medium,
                ItemsJustification = UniformGridLayoutItemsJustification.Center,
            },
            XYFocusKeyboardNavigation = XYFocusKeyboardNavigationMode.Enabled,
            TabFocusNavigation = KeyboardNavigationMode.Once,
            Margin = new Thickness(Tz.Space.Section, Tz.Space.XSmall, Tz.Space.Section, Tz.Space.Section),
        };
        AutomationProperties.SetName(explorerRepeater, "Pages");
        explorerTitle = new TextBlock { Style = TextStyle("TzSubtitle"), TextTrimming = TextTrimming.CharacterEllipsis, VerticalAlignment = VerticalAlignment.Center };
        var close = IconButton(Icons.Close, "Close thumbnails (Esc)");
        close.Click += (_, _) => CloseExplorer();
        var header = new Grid
        {
            Padding = new Thickness(Tz.Space.Section, Tz.Space.Large, Tz.Space.Medium, Tz.Space.Medium),
            ColumnDefinitions = { new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) }, new ColumnDefinition { Width = GridLength.Auto } },
            Children = { explorerTitle, close },
        };
        Grid.SetColumn(close, 1);
        var scroll = new ScrollView { Content = explorerRepeater, VerticalScrollBarVisibility = ScrollingScrollBarVisibility.Auto };
        Grid.SetRow(scroll, 1);
        var panel = new Grid
        {
            MaxWidth = Tz.Measure.List,
            Margin = new Thickness(Tz.Space.ListEnd, Tz.Space.Block, Tz.Space.ListEnd, Tz.Space.Block),
            CornerRadius = Tz.Radius("TzCardRadius"),
            Background = Design.Theme.Brush("TzReaderChrome"),
            BorderBrush = Design.Theme.Brush("TzOnImageStroke"),
            BorderThickness = new Thickness(Tz.Space.Hairline),
            RowDefinitions = { new RowDefinition { Height = GridLength.Auto }, new RowDefinition { Height = new GridLength(1, GridUnitType.Star) } },
            Children = { header, scroll },
        };
        AutomationProperties.SetName(panel, "Page thumbnails");
        explorer = new Grid
        {
            Background = Design.Theme.Brush("TzOnImageScrim"),
            RequestedTheme = ElementTheme.Dark,
            Visibility = Visibility.Collapsed,
            Children = { panel },
        };
        explorer.Tapped += (_, e) =>
        {
            if (e.OriginalSource == explorer)
            {
                CloseExplorer();
            }
            e.Handled = true;
        };
        explorer.DoubleTapped += (_, e) => e.Handled = true;
        Root.Children.Insert(Root.Children.IndexOf(ShortcutLayer), explorer);
    }
}

