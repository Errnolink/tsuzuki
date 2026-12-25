using System.Globalization;
using System.Runtime.InteropServices;
using System.Runtime.InteropServices.WindowsRuntime;
using Microsoft.UI.Windowing;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Tsuzuki.App.Design;
using Tsuzuki.App.Controls;
using Tsuzuki.App.Navigation;
using Tsuzuki.App.Reader;
using Windows.Foundation;
using Windows.Graphics;
using Windows.Graphics.Imaging;

namespace Tsuzuki.App.Dev;

public static partial class RenderRun
{
    private const int GwlExStyle = -20;
    private const long NoActivate = 0x08000000;
    private const long ToolWindow = 0x00000080;

    private static readonly (string Name, double Width, double Height)[] Sizes =
    [
        ("640x520", 640, 520),
        ("1280x720", 1280, 720),
        ("1920x1080", 1920, 1080),
        ("1725x1125", 1725, 1125),
        ("640x520", 640, 520),
    ];

    private static readonly string[] Screens =
    [
        "home", "library", "library-titles", "library-list", "updates", "history", "browse", "extensions", "search", "downloads", "pairing", "pairing-empty", "settings", "settings-middle", "settings-bottom", "sidebar", "details", "reader-single", "reader-double", "reader-strip",
    ];

    private static readonly List<string> Report = [];
    private static bool tookFocus;

    [LibraryImport("user32.dll", EntryPoint = "GetWindowLongPtrW")]
    private static partial IntPtr GetWindowLong(IntPtr hwnd, int index);

    [LibraryImport("user32.dll", EntryPoint = "SetWindowLongPtrW")]
    private static partial IntPtr SetWindowLong(IntPtr hwnd, int index, IntPtr value);

    [LibraryImport("user32.dll")]
    private static partial IntPtr GetForegroundWindow();

    [LibraryImport("user32.dll")]
    private static partial uint GetDpiForWindow(IntPtr hwnd);

    [LibraryImport("user32.dll")]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static partial bool PrintWindow(IntPtr hwnd, IntPtr dc, uint flags);

    [LibraryImport("gdi32.dll")]
    private static partial IntPtr CreateCompatibleDC(IntPtr dc);

    [LibraryImport("gdi32.dll")]
    private static partial IntPtr CreateDIBSection(IntPtr dc, in BitmapHeader header, uint usage, out IntPtr bits, IntPtr section, uint offset);

    [LibraryImport("gdi32.dll")]
    private static partial IntPtr SelectObject(IntPtr dc, IntPtr item);

    [LibraryImport("gdi32.dll")]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static partial bool DeleteObject(IntPtr item);

    [LibraryImport("gdi32.dll")]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static partial bool DeleteDC(IntPtr dc);

    [StructLayout(LayoutKind.Sequential)]
    private struct BitmapHeader
    {
        public int Size;
        public int Width;
        public int Height;
        public short Planes;
        public short Bits;
        public int Compression;
        public int ImageSize;
        public int XPerMeter;
        public int YPerMeter;
        public int Used;
        public int Important;
        public int Mask;
    }

    private static IntPtr Handle(Window window) => WinRT.Interop.WindowNative.GetWindowHandle(window);

    public static void ShowOffScreen(MainWindow window)
    {
        var hwnd = Handle(window);
        SetWindowLong(hwnd, GwlExStyle, new IntPtr(GetWindowLong(hwnd, GwlExStyle).ToInt64() | NoActivate | ToolWindow));
        window.AppWindow.Move(new PointInt32(-20000, -20000));
        window.AppWindow.Show(false);
    }

