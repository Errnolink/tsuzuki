using System.Numerics;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Tsuzuki.App.Design;
using Tsuzuki.Core.Images;
using Tsuzuki.Core.Reader;
using Tsuzuki.Presentation;

namespace Tsuzuki.App.Reader;

public sealed partial class ReaderPage
{
    private const double NeighbourScale = 0.94;
    private const double NeighbourOpacity = 0.45;

    private int neighbourVersion;

    private void StartWithoutControls()
    {
        chromeVisible = false;
        foreach (var bar in new[] { ChromeTop, ChromeBottom })
        {
            Motion.VisualOf(bar).Opacity = 0;
            bar.IsHitTestVisible = false;
        }
    }

    private void StepStage(bool animate)
    {
        var width = Root.ActualWidth;
        var height = Root.ActualHeight;
        if (width <= 0 || height <= 0)
        {
            return;
        }
        var moving = animate && !Motion.Reduced;
        Stage.ScaleTransition = moving ? new Vector3Transition { Duration = Motion.Medium1 } : null;
        Stage.TranslationTransition = moving ? new Vector3Transition { Duration = Motion.Medium1 } : null;
        Neighbours.OpacityTransition = moving ? new ScalarTransition { Duration = Motion.Medium1 } : null;

        var fit = chromeVisible && layout != ReaderLayout.Strip
            ? ReaderStage.Fit(height, TopShift, nextBottom!.ActualHeight, Tz.Space.Small)
            : new StageFit(1, 0);
        Stage.CenterPoint = new Vector3((float)(width / 2), 0, 0);
        Stage.Scale = new Vector3((float)fit.Scale, (float)fit.Scale, 1);
        Stage.Translation = new Vector3(0, (float)fit.Top, 0);
        Neighbours.Opacity = chromeVisible && layout != ReaderLayout.Strip ? NeighbourOpacity : 0;
        if (chromeVisible && NeighbourLeft.Source is null && NeighbourRight.Source is null)
        {
            _ = Log.Guard("reader neighbours", ShowNeighboursAsync);
        }
    }

    private void ClearNeighbours()
    {
        neighbourVersion++;
        foreach (var image in new[] { NeighbourLeft, NeighbourRight })
        {
            image.Source = null;
            image.Tag = null;
        }
    }

    private async Task ShowNeighboursAsync()
    {
        if (!chromeVisible || layout == ReaderLayout.Strip || pages.Count == 0 || PageLeft.Source is null)
        {
            return;
        }
        var my = ++neighbourVersion;
        var (first, second) = SpreadFor(index);
        var (left, right) = ReaderStage.Neighbours(first, second ?? first, pages.Count, rightToLeft);
        await Task.WhenAll(ShowNeighbourAsync(NeighbourLeft, left, my), ShowNeighbourAsync(NeighbourRight, right, my));
    }

    private async Task ShowNeighbourAsync(Image image, int? page, int my)
    {
        if (page is not { } wanted)
        {
            return;
        }
        DecodedPage decoded;
        try
        {
            decoded = await GetPageAsync(wanted, ImagePriority.Prefetch);
        }
        catch (Exception e) when (e is not OutOfMemoryException)
        {
            return;
        }
        if (my != neighbourVersion)
        {
            return;
        }
        image.Source = decoded.Slices[0].Source;
        image.Tag = decoded;
        PlaceNeighbours();
    }

    private void PlaceNeighbours()
    {
        var width = Root.ActualWidth;
        var height = Root.ActualHeight;
        var pageWidth = PageLeft.Width + (PageRight.Visibility == Visibility.Visible ? PageRight.Width : 0);
        if (!(width > 0) || !(height > 0) || !(pageWidth > 0))
        {
            return;
        }
        var tall = Math.Min(height, PageLeft.Height) * NeighbourScale;
        foreach (var image in new[] { NeighbourLeft, NeighbourRight })
        {
            if (image.Tag is DecodedPage page)
            {
                image.Height = tall;
                image.Width = tall / page.Aspect;
            }
        }
        var leftWidth = NeighbourLeft.Tag is null ? 0 : NeighbourLeft.Width;
        var (left, right) = ReaderStage.NeighbourEdges(width, pageWidth, leftWidth, Tz.Space.Section);
        Canvas.SetLeft(NeighbourLeft, left);
        Canvas.SetLeft(NeighbourRight, right);
        Canvas.SetTop(NeighbourLeft, (height - tall) / 2);
        Canvas.SetTop(NeighbourRight, (height - tall) / 2);
    }
}
