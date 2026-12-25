using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Tsuzuki.App.Design;
using Tsuzuki.Core.Images;
using Tsuzuki.Core.Reader;
using Tsuzuki.Presentation;
using Windows.Foundation;

namespace Tsuzuki.App.Reader;

public sealed partial class ReaderPage
{
    private readonly StackPanel rail = new() { VerticalAlignment = VerticalAlignment.Center, Spacing = Tz.Space.Medium, Margin = new Thickness(Tz.Space.Medium), RequestedTheme = ElementTheme.Dark };
    private readonly Slider railSlider = new()
    {
        Orientation = Orientation.Vertical, IsDirectionReversed = true, Minimum = 0, Maximum = 1,
        StepFrequency = .00001, SmallChange = .01, LargeChange = .1, IsThumbToolTipEnabled = false,
        HorizontalAlignment = HorizontalAlignment.Center,
    };
    private readonly Canvas previewLayer = new() { IsHitTestVisible = false, Visibility = Visibility.Collapsed };
    private readonly Canvas previewArt = new();
    private readonly TextBlock previewLabel = new() { HorizontalAlignment = HorizontalAlignment.Center, Foreground = Theme.Brush("TzOnImage") };
    private readonly Border preview = new() { Padding = new Thickness(Tz.Space.Compact), CornerRadius = Tz.Radius("TzCardRadius"), Background = Theme.Brush("TzReaderChrome"), BorderBrush = Theme.Brush("TzOnImageStroke"), BorderThickness = new Thickness(Tz.Space.Hairline) };
    private readonly Dictionary<int, DecodedPage> previewImages = [];
    private CancellationTokenSource? previewLoad;
    private FrameworkElement? previewOwner;
    private long lastPreview;
    private long revealAt;
    private StripMap? stripMap, dragMap;
    private bool railSync, scrubbing;
    private StripMap Map => dragMap ?? (stripMap ??= stripFactory.Measure(pages.Count));
    private double StripPixels => Strip.Width * StripScroll.ZoomFactor;
    private double StripViewport => StripScroll.ViewportHeight / StripPixels;

    private void BuildPreviewControls()
    {
        preview.Child = new StackPanel { Spacing = Tz.Space.XSmall, Children = { previewArt, previewLabel } };
        previewLayer.Children.Add(preview);
        var narrow = IconButton(Icons.Minus, "Narrower strip");
        var widen = IconButton(Icons.Plus, "Wider strip");
        narrow.Click += (_, _) => ResizeStrip(-80);
        widen.Click += (_, _) => ResizeStrip(80);
        var buttons = new StackPanel { Orientation = Orientation.Horizontal, Children = { narrow,
            new TextBlock { Text = "Width", VerticalAlignment = VerticalAlignment.Center, Foreground = Theme.Brush("TzOnImage") }, widen } };
        rail.Children.Add(new Border { Background = Theme.Brush("TzReaderChrome"), CornerRadius = Tz.Radius("TzPillRadius"), Padding = new Thickness(Tz.Space.XSmall, Tz.Space.Medium, Tz.Space.XSmall, Tz.Space.Medium), HorizontalAlignment = HorizontalAlignment.Center, Child = railSlider });
        rail.Children.Add(new Border { Background = Theme.Brush("TzReaderChrome"), CornerRadius = Tz.Radius("TzPillRadius"), Child = buttons });
        AutomationProperties.SetName(railSlider, "Chapter position");
        rail.PointerEntered += (_, _) => pointerOverChrome = true;
        rail.PointerExited += (_, _) => { pointerOverChrome = false; chromeTimer.Start(); };
        WireScrubber(railSlider, vertical: true);
        railSlider.ValueChanged += (_, e) =>
        {
            if (railSync || !stripPlaced || pages.Count == 0 || layout != ReaderLayout.Strip) return;
            SeekStrip(e.NewValue);
            PreviewStrip(e.NewValue);
        };
        Root.Children.Insert(Root.Children.IndexOf(HintBar), rail);
        Root.Children.Insert(Root.Children.IndexOf(HintBar), previewLayer);
        Root.SizeChanged += (_, _) => { CancelPreview(); SyncRail(); };
    }

    private void LayoutRail()
    {
        rail.Visibility = layout == ReaderLayout.Strip && chromeVisible ? Visibility.Visible : Visibility.Collapsed;
        rail.HorizontalAlignment = Services.Settings.StripSliderLeft ? HorizontalAlignment.Left : HorizontalAlignment.Right;
        railSlider.Height = Root.ActualHeight * .58;
        SyncRail();
    }

