using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Tsuzuki.Core.Images;
using Tsuzuki.Presentation;
using Windows.Foundation;

namespace Tsuzuki.App.Controls;

// Rows reserve a common slot; only the frame inside it follows the artwork.
internal sealed partial class CoverSlot : Panel
{
    private readonly Border frame;
    private readonly CoverImage cover;
    private double slotRatio = TileLayoutMath.DefaultCoverRatio;
    private double? artworkRatio;

    internal CoverSlot(Border frame, CoverImage cover)
    {
        this.frame = frame;
        this.cover = cover;
        Children.Add(frame);
        cover.Stretch = Stretch.Uniform;
        cover.ImageLoaded += (_, _) => FitFrame();
    }

    internal void FitFrame()
    {
        var url = cover.Url;
        var ratio = CoverImage.RatioOf(url) is > 0 and double widthOverHeight ? 1 / widthOverHeight
            : url is null ? null : Services.Engine?.Covers.Ratios?.Get(CoverRatioStore.CanonicalKey(url));
        if (artworkRatio == ratio) return;
        artworkRatio = ratio;
        InvalidateMeasure();
    }

    internal void SetSlotRatio(double ratio)
    {
        if (Math.Abs(slotRatio - ratio) < 0.001) return;
        slotRatio = ratio;
        InvalidateMeasure();
    }

    private Rect Frame(Size size) => TileLayoutMath.FitFrame(size.Width, size.Height, artworkRatio, frame.BorderThickness.Left);

    protected override Size MeasureOverride(Size available)
    {
        var width = double.IsFinite(available.Width) ? available.Width : Design.Tz.Layout.ShelfCover;
        var size = new Size(width, width * slotRatio);
        var rect = Frame(size);
        frame.Measure(new Size(rect.Width, rect.Height));
        return size;
    }

    protected override Size ArrangeOverride(Size final)
    {
        frame.Arrange(Frame(final));
        return final;
    }
}
