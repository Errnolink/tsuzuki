using System.Runtime.InteropServices;
using Microsoft.UI;
using Microsoft.UI.Input;
using Microsoft.UI.Windowing;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Tsuzuki.App.Design;
using Tsuzuki.App.Navigation;
using Windows.Graphics;
using Windows.System;

namespace Tsuzuki.App;

public sealed partial class MainWindow : Window
{
    private readonly Dictionary<string, Func<FrameworkElement>> rootFactories = [];
    private Design.CommandPalette? palette;
    private (SyncChipState State, string Status) sync = (SyncChipState.Starting, "Starting sync");

    private readonly Tsuzuki.Presentation.BackRoute route = new();

    public NavHost Nav { get; }
    public Next.Shell Shell { get; }

    public Grid ReaderLayer => ReaderHost;
    public StackPanel Toasts => ToastHost;
    public StackPanel InfoBars => InfoBarHost;
    public UIElement ContentRoot => Root;

    public MainWindow()
    {
        InitializeComponent();
        ExtendsContentIntoTitleBar = true;
        SetTitleBar(AppTitleBar);
        AppWindow.TitleBar.PreferredHeightOption = TitleBarHeightOption.Tall;
        AppWindow.TitleBar.ButtonBackgroundColor = Colors.Transparent;
        AppWindow.TitleBar.ButtonInactiveBackgroundColor = Colors.Transparent;
        var icon = Path.Combine(AppContext.BaseDirectory, "Assets", "Tsuzuki.ico");
        if (File.Exists(icon))
        {
            AppWindow.SetIcon(icon);
        }
        SizeWindow();
        ApplyStyle();

        Nav = new NavHost(PageHost);
        Shell = new Next.Shell(this);
        Grid.SetRowSpan(Shell.Pane, 2);
        Root.Children.Insert(0, Shell.Pane);
        Nav.Changed += (_, _) =>
        {
            if (Nav.CurrentRoot is { } root)
            {
                route.Visit(root);
            }
            Shell.Pane.Back.IsEnabled = Nav.CanGoBack || Nav.CurrentRoot != "home";
        };
        Root.PreviewKeyDown += (_, e) => Reader.ReaderPage.TakeKey(e);
        Root.KeyDown += (_, e) =>
        {
            if (e.Key == VirtualKey.Escape && !Ui.ReaderOpen)
            {
                e.Handled = StepBack();
            }
        };
        Root.AddHandler(UIElement.PointerPressedEvent, new PointerEventHandler(OnRootPointerPressed), true);
        Root.KeyboardAcceleratorPlacementMode = KeyboardAcceleratorPlacementMode.Hidden;
        Root.KeyboardAccelerators.Add(Accelerator(VirtualKey.Left, VirtualKeyModifiers.Menu, () => _ = GoBackAsync()));
        Root.KeyboardAccelerators.Add(Accelerator(VirtualKey.F, VirtualKeyModifiers.Control, () =>
        {
            if (ReaderLayer.Visibility == Visibility.Visible) return;
            Shell.FocusSearch();
        }));
        Root.KeyboardAccelerators.Add(Accelerator(VirtualKey.K, VirtualKeyModifiers.Control, () =>
        {
            if (!Ui.ReaderOpen) OpenPalette(Shell.SearchText.Trim());
        }));
        Root.SizeChanged += (_, e) =>
        {
            Shell.WindowWidthChanged(e.NewSize.Width);
            ApplyOverlays(e.NewSize.Width);
        };
        ContentLayer.SizeChanged += (_, e) => Shell.ContentWidthChanged(e.NewSize.Width);
        InfoBarHost.SizeChanged += (_, _) => OffsetPagesForInfoBars();
    }