    public static async Task RunAsync(MainWindow window, string output, string[] only)
    {
        Directory.CreateDirectory(output);
        var hwnd = Handle(window);
        var theme = Services.Settings.Theme.ToString().ToLowerInvariant();
        foreach (var (name, width, height) in Sizes)
        {
            if (only.Length > 0 && !only.Contains(name) && only.Any(o => char.IsDigit(o[0])))
            {
                continue;
            }
            Resize(window, hwnd, width, height);
            await Task.Delay(500);
            // ResizeClient excludes the extended title bar on some Windows builds.
            var actual = Frame(window);
            if (Math.Abs(actual.Height - height) > 1 || Math.Abs(actual.Width - width) > 1)
            {
                Resize(window, hwnd, 2 * width - actual.Width, 2 * height - actual.Height);
                await Task.Delay(500);
            }
            foreach (var screen in Screens.Concat(only.Where(s => s is "home-new" or "search-empty")))
            {
                if (only.Length > 0 && !only.Contains(screen) && only.Any(o => !char.IsDigit(o[0])))
                {
                    continue;
                }
                try
                {
                    await ShowAsync(window, screen);
                    await SettleAsync(window);
                    Note($"SHOT screen={screen} theme={theme} size={name} {Measure(window)}", hwnd);
                    await CaptureAsync(hwnd, Path.Combine(output, $"{screen}-{theme}-{name}.png"));
                    if (screen.StartsWith("reader-", StringComparison.Ordinal))
                    {
                        await ReaderPage.CapturePreviewAsync();
                        await CaptureAsync(hwnd, Path.Combine(output, $"{screen}-preview-{theme}-{name}.png"));
                        ReaderPage.ShowControls(false);
                        await Task.Delay(600);
                        Note($"CLOSED screen={screen} size={name} {ReaderPage.PlaceNow}", hwnd);
                        await CaptureAsync(hwnd, Path.Combine(output, $"{screen}-closed-{theme}-{name}.png"));
                    }
                }
                catch (Exception e)
                {
                    Note($"FAIL screen={screen} theme={theme} size={name} {e.GetType().Name}: {e.Message}", hwnd);
                }
                await CloseAsync(window);
            }
        }
        if (only.Contains("checks"))
        {
            await CheckAsync(window, hwnd, output, theme);
        }
        if (only.Contains("film"))
        {
            await FilmReaderAsync(window, hwnd, output);
        }
        if (only.Contains("seam"))
        {
            await ProbeSeamAsync(window, hwnd, output);
        }
        if (only.Contains("popups"))
        {
            await PopupsAsync(window, hwnd, output, theme);
        }
        if (only.Contains("rows"))
        {
            await SettingsRowsAsync(window, hwnd);
        }
        if (only.Contains("layout"))
        {
            await LayoutAsync(window, hwnd, output, theme);
        }
        Note($"DONE theme={theme} took_focus={tookFocus} dpi={GetDpiForWindow(hwnd)} data={Services.Engine?.Paths.Root}", hwnd);
        await File.WriteAllLinesAsync(Path.Combine(output, $"measure-{theme}.txt"), Report);
        await AppHost.QuitAsync();
    }

    private static async Task SettingsRowsAsync(MainWindow window, IntPtr hwnd)
    {
        foreach (var (name, width, height) in Sizes)
        {
            Resize(window, hwnd, width, height);
            await window.NavigateRootAsync("settings");
            await SettleAsync(window);
            var page = (Pages.SettingsPage)window.Nav.Top!;
            var last = double.NegativeInfinity;
            foreach (var row in Descendants<SettingsCard>(page).Where(r => r.ActualHeight > 0))
            {
                var edge = row.TransformToVisual(page).TransformPoint(default);
                var stops = new List<string>();
                foreach (var control in Descendants<Control>(row).Where(c => c is ToggleSwitch or ComboBox or Slider or NumberBox or Microsoft.UI.Xaml.Controls.Primitives.ButtonBase && !HasControlParent(c, row)))
                {
                    var drawn = control is ToggleSwitch ? Descendants<FrameworkElement>(control).First(e => e.Name == "OuterBorder") : control;
                    var at = drawn.TransformToVisual(page).TransformPoint(default);
                    var label = Microsoft.UI.Xaml.Automation.Peers.FrameworkElementAutomationPeer.CreatePeerForElement(control).GetName();
                    stops.Add(string.Create(CultureInfo.InvariantCulture, $"{control.GetType().Name} \"{label}\" right={at.X + drawn.ActualWidth:F1} stop={control.IsTabStop} index={control.TabIndex}"));
                }
                var texts = Descendants<TextBlock>(row).Where(t => t.Text.Length > 0 && t.LineHeight > 0 && t.ActualHeight > 0 && !HasControlParent(t, row)).ToList();
                var lines = texts.Max(t => t.ActualHeight / t.LineHeight);
                Note(string.Create(CultureInfo.InvariantCulture, $"ROW size={name} top={edge.Y:F1} {(edge.Y < last ? "OUT-OF-ORDER " : string.Empty)}left={edge.X:F1} right={edge.X + row.ActualWidth:F1} height={row.ActualHeight:F1} lines={lines:F1} trimmed={texts.Count(t => t.IsTextTrimmed)} text={string.Join(" | ", texts.Select(t => t.Text.Replace('\n', ' ')))} :: {string.Join(", ", stops)}"), hwnd);
                last = edge.Y;
            }
        }
    }

