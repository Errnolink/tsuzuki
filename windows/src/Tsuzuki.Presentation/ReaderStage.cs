namespace Tsuzuki.Presentation;

public readonly record struct StageFit(double Scale, double Top);

public static class ReaderStage
{
    public const double SmallestScale = 0.4;

    public static StageFit Fit(double height, double topBar, double bottomBar, double gap)
    {
        if (!(height > 0))
        {
            return new StageFit(1, 0);
        }
        var top = topBar + gap;
        var room = height - top - bottomBar - gap;
        return new StageFit(Math.Clamp(room / height, SmallestScale, 1), top);
    }

    public static (int? Left, int? Right) Neighbours(int first, int last, int count, bool rightToLeft)
    {
        int? previous = first > 0 ? first - 1 : null;
        int? next = last < count - 1 ? last + 1 : null;
        return rightToLeft ? (next, previous) : (previous, next);
    }

    public static (double Left, double Right) NeighbourEdges(double width, double pageWidth, double neighbourLeftWidth, double gap)
    {
        var shown = Math.Min(width, pageWidth);
        var start = (width - shown) / 2;
        return (start - gap - neighbourLeftWidth, start + shown + gap);
    }
}