    internal void StripSizeKnown()
    {
        stripMap = null;
        SyncRail();
    }

    private void SyncRail()
    {
        if (layout != ReaderLayout.Strip || !stripPlaced || pages.Count == 0 || dragMap is not null || !(StripPixels > 0) || rail.Visibility != Visibility.Visible) return;
        railSync = true;
        railSlider.Value = Map.Fraction(StripScroll.VerticalOffset / StripPixels, StripViewport);
        railSync = false;
    }

    private void SeekStrip(double fraction)
    {
        var map = Map;
        var offset = map.Offset(fraction, StripViewport);
        var page = map.Page(offset);
        var view = Strip.GetOrCreateElement(page);
        view.UpdateLayout();
        var within = (offset - map.Top(page)) / (map.Top(page + 1) - map.Top(page));
        var y = view.ActualOffset.Y + within * view.ActualSize.Y;
        StripScroll.ScrollTo(StripScroll.HorizontalOffset, y * StripScroll.ZoomFactor, new ScrollingScrollOptions(ScrollingAnimationMode.Disabled));
    }

    private void ResizeStrip(int delta)
    {
        if (!stripPlaced || pages.Count == 0) return;
        var width = Math.Clamp((int)Strip.Width + delta, 320, (int)Root.ActualWidth);
        if (width == Strip.Width) return;
        var center = (StripScroll.VerticalOffset + StripScroll.ViewportHeight / 2) / StripPixels;
        Services.Settings.StripWidth = width;
        Services.Settings.Save();
        stripFactory.Resize(width);
        Strip.Width = width;
        Strip.UpdateLayout();
        SeekStrip(Map.Fraction(center - StripViewport / 2, StripViewport));
    }

    private void WireScrubber(Slider slider, bool vertical)
    {
        void Show(double value)
        {
            if (!chromeVisible || pages.Count == 0) return;
            if (vertical) PreviewStrip(value);
            else if (film.Count > 0)
            {
                // The thumbnails already show the page clearly; only the long strip uses a preview.
            }
        }
        void Move(object sender, PointerRoutedEventArgs e)
        {
            if (pages.Count == 0) return;
            var p = e.GetCurrentPoint(slider).Position;
            var fraction = Math.Clamp(((vertical ? p.Y : p.X) - 10) / Math.Max(1, (vertical ? slider.ActualHeight : slider.ActualWidth) - 20), 0, 1);
            Show(scrubbing ? slider.Value : slider.Minimum + fraction * (slider.Maximum - slider.Minimum));
        }
        void End(object sender, PointerRoutedEventArgs e)
        {
            if (!scrubbing) return;
            scrubbing = false;
            dragMap = null;
            if (vertical) SyncRail();
            CancelPreview();
            chromeTimer.Start();
        }
        slider.AddHandler(PointerPressedEvent, new PointerEventHandler((sender, e) =>
        {
            scrubbing = true;
            if (vertical && pages.Count > 0) dragMap = Map;
            chromeTimer.Stop();
            Move(sender, e);
        }), true);
        slider.AddHandler(PointerMovedEvent, new PointerEventHandler(Move), true);
        slider.AddHandler(PointerReleasedEvent, new PointerEventHandler(End), true);
        slider.AddHandler(PointerCaptureLostEvent, new PointerEventHandler(End), true);
        slider.PointerExited += (_, _) => { if (!scrubbing && previewOwner == slider) CancelPreview(); };
        slider.GotFocus += (_, _) => { if (slider.FocusState == FocusState.Keyboard) Show(slider.Value); };
        slider.LostFocus += (_, _) => { if (previewOwner == slider) CancelPreview(); };
    }

    private void CancelPreview()
    {
        previewLoad?.Cancel();
        previewLoad?.Dispose();
        previewLoad = null;
        previewOwner = null;
        if (previewLayer.Visibility == Visibility.Visible) lastPreview = Environment.TickCount64;
        previewLayer.Visibility = Visibility.Collapsed;
        previewArt.Children.Clear();
        foreach (var image in previewImages.Values) image.Dispose();
        previewImages.Clear();
    }

    private void RequestPreview(FrameworkElement source, Func<CancellationToken, Task> draw)
    {
        if (closing || !chromeVisible || chapter is null || pages.Count == 0 || Root.ActualHeight <= 0) return;
        var now = Environment.TickCount64;
        if (previewOwner is null) revealAt = now - lastPreview > 200 ? now + 140 : now;
        var delay = (int)Math.Max(0, revealAt - now);
        previewLoad?.Cancel();
        previewLoad?.Dispose();
        previewLoad = new CancellationTokenSource();
        var token = previewLoad.Token;
        previewOwner = source;
        _ = Log.Guard("reader preview", async () =>
        {
            try
            {
                if (delay > 0) await Task.Delay(delay, token);
                token.ThrowIfCancellationRequested();
                await draw(token);
            }
            catch (OperationCanceledException) when (token.IsCancellationRequested) { }
        });
    }