    private static bool HasControlParent(DependencyObject node, DependencyObject root)
    {
        for (var parent = VisualTreeHelper.GetParent(node); parent is not null && parent != root; parent = VisualTreeHelper.GetParent(parent))
        {
            if (parent is Control)
            {
                return true;
            }
        }
        return false;
    }

    private static void PressInSidebar(MainWindow window, string name)
    {
        if (Descendants<Button>(window.ContentRoot).FirstOrDefault(b => b.Visibility == Visibility.Visible && Microsoft.UI.Xaml.Automation.AutomationProperties.GetName(b) == name) is { } button)
        {
            new Microsoft.UI.Xaml.Automation.Peers.ButtonAutomationPeer(button).Invoke();
        }
    }

    private static async Task LayoutAsync(MainWindow window, IntPtr hwnd, string output, string theme)
    {
        // One run per process: the enlarged text stays on the cards that were measured.
        foreach (var textScale in new[] { 1, 2 })
        {
            foreach (var (name, width, height) in Sizes)
            {
                await CloseAsync(window);
                Resize(window, hwnd, width, height);
                await window.NavigateRootAsync("home");
                await SettleAsync(window);
                var cards = Descendants<Next.HomeContinueCard>(window.ContentRoot).Where(c => c.ActualWidth > 0).ToList();
                foreach (var card in cards)
                {
                    foreach (var text in new[] { card.Parts.Title, card.Parts.Chapter })
                    {
                        text.FontSize = Tz.Style.Type.Caption * textScale;
                        text.LineHeight = Tz.Style.Type.CaptionLine * textScale;
                    }
                }
                await Task.Delay(600);
                var bad = 0;
                foreach (var card in cards)
                {
                    var (shape, footer, _, chapter) = card.Parts;
                    var bottom = chapter.TransformToVisual(shape).TransformPoint(new Windows.Foundation.Point(0, chapter.ActualHeight)).Y;
                    var equal = Math.Abs(card.CoverElement.ActualWidth - footer.ActualWidth) < 0.5 && Math.Abs(shape.ActualWidth - footer.ActualWidth) < 0.5;
                    if (!equal || chapter.IsTextTrimmed || bottom > shape.ActualHeight + 0.5)
                    {
                        bad++;
                    }
                }
                Note(string.Create(CultureInfo.InvariantCulture, $"LAYOUT cards={cards.Count} bad={bad} text={textScale * 100}% size={name} widths={string.Join('/', cards.Select(c => Math.Round(c.ActualWidth, 1)).Distinct())} heights={string.Join('/', cards.Select(c => Math.Round(c.ActualHeight, 1)).Distinct())}"), hwnd);
                await CaptureAsync(hwnd, Path.Combine(output, $"cards-{textScale * 100}-{theme}-{name}.png"));
                await window.NavigateRootAsync("library");
                await SettleAsync(window);
                if (window.Nav.Root("library") is Next.LibraryPage library)
                {
                    var at = library.Tools.TransformToVisual(window.ContentRoot).TransformPoint(default);
                    Note(string.Create(CultureInfo.InvariantCulture, $"LAYOUT library tools top={at.Y:F1} right={at.X + library.Tools.ActualWidth:F1} caption_height={window.AppWindow.TitleBar.Height * 96.0 / GetDpiForWindow(hwnd):F1} size={name}"), hwnd);
                }
                await ShowAsync(window, "reader-double");
                await SettleAsync(window);
                var readerTop = Descendants<Grid>(window.ContentRoot).FirstOrDefault(g => g.Name == "ReaderTop");
                if (readerTop is not null)
                {
                    var top = readerTop.TransformToVisual(window.ContentRoot).TransformPoint(default).Y;
                    var topCenter = top + readerTop.ActualHeight / 2;
                    var captionCenter = window.AppWindow.TitleBar.Height * 96.0 / GetDpiForWindow(hwnd) / 2;
                    var page = Descendants<Image>(window.ContentRoot).FirstOrDefault(i => i.Name == "PageLeft");
                    var pageTop = page?.TransformToVisual(window.ContentRoot).TransformPoint(default).Y ?? double.NaN;
                    var gap = pageTop - (top + readerTop.ActualHeight);
                    Note(string.Create(CultureInfo.InvariantCulture, $"LAYOUT reader chrome center={topCenter:F1} caption={captionCenter:F1} delta={topCenter - captionCenter:F1} page-gap={gap:F1} expected>={Design.Tz.Space.Small:F1} size={name}"), hwnd);
                }
            }
            }
        }