    private void ApplyStyle()
    {
        TitleRow.Height = new GridLength(0);
        AppTitleBar.Height = Tz.Size.TitleBar;
        InfoBarHost.Spacing = Tz.Space.Small;
        SheetCard.MaxWidth = Tz.Measure.Sheet + 2 * Tz.Space.Section;
        SheetCard.Padding = new Thickness(Tz.Space.Section);
        SheetCard.CornerRadius = Tz.Radius("TzFloatingRadius");
        ToastHost.Margin = new Thickness(0, 0, Tz.Space.Large, Tz.Space.Large);
        ToastHost.Spacing = Tz.Space.Small;
    }

    public void OpenPalette(string text)
    {
        palette ??= new Design.CommandPalette(this, PaletteHost);
        palette.Open(text);
    }

    public void ShowBrowseSource(long sourceId) => Shell.Pane.SelectSource(sourceId);

    public SyncChipState SyncState => sync.State;

    public string SyncStatus => sync.Status;

    internal void RaiseSearchChanged(string text) => SearchChanged?.Invoke(this, text);


    private static KeyboardAccelerator Accelerator(VirtualKey key, VirtualKeyModifiers modifiers, Action action)
    {
        var a = new KeyboardAccelerator { Key = key, Modifiers = modifiers };
        a.Invoked += (_, e) =>
        {
            e.Handled = true;
            action();
        };
        return a;
    }

    [DllImport("user32.dll")]
    private static extern uint GetDpiForWindow(IntPtr hwnd);

    private void SizeWindow()
    {
        var hwnd = WinRT.Interop.WindowNative.GetWindowHandle(this);
        var scale = GetDpiForWindow(hwnd) / 96.0;
        var area = DisplayArea.GetFromWindowId(AppWindow.Id, DisplayAreaFallback.Primary).WorkArea;
        var width = Math.Min((int)((DevHarness.Current?.WindowWidth ?? 1380) * scale), (int)(area.Width * 0.92));
        var height = Math.Min((int)((DevHarness.Current?.WindowHeight ?? 900) * scale), (int)(area.Height * 0.92));
        AppWindow.MoveAndResize(new RectInt32(area.X + (area.Width - width) / 2, area.Y + (area.Height - height) / 2, width, height));
        if (AppWindow.Presenter is OverlappedPresenter presenter)
        {
            presenter.PreferredMinimumWidth = (int)(640 * scale);
            presenter.PreferredMinimumHeight = (int)(520 * scale);
        }
    }

    public void RestoreWindowBounds()
    {
        if (Services.Settings.WindowWidth < 640 || Services.Settings.WindowHeight < 520)
        {
            return;
        }
        var saved = new RectInt32(Services.Settings.WindowX, Services.Settings.WindowY, Services.Settings.WindowWidth, Services.Settings.WindowHeight);
        var area = DisplayArea.GetFromRect(new RectInt32(saved.X, saved.Y, 1, 1), DisplayAreaFallback.Primary).WorkArea;
        if (saved.X < area.X - 16 || saved.Y < area.Y - 16 || saved.X + saved.Width > area.X + area.Width + 16 || saved.Y + saved.Height > area.Y + area.Height + 16)
        {
            return;
        }
        AppWindow.MoveAndResize(saved);
        if (Services.Settings.WindowMaximized && AppWindow.Presenter is OverlappedPresenter presenter)
        {
            presenter.Maximize();
        }
    }

    public void SaveWindowBounds()
    {
        if (AppWindow.Presenter is OverlappedPresenter { State: OverlappedPresenterState.Maximized })
        {
            Services.Settings.WindowMaximized = true;
        }
        else
        {
            var position = AppWindow.Position;
            var size = AppWindow.Size;
            Services.Settings.WindowX = position.X;
            Services.Settings.WindowY = position.Y;
            Services.Settings.WindowWidth = size.Width;
            Services.Settings.WindowHeight = size.Height;
            Services.Settings.WindowMaximized = false;
        }
        Services.Settings.Save();
    }

    public void AddRootPage(string key, Func<FrameworkElement> factory) => rootFactories[key] = factory;

