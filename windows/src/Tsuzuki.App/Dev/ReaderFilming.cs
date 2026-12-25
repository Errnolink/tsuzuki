using System.Diagnostics;
using System.Globalization;
using System.Runtime.InteropServices.WindowsRuntime;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Tsuzuki.App.Controls;
using Tsuzuki.App.Navigation;
using Tsuzuki.App.Reader;
using Tsuzuki.Presentation;
using Windows.Foundation;
using Windows.Graphics.Imaging;

namespace Tsuzuki.App.Dev;

public static partial class RenderRun
{
    private sealed record FilmFrame(double At, double TitleX, int Width, int Height, byte[] Pixels);

    private static async Task FilmReaderAsync(MainWindow window, IntPtr hwnd, string output)
    {
        Resize(window, hwnd, 1280, 720);
        foreach (var (from, mode) in new[] { ("details", ReaderMode.Single), ("details", ReaderMode.Double), ("details", ReaderMode.Webtoon), ("home", ReaderMode.Single) })
        {
            await PrepareAsync(window, from);
            var cover = VisibleCover(window);
            var heading = Heading(window);
            var place = Place(heading, window);
            var landing = Place(cover, window);
            Services.Settings.ReaderMode = mode;
            Services.Settings.ReaderModeChosen = true;
            var manga = await FirstTitleAsync();
            var chapters = await Services.Engine!.Library.GetChaptersAsync(manga);
            var chapter = chapters.OrderBy(c => c.ChapterNumber).First().ChapterId;
            var opening = await FilmAsync(window, hwnd, heading, AppNav.OpenReaderAsync(manga, chapter, 3, cover));
            ReaderPage.RequireLayout(mode);
            await Task.Delay(2500);
            var closing = await FilmAsync(window, hwnd, heading, ReaderPage.CloseCurrentAsync(animate: true));
            await ReportAsync(output, $"open-{from}-{mode}", opening, place, landing, hwnd);
            await ReportAsync(output, $"close-{from}-{mode}", closing, place, landing, hwnd);
            await CloseAsync(window);
        }

        await PrepareAsync(window, "details");
        var title = await FirstTitleAsync();
        var first = (await Services.Engine!.Library.GetChaptersAsync(title)).OrderBy(c => c.ChapterNumber).First().ChapterId;
        var early = AppNav.OpenReaderAsync(title, first, 3, VisibleCover(window));
        await Task.Delay(90);
        await ReaderPage.CloseCurrentAsync(animate: true);
        await early;
        await Task.Delay(300);
        Note($"FILM close during open: reader gone={window.ReaderLayer.Visibility == Visibility.Collapsed} layers={window.ReaderLayer.Children.Count}", hwnd);
        await CloseAsync(window);
    }

    private static async Task PrepareAsync(MainWindow window, string from)
    {
        await window.NavigateRootAsync(from == "home" ? "home" : "library");
        if (from == "details")
        {
            await AppNav.OpenDetailsAsync(await FirstTitleAsync(), null);
        }
        await SettleAsync(window);
    }

    private static FrameworkElement VisibleCover(MainWindow window) =>
        Descendants<CoverImage>(window.Nav.Top!).First(c => c is { HasSource: true, ActualWidth: > 80 });

    private static TextBlock Heading(MainWindow window) =>
        Descendants<TextBlock>(window.Nav.Top!).Where(t => t is { ActualWidth: > 0, Text.Length: > 0 }).OrderByDescending(t => t.FontSize).First();

    private static Rect Place(FrameworkElement element, MainWindow window) =>
        element.TransformToVisual(window.ContentRoot).TransformBounds(new Rect(0, 0, element.ActualWidth, element.ActualHeight));

    private static async Task<List<FilmFrame>> FilmAsync(MainWindow window, IntPtr hwnd, TextBlock heading, Task motion)
    {
        var frames = new List<FilmFrame>();
        var clock = Stopwatch.StartNew();
        var last = double.MaxValue;
        while (clock.ElapsedMilliseconds < Math.Min(3000, last + 200))
        {
            var (width, height, pixels) = Grab(hwnd);
            frames.Add(new FilmFrame(clock.Elapsed.TotalMilliseconds, Place(heading, window).X, width, height, pixels));
            await Task.Delay(4);
            if (motion.IsCompleted && last == double.MaxValue)
            {
                last = clock.Elapsed.TotalMilliseconds;
            }
        }
        await motion;
        return frames;
    }

    private static async Task ReportAsync(string output, string name, List<FilmFrame> frames, Rect heading, Rect landing, IntPtr hwnd)
    {
        var folder = Directory.CreateDirectory(Path.Combine(output, name));
        foreach (var old in folder.EnumerateFiles("*.png"))
        {
            old.Delete();
        }
        var drift = frames.Max(f => Math.Abs(f.TitleX - heading.X));
        var black = frames.Max(f => BlackShare(f, landing));
        Note(string.Create(CultureInfo.InvariantCulture, $"FILM {name} frames={frames.Count} heading-moved={drift:F1} most-black-on-cover={black:P0}"), hwnd);
        for (var i = 0; i < frames.Count; i++)
        {
            var f = frames[i];
            await SaveAsync(Path.Combine(folder.FullName, string.Create(CultureInfo.InvariantCulture, $"{i:D2}-{f.At:F0}ms.png")), f.Width, f.Height, f.Pixels);
        }
    }