    private static IEnumerable<T> Descendants<T>(DependencyObject root) where T : DependencyObject
    {
        for (var i = 0; i < VisualTreeHelper.GetChildrenCount(root); i++)
        {
            var child = VisualTreeHelper.GetChild(root, i);
            if (child is T found)
            {
                yield return found;
            }
            foreach (var nested in Descendants<T>(child))
            {
                yield return nested;
            }
        }
    }

    private static async Task CheckAsync(MainWindow window, IntPtr hwnd, string output, string theme)
    {
        Resize(window, hwnd, 1280, 720);
        string Where() => $"{window.Nav.CurrentRoot}{(window.Nav.CanGoBack ? "+" + window.Nav.Top!.GetType().Name : string.Empty)}{(window.SheetOpen ? "+sheet" : string.Empty)}";
        await window.NavigateRootAsync("home");
        await SettleAsync(window);
        foreach (var shelf in Descendants<Next.HomeShelf>(window.ContentRoot))
        {
            var p = shelf.ProbePaging();
            Note(string.Create(CultureInfo.InvariantCulture, $"CHECK shelf paging start={p.Start:F1} forward={p.Forward:F1} back={p.Back:F1} end-forward={p.EndForward:F1} end-back={p.EndBack:F1}"), hwnd);
        }
        await window.NavigateRootAsync("library");
        await AppNav.OpenDetailsAsync(await FirstTitleAsync(), null);
        Pages.Onboarding.Show();
        await Task.Delay(800);
        var trail = new List<string> { Where() };
        while (trail.Count < 6 && window.StepBack())
        {
            await Task.Delay(900);
            trail.Add(Where());
        }
        Note("CHECK escape " + string.Join(" > ", trail), hwnd);

        await ShowAsync(window, "reader-strip");
        await Task.Delay(1500);
        var opened = Reader.ReaderPage.PageNow;
        Reader.ReaderPage.ZoomStripBy(4);
        await Task.Delay(1200);
        var zoomed = Reader.ReaderPage.StripZoomNow;
        var zoomedPage = Reader.ReaderPage.PageNow;
        await CaptureAsync(hwnd, Path.Combine(output, $"strip-zoomed-{theme}.png"));
        await Reader.ReaderPage.CloseCurrentAsync();
        await ShowAsync(window, "reader-strip");
        await Task.Delay(1500);
        Note(string.Create(CultureInfo.InvariantCulture, $"CHECK strip zoom={zoomed:F2} after reopening={Reader.ReaderPage.StripZoomNow:F2}; page opened={opened} zoomed={zoomedPage} reopened={Reader.ReaderPage.PageNow} (asked for 4)"), hwnd);
        await CaptureAsync(hwnd, Path.Combine(output, $"strip-reopened-{theme}.png"));
        await Reader.ReaderPage.CloseCurrentAsync();

        foreach (var screen in new[] { "reader-single", "reader-double", "reader-strip" })
        {
            await ShowAsync(window, screen);
            await Task.Delay(1500);
            var before = Reader.ReaderPage.PlaceNow;
            Reader.ReaderPage.ShowControls(false);
            await Task.Delay(900);
            var hidden = Reader.ReaderPage.PlaceNow;
            await CaptureAsync(hwnd, Path.Combine(output, $"{screen}-controls-closed-{theme}.png"));
            Reader.ReaderPage.ShowControls(true);
            Reader.ReaderPage.ShowControls(false);
            Reader.ReaderPage.ShowControls(true);
            await Task.Delay(900);
            Note($"CHECK {screen} controls open {before} | closed {hidden} | toggled fast {Reader.ReaderPage.PlaceNow}", hwnd);
            await CaptureAsync(hwnd, Path.Combine(output, $"{screen}-controls-open-{theme}.png"));
            await Reader.ReaderPage.CloseCurrentAsync();
        }

        await window.NavigateRootAsync("library");
        await window.Nav.PushAsync(new Pages.GlobalSearchPage("the", [Services.Engine!.Sources.Get(SampleSource.SourceId)!, new DownSource()]));
        await SettleAsync(window);
        await CaptureAsync(hwnd, Path.Combine(output, $"search-{theme}.png"));
    }

    private static void Note(string line, IntPtr hwnd)
    {
        tookFocus |= GetForegroundWindow() == hwnd;
        Report.Add(line);
    }