    public async Task NavigateRootAsync(string key)
    {
        Shell.Select(key);
        await Nav.ShowRootAsync(key, rootFactories[key]);
    }

    public Task GoBackAsync() => Nav.PopAsync();

    public bool StepBack()
    {
        switch (route.Next(SheetOpen, Nav.CanGoBack))
        {
            case Tsuzuki.Presentation.BackStep.CloseSheet:
                _ = CloseSheetAsync();
                return true;
            case Tsuzuki.Presentation.BackStep.CloseTitle:
                _ = GoBackAsync();
                return true;
            case Tsuzuki.Presentation.BackStep.PreviousPage:
                _ = NavigateRootAsync(route.Previous!);
                return true;
            default:
                return false;
        }
    }


    private void OnRootPointerPressed(object sender, PointerRoutedEventArgs e)
    {
        if (e.GetCurrentPoint(Root).Properties.PointerUpdateKind != PointerUpdateKind.XButton1Pressed)
        {
            return;
        }
        // The reader closes itself on this press, and can already be gone from its layer when the press arrives here.
        if (Ui.ReaderOpen || Controls.ItemsTree.FindAncestor<Reader.ReaderPage>(e.OriginalSource as DependencyObject) is not null)
        {
            return;
        }
        e.Handled = true;
        if (palette is { IsOpen: true })
        {
            palette.Close(restore: true);
            return;
        }
        StepBack();
    }

    public event EventHandler<string>? SearchChanged;

    public void ClearSearch() => Shell.ClearSearch();

    public string SearchText => Shell.SearchText;

    private void OffsetPagesForInfoBars()
    {
        if (InfoBarHost.Visibility == Visibility.Collapsed)
        {
            return;
        }
        PageHost.Margin = new Thickness(0, InfoBarHost.Children.Count == 0 ? 0 : InfoBarHost.ActualHeight + InfoBarHost.Margin.Top + 8, 0, 0);
    }

    private void ApplyOverlays(double windowWidth)
    {
        var narrow = Tsuzuki.Presentation.WindowClass.Classify(windowWidth) == Tsuzuki.Presentation.WidthClass.Narrow;
        SheetCard.Margin = narrow ? new Thickness(Tz.Space.Large) : new Thickness(Tz.Space.Block);
        var pad = Tz.Space.Page(Shell.ContentClass);
        InfoBarHost.Margin = new Thickness(pad, Tz.Size.TitleBar, pad, 0);
    }

    public void SetSyncState(SyncChipState state, string description, string status)
    {
        sync = (state, status);
        Shell.Pane.SetStatus(state, status, description);
    }

    public void SetTheme(ElementTheme theme)
    {
        Root.RequestedTheme = theme;
        SetCaptionContrast(theme == ElementTheme.Dark || (theme == ElementTheme.Default && Application.Current.RequestedTheme == ApplicationTheme.Dark));
    }

    internal void SetCaptionContrast(bool dark)
    {
        AppWindow.TitleBar.ButtonForegroundColor = dark ? Colors.White : Colors.Black;
        AppWindow.TitleBar.ButtonInactiveForegroundColor = dark ? Colors.LightGray : Colors.DimGray;
        AppWindow.TitleBar.ButtonHoverBackgroundColor = dark ? Windows.UI.Color.FromArgb(24, 255, 255, 255) : Windows.UI.Color.FromArgb(18, 0, 0, 0);
    }

    public void EnterReaderTitleBar(UIElement dragArea)
    {
        AppTitleBar.Visibility = Visibility.Collapsed;
        SetTitleBar(dragArea);
    }

    // Leaves the right end of the drag area free for a button a page shows there.
    public void ReserveTitleBar(double right) => AppTitleBar.Margin = new Thickness(0, 0, right, 0);

