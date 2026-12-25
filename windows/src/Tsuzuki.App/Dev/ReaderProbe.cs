namespace Tsuzuki.App.Reader;

public sealed partial class ReaderPage
{
    internal static void RequireLayout(ReaderMode mode)
    {
        if (current?.layout != LayoutOf(mode))
        {
            throw new InvalidOperationException($"Requested {mode}, opened {current?.layout.ToString() ?? "no reader"}");
        }
    }
    public static double StripZoomNow => current?.StripScroll.ZoomFactor ?? 0;

    public static int PageNow => current is { } reader ? reader.index + 1 : 0;

    public static void ZoomStripBy(double steps) => current?.ZoomStrip(steps);

    public static void ShowControls(bool visible) => current?.SetChrome(visible);

    internal static async Task CapturePreviewAsync()
    {
        var reader = current!;
        if (reader.layout == Tsuzuki.Core.Reader.ReaderLayout.Strip)
        {
            reader.PreviewStrip(.38);
        }
        else
        {
            // Paged readers keep the readable thumbnail strip; there is no hover popup.
            return;
        }
        for (var i = 0; i < 50 && reader.previewLayer.Visibility != Microsoft.UI.Xaml.Visibility.Visible; i++) await Task.Delay(60);
        if (reader.previewLayer.Visibility != Microsoft.UI.Xaml.Visibility.Visible) throw new InvalidOperationException("Preview did not load");
        await Task.Delay(300);
    }

    public static string PlaceNow => current is not { } reader ? "closed"
        : reader.layout == Tsuzuki.Core.Reader.ReaderLayout.Strip
            ? $"{reader.layout} page {reader.index + 1} offset {reader.StripScroll.VerticalOffset:F0} zoom {reader.StripScroll.ZoomFactor:F2} scale {reader.Stage.Scale.X:F2}"
            : $"{reader.layout} page {reader.index + 1} offset {reader.PagedScroll.VerticalOffset:F0} zoom {reader.PagedScroll.ZoomFactor:F2} scale {reader.Stage.Scale.X:F2}";
}