    private static void Resize(MainWindow window, IntPtr hwnd, double width, double height)
    {
        var scale = GetDpiForWindow(hwnd) / 96.0;
        if (window.AppWindow.Presenter is OverlappedPresenter presenter)
        {
            presenter.IsResizable = false;
        }
        window.AppWindow.ResizeClient(new SizeInt32((int)Math.Round(width * scale), (int)Math.Round(height * scale)));
    }

    private static async Task ShowAsync(MainWindow window, string screen)
    {
        switch (screen)
        {
            case "home-new":
                await window.NavigateRootAsync("home");
                await SettleAsync(window);
                var home = (Next.HomePage)window.Nav.Top!;
                var scroll = (ScrollViewer)home.Content;
                var shelf = Descendants<Next.HomeShelf>(home).First(s => AutomationProperties.GetName(s.Row) == "New chapters");
                var offset = shelf.TransformToVisual(scroll).TransformPoint(default).Y + scroll.VerticalOffset;
                scroll.ChangeView(null, offset - Design.Tz.Space.PageTop, null, true);
                break;
            case "search-empty":
                await window.NavigateRootAsync("library");
                Descendants<AutoSuggestBox>(window.Shell.Pane).First().Text = "Midnight Railway";
                window.RaiseSearchChanged("Midnight Railway");
                break;
            case "library" or "library-list" or "library-titles":
                await window.NavigateRootAsync("library");
                if (window.Nav.Root("library") is Next.LibraryPage library)
                {
                    library.SetView(screen == "library-list" ? "list" : "grid", screen == "library-titles");
                }
                break;
            case "details":
                await window.NavigateRootAsync("library");
                await AppNav.OpenDetailsAsync(await FirstTitleAsync(), null);
                break;
            case "reader-single" or "reader-double" or "reader-strip":
                var requested = screen switch { "reader-single" => ReaderMode.Single, "reader-double" => ReaderMode.Double, _ => ReaderMode.Webtoon };
                Services.Settings.ReaderMode = requested;
                Services.Settings.ReaderModeChosen = true;
                var manga = await FirstTitleAsync();
                var chapters = await Services.Engine!.Library.GetChaptersAsync(manga);
                await AppNav.OpenReaderAsync(manga, chapters.OrderBy(c => c.ChapterNumber).First().ChapterId, 3, null);
                ReaderPage.RequireLayout(requested);
                ReaderPage.ShowControls(true);
                break;
            case "settings" or "settings-middle" or "settings-bottom":
                await window.NavigateRootAsync("settings");
                await Task.Delay(300);
                var settings = (Pages.SettingsPage)window.Nav.Top!;
                var end = Descendants<ScrollView>(settings).First().ScrollableHeight;
                settings.ScrollOffset = screen switch { "settings-middle" => end / 2, "settings-bottom" => end, _ => 0 };
                break;
            case "sidebar":
                await window.NavigateRootAsync("browse");
                PressInSidebar(window, "Show sources");
                break;
            case "pairing" or "pairing-empty":
                await window.NavigateRootAsync("devices");
                await ((Pages.DevicesPage)window.Nav.Top!).ShowSampleAsync(paired: screen == "pairing");
                break;
            case "search":
                await window.NavigateRootAsync("browse");
                await AppNav.OpenSearchAsync("river");
                await Task.Delay(4000);
                break;
            default:
                await window.NavigateRootAsync(screen);
                break;
        }
    }

    private static async Task<long> FirstTitleAsync() => (await Services.Engine!.Library.GetLibraryAsync()).OrderBy(e => e.MangaId).First().MangaId;

    private static async Task CloseAsync(MainWindow window)
    {
        PressInSidebar(window, "Hide sources");
        await ReaderPage.CloseCurrentAsync();
        if (window.SheetOpen)
        {
            await window.CloseSheetAsync();
        }
        if (window.Nav.CanGoBack)
        {
            await window.GoBackAsync();
        }
        await Task.Delay(120);
    }

    private static UIElement Surface(MainWindow window) =>
        window.ReaderLayer.Visibility == Visibility.Visible ? window.ReaderLayer : window.Nav.Top ?? window.ContentRoot;

    private static async Task SettleAsync(MainWindow window)
    {
        await Task.Delay(900);
        for (var i = 0; i < 40; i++)
        {
            var waiting = false;
            Walk(Surface(window), window.ContentRoot, Frame(window), (node, area) => waiting |= node is CoverImage { HasSource: false, Url: not null } && area.Width * area.Height > 0);
            if (!waiting)
            {
                break;
            }
            await Task.Delay(100);
        }
        await Task.Delay(600);
    }