    public void RestoreTitleBar()
    {
        AppTitleBar.Visibility = Visibility.Visible;
        SetTitleBar(AppTitleBar);
        SetCaptionContrast(Root.ActualTheme == ElementTheme.Dark);
    }

    public void BringToFront()
    {
        AppWindow.Show();
        if (AppWindow.Presenter is OverlappedPresenter presenter && presenter.State == OverlappedPresenterState.Minimized)
        {
            presenter.Restore();
        }
        Activate();
    }

    public bool PaletteOpen => palette is { IsOpen: true };

    public bool SheetOpen => SheetHost.Visibility == Visibility.Visible;

    public void ShowSheet(FrameworkElement content)
    {
        SheetCard.Child = new ScrollViewer { Content = content, HorizontalScrollBarVisibility = ScrollBarVisibility.Disabled, IsTabStop = false };
        SheetHost.Visibility = Visibility.Visible;
        SheetScrim.Tapped -= OnScrimTapped;
        SheetScrim.Tapped += OnScrimTapped;
        AttachSheetDrag();
        var card = Motion.VisualOf(SheetCard);
        var scrim = Motion.VisualOf(SheetScrim);
        var c = card.Compositor;
        AppTitleBar.Opacity = 0.25;
        Motion.VisualOf(AppTitleBar).StartAnimation("Opacity", Motion.Scalar(c, 1f, 0.25f, Motion.Medium1, Curve.StandardDecelerate));
        SheetCard.UpdateLayout();
        card.Properties.InsertVector3("Translation", System.Numerics.Vector3.Zero);
        scrim.StartAnimation("Opacity", Motion.Scalar(c, 0, 1, Motion.Medium1, Curve.StandardDecelerate));
        card.StartAnimation("Opacity", Motion.Scalar(c, 0, 1, Motion.Medium1, Curve.StandardDecelerate));
        if (!Motion.Reduced)
        {
            card.StartAnimation("Translation", Motion.Vector3(c, new System.Numerics.Vector3(0, 24, 0), System.Numerics.Vector3.Zero, Motion.Medium1, Curve.EmphasizedDecelerate));
        }
        SheetCard.KeyDown -= OnSheetKey;
        SheetCard.KeyDown += OnSheetKey;
        content.Loaded += (_, _) => content.Focus(FocusState.Programmatic);
    }

    private bool sheetDragging;
    private double sheetDragStartY;
    private double sheetCurrentOffset;
    private long sheetLastTimeMs;
    private double sheetVelocityY;

    private void AttachSheetDrag()
    {
        SheetCard.PointerPressed -= OnSheetPointerPressed;
        SheetCard.PointerPressed += OnSheetPointerPressed;
        SheetCard.PointerMoved -= OnSheetPointerMoved;
        SheetCard.PointerMoved += OnSheetPointerMoved;
        SheetCard.PointerReleased -= OnSheetPointerReleased;
        SheetCard.PointerReleased += OnSheetPointerReleased;
        SheetCard.PointerCanceled -= OnSheetPointerReleased;
        SheetCard.PointerCanceled += OnSheetPointerReleased;
    }

    private void OnSheetPointerPressed(object sender, PointerRoutedEventArgs e)
    {
        if (Motion.Reduced) return;
        var p = e.GetCurrentPoint(SheetCard);
        if (p.Position.Y <= 64)
        {
            sheetDragging = true;
            sheetDragStartY = e.GetCurrentPoint(SheetHost).Position.Y;
            sheetCurrentOffset = 0;
            sheetVelocityY = 0;
            sheetLastTimeMs = Environment.TickCount64;
            SheetCard.CapturePointer(e.Pointer);
            e.Handled = true;
        }
    }