    private async Task<DecodedPage> PreviewPage(int page, double width, CancellationToken token)
    {
        token.ThrowIfCancellationRequested();
        if (previewImages.TryGetValue(page, out var cached)) return cached;
        var path = await Services.Engine!.Pages.GetFileAsync(ImageRequest.Page(chapter!.Source, pages[page]), ImagePriority.Visible, token);
        var pixels = (int)Math.Ceiling(width * Root.XamlRoot.RasterizationScale);
        var image = await PageDecoder.DecodeAsync(path, pixels, int.MaxValue, token);
        if (token.IsCancellationRequested)
        {
            image.Dispose();
            token.ThrowIfCancellationRequested();
        }
        previewImages.Add(page, image);
        return image;
    }

    private void DrawPage(DecodedPage page, double x, double y, double width, double height)
    {
        var total = page.Slices.Sum(s => s.Height);
        foreach (var slice in page.Slices)
        {
            var image = new Image { Source = slice.Source, Width = width, Height = height * slice.Height / total, Stretch = Stretch.Fill };
            Canvas.SetLeft(image, x);
            Canvas.SetTop(image, y);
            previewArt.Children.Add(image);
            y += image.Height;
        }
    }

    private void PlacePreview(double width, double height, double x, double y, string label, int start, int end)
    {
        previewArt.Width = width;
        previewArt.Height = height;
        previewArt.Clip = new RectangleGeometry { Rect = new Rect(0, 0, width, height) };
        previewLabel.Text = label;
        Canvas.SetLeft(preview, Math.Clamp(x, 8, Math.Max(8, Root.ActualWidth - width - 22)));
        Canvas.SetTop(preview, Math.Clamp(y, 8, Math.Max(8, Root.ActualHeight - height - 50)));
        previewLayer.Visibility = Visibility.Visible;
        foreach (var key in previewImages.Keys.Where(i => i < start || i > end).ToArray())
        {
            previewImages[key].Dispose();
            previewImages.Remove(key);
        }
    }

    private void PreviewStrip(double fraction) => RequestPreview(railSlider, async token =>
    {
        var map = Map;
        var viewport = StripViewport;
        var offset = map.Offset(fraction, viewport);
        var start = map.Page(offset);
        var end = start;
        var visibleWidth = Math.Min(StripPixels, StripScroll.ViewportWidth);
        var scale = Math.Min(210 / visibleWidth, Math.Min(340, Root.ActualHeight * .55) / StripScroll.ViewportHeight);
        var width = visibleWidth * scale;
        var height = StripScroll.ViewportHeight * scale;
        var full = StripPixels * scale;
        // Preserve the position within an estimated page, then use the decoded aspect at each join.
        var first = await PreviewPage(start, full, token);
        var within = (offset - map.Top(start)) / (map.Top(start + 1) - map.Top(start));
        var top = -within * first.Aspect * full;
        var bottom = top + first.Aspect * full;
        while (bottom < height && end + 1 < pages.Count)
        {
            var image = await PreviewPage(++end, full, token);
            bottom += image.Aspect * full;
        }
        token.ThrowIfCancellationRequested();
        previewArt.Children.Clear();
        for (var i = start; i <= end; i++)
        {
            var image = previewImages[i];
            DrawPage(image, -StripScroll.HorizontalOffset * scale, top, full, image.Aspect * full);
            top += image.Aspect * full;
        }
        var anchor = railSlider.TransformToVisual(Root).TransformPoint(new Point(0, fraction * railSlider.ActualHeight));
        var strip = Strip.TransformToVisual(Root).TransformBounds(new Rect(0, 0, Strip.ActualWidth, Strip.ActualHeight));
        var left = strip.Left - width - 16;
        var right = strip.Right + 16;
        var x = left >= 8 ? left : right + width <= Root.ActualWidth - 8 ? right
            : Services.Settings.StripSliderLeft ? anchor.X + railSlider.ActualWidth + 18 : anchor.X - width - 32;
        PlacePreview(width, height, x, ReaderNavigation.PreviewStart(anchor.Y, height + 40, Root.ActualHeight, 8), $"{fraction:P0}", start, end);
    });
}