    private static Rect Frame(MainWindow window) => new(new Point(0, 0), new Size(window.ContentRoot.ActualSize.X, window.ContentRoot.ActualSize.Y));

    private static string Measure(MainWindow window)
    {
        var frame = Frame(window);
        var total = frame.Width * frame.Height;
        double covers = 0, rows = 0, page = 0, bars = 0;
        double first = frame.Height;
        int coverCount = 0, rowCount = 0;
        var reading = window.ReaderLayer.Visibility == Visibility.Visible;
        Walk(Surface(window), window.ContentRoot, frame, (node, area) =>
        {
            var size = area.Width * area.Height;
            switch (node)
            {
                case CoverImage cover when !reading:
                    covers += size;
                    if (size >= cover.ActualWidth * cover.ActualHeight / 2 && size > 0)
                    {
                        coverCount++;
                        first = Math.Min(first, area.Top);
                    }
                    break;
                case Image { Source: not null, ActualWidth: > 150 } when reading:
                    page += size;
                    break;
                case Grid { Name: "ReaderTop" or "ReaderBottom" }:
                    bars += size;
                    break;
                case SettingsCard or GridViewItem or Next.LibraryListRow or Next.ChapterTableRow:
                    if (size >= node.ActualWidth * node.ActualHeight / 2 && size > 0)
                    {
                        rowCount++;
                        rows += size;
                    }
                    break;
            }
        });
        return reading
            ? string.Create(CultureInfo.InvariantCulture, $"page={page / total:P1} bars={bars / total:P1} window={frame.Width:F0}x{frame.Height:F0}")
            : string.Create(CultureInfo.InvariantCulture, $"cover={covers / total:P1} covers={coverCount} first={first:F0} rows={rowCount} rowarea={rows / total:P1} window={frame.Width:F0}x{frame.Height:F0}");
    }

    private static void Walk(DependencyObject node, UIElement root, Rect clip, Action<FrameworkElement, Rect> visit)
    {
        if (node is UIElement { Visibility: Visibility.Collapsed })
        {
            return;
        }
        if (node is FrameworkElement { ActualWidth: > 0, ActualHeight: > 0 } element)
        {
            var area = element.TransformToVisual(root).TransformBounds(new Rect(0, 0, element.ActualWidth, element.ActualHeight));
            area.Intersect(clip);
            if (area.IsEmpty)
            {
                area = new Rect(0, 0, 0, 0);
            }
            visit(element, area);
            if (element is ScrollViewer or ScrollView)
            {
                clip = area;
            }
        }
        for (var i = 0; i < VisualTreeHelper.GetChildrenCount(node); i++)
        {
            Walk(VisualTreeHelper.GetChild(node, i), root, clip, visit);
        }
    }

    private static async Task CaptureAsync(IntPtr hwnd, string path)
    {
        var (width, height, pixels) = Grab(hwnd);
        await SaveAsync(path, width, height, pixels);
    }

    private static (int Width, int Height, byte[] Pixels) Grab(IntPtr hwnd)
    {
        var size = App.MainWindow.AppWindow.ClientSize;
        var header = new BitmapHeader { Size = 40, Width = size.Width, Height = -size.Height, Planes = 1, Bits = 32 };
        var dc = CreateCompatibleDC(IntPtr.Zero);
        var bitmap = CreateDIBSection(dc, header, 0, out var bits, IntPtr.Zero, 0);
        var previous = SelectObject(dc, bitmap);
        var pixels = new byte[size.Width * size.Height * 4];
        try
        {
            if (!PrintWindow(hwnd, dc, 3)) // PW_CLIENTONLY | PW_RENDERFULLCONTENT
            {
                throw new InvalidOperationException("PrintWindow failed");
            }
            Marshal.Copy(bits, pixels, 0, pixels.Length);
        }
        finally
        {
            SelectObject(dc, previous);
            DeleteObject(bitmap);
            DeleteDC(dc);
        }
        return (size.Width, size.Height, pixels);
    }

    private static async Task SaveAsync(string path, int width, int height, byte[] pixels)
    {
        using var file = File.Create(path);
        var encoder = await BitmapEncoder.CreateAsync(BitmapEncoder.PngEncoderId, file.AsRandomAccessStream());
        encoder.SetPixelData(BitmapPixelFormat.Bgra8, BitmapAlphaMode.Ignore, (uint)width, (uint)height, 96, 96, pixels);
        await encoder.FlushAsync();
    }
}