    private void OnSheetPointerMoved(object sender, PointerRoutedEventArgs e)
    {
        if (!sheetDragging) return;
        var currentY = e.GetCurrentPoint(SheetHost).Position.Y;
        var delta = currentY - sheetDragStartY;
        var now = Environment.TickCount64;
        var dt = Math.Max(1, now - sheetLastTimeMs);
        sheetVelocityY = (delta - sheetCurrentOffset) / (dt / 1000.0);
        sheetLastTimeMs = now;
        sheetCurrentOffset = Math.Max(0, delta);

        var card = Motion.VisualOf(SheetCard);
        card.Properties.InsertVector3("Translation", new System.Numerics.Vector3(0, (float)sheetCurrentOffset, 0));
        var cardHeight = Math.Max(100.0, SheetCard.ActualHeight);
        var progress = Math.Clamp(sheetCurrentOffset / cardHeight, 0.0, 1.0);
        var scrim = Motion.VisualOf(SheetScrim);
        scrim.Opacity = (float)(1.0 - progress * 0.75);
        e.Handled = true;
    }

    private void OnSheetPointerReleased(object sender, PointerRoutedEventArgs e)
    {
        if (!sheetDragging) return;
        sheetDragging = false;
        SheetCard.ReleasePointerCapture(e.Pointer);
        e.Handled = true;

        var cardHeight = Math.Max(100.0, SheetCard.ActualHeight);
        var projected = sheetCurrentOffset + sheetVelocityY * 0.16;
        var flingThreshold = 800.0;
        var shouldDismiss = (sheetVelocityY > flingThreshold && sheetCurrentOffset >= cardHeight * 0.45) ||
                            (projected > cardHeight * 0.5);

        if (shouldDismiss)
        {
            _ = CloseSheetAsync((float)sheetCurrentOffset);
        }
        else
        {
            var card = Motion.VisualOf(SheetCard);
            Motion.Spring(SheetCard, "Translation", System.Numerics.Vector3.Zero, damping: 0.78f, periodMs: 55);
            var scrim = Motion.VisualOf(SheetScrim);
            Motion.SpringScalar(SheetScrim, "Opacity", 1f, damping: 0.78f, periodMs: 55);
        }
    }

    private void OnScrimTapped(object sender, TappedRoutedEventArgs e) => _ = CloseSheetAsync();

    private void OnSheetKey(object sender, KeyRoutedEventArgs e)
    {
        if (e.Key == VirtualKey.Escape)
        {
            e.Handled = true;
            _ = CloseSheetAsync();
        }
    }

    public async Task CloseSheetAsync(float fromY = 0)
    {
        if (!SheetOpen)
        {
            return;
        }
        var card = Motion.VisualOf(SheetCard);
        var scrim = Motion.VisualOf(SheetScrim);
        var c = card.Compositor;
        var exit = Motion.Reduced ? Motion.Short2 : Motion.Medium0;
        await Motion.Run(c, _ =>
        {
            scrim.StartAnimation("Opacity", Motion.Scalar(c, (float)SheetScrim.Opacity, 0, exit, Curve.StandardAccelerate));
            card.StartAnimation("Opacity", Motion.Scalar(c, 1, 0, exit, Curve.StandardAccelerate));
            Motion.VisualOf(AppTitleBar).StartAnimation("Opacity", Motion.Scalar(c, 0.25f, 1f, exit, Curve.StandardAccelerate));
            if (!Motion.Reduced)
            {
                card.StartAnimation("Translation", Motion.Vector3(c, new System.Numerics.Vector3(0, fromY, 0), new System.Numerics.Vector3(0, fromY + 16, 0), exit, Curve.StandardAccelerate));
            }
        });
        SheetHost.Visibility = Visibility.Collapsed;
        card.Properties.InsertVector3("Translation", System.Numerics.Vector3.Zero);
        AppTitleBar.Opacity = 1;
        SheetCard.Child = null;
        SheetClosed?.Invoke(this, EventArgs.Empty);
    }

    public event EventHandler? SheetClosed;
}

public enum SyncChipState
{
    Starting,
    Synced,
    Unpaired,
    Off,
    Error,
}