    private static double BlackShare(FilmFrame frame, Rect area)
    {
        var scale = App.MainWindow.Content.XamlRoot.RasterizationScale;
        int black = 0, all = 0;
        for (var y = (int)(area.Top * scale); y < Math.Min(frame.Height, (int)(area.Bottom * scale)); y += 2)
        {
            for (var x = (int)(area.Left * scale); x < Math.Min(frame.Width, (int)(area.Right * scale)); x += 2)
            {
                var at = (y * frame.Width + x) * 4;
                all++;
                if (frame.Pixels[at] + frame.Pixels[at + 1] + frame.Pixels[at + 2] < 12)
                {
                    black++;
                }
            }
        }
        return all == 0 ? 0 : (double)black / all;
    }

    private static async Task ProbeEdgesAsync(IntPtr hwnd)
    {
        var path = Path.Combine(Path.GetTempPath(), "tsuzuki-edge-probe.jpg");
        foreach (var (width, height) in new[] { (800, 1131), (1115, 1600), (1351, 1920), (1441, 2048), (2133, 3000) })
        {
            var white = new byte[width * height * 4];
            Array.Fill(white, (byte)255);
            using (var file = File.Create(path))
            {
                var encoder = await BitmapEncoder.CreateAsync(BitmapEncoder.JpegEncoderId, file.AsRandomAccessStream());
                encoder.SetPixelData(BitmapPixelFormat.Bgra8, BitmapAlphaMode.Ignore, (uint)width, (uint)height, 96, 96, white);
                await encoder.FlushAsync();
            }
            foreach (var target in new[] { 401, 533, 641, 747, 799, 1013, 1279 })
            {
                var (bitmaps, _, _) = await PageDecoder.DecodeBitmapsAsync(path, target, int.MaxValue, CancellationToken.None);
                var bitmap = bitmaps[0];
                var pixels = new byte[bitmap.PixelWidth * bitmap.PixelHeight * 4];
                bitmap.CopyToBuffer(pixels.AsBuffer());
                var darkest = pixels.Min();
                Note($"EDGES {width}x{height} to {bitmap.PixelWidth}x{bitmap.PixelHeight} darkest={darkest}", hwnd);
                bitmap.Dispose();
            }
        }
        File.Delete(path);
    }

    private static async Task ProbeSeamAsync(MainWindow window, IntPtr hwnd, string output)
    {
        await ProbeEdgesAsync(hwnd);
        Resize(window, hwnd, 1280, 720);
        await ShowAsync(window, "reader-double");
        await Task.Delay(1500);
        var worst = 255;
        foreach (var (width, height) in new[] { (1280d, 720d), (1283, 721), (1291, 733), (1307, 747), (1333, 759), (1366, 768), (1411, 803), (1455, 827), (1501, 853) })
        {
            Resize(window, hwnd, width, height);
            foreach (var controls in new[] { true, false })
            {
                ReaderPage.ShowControls(controls);
                foreach (var zoom in new[] { 1f, 1.37f, 2.11f })
                {
                    Descendants<ScrollView>(window.ReaderLayer).First(s => s.Name == "PagedScroll").ZoomTo(zoom, null, new ScrollingZoomOptions(ScrollingAnimationMode.Disabled));
                    await Task.Delay(500);
                    var pages = Descendants<Image>(window.ReaderLayer).Where(i => i.Name is "PageLeft" or "PageRight").OrderBy(i => i.Name).ToList();
                    var seam = Place(pages[1], window).Left * window.ContentRoot.XamlRoot.RasterizationScale;
                    var (w, h, pixels) = Grab(hwnd);
                    var darkest = 255;
                    for (var x = (int)seam - 5; x <= (int)seam + 5; x++)
                    {
                        var at = (h / 2 * w + Math.Clamp(x, 0, w - 1)) * 4;
                        darkest = Math.Min(darkest, Math.Min(pixels[at], Math.Min(pixels[at + 1], pixels[at + 2])));
                    }
                    worst = Math.Min(worst, darkest);
                    Note(string.Create(CultureInfo.InvariantCulture, $"SEAM {width}x{height} controls={controls} zoom={zoom} darkest={darkest}"), hwnd);
                    if (width == 1291)
                    {
                        await SaveAsync(Path.Combine(output, string.Create(CultureInfo.InvariantCulture, $"seam-{controls}-{zoom}.png")), w, h, pixels);
                    }
                }
            }
        }
        Note($"SEAM worst={worst} (white pages, 255 is no line at all)", hwnd);
        await CloseAsync(window);
    }
}
