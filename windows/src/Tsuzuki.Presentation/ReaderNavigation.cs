using Tsuzuki.Core.Reader;

namespace Tsuzuki.Presentation;

public readonly record struct FilmItem(int First, int? Second, int Left, int? Right)
{
    public string Label => Second is int end ? $"Pages {First + 1} and {end + 1}" : $"Page {First + 1}";

    public static List<FilmItem> Build(int count, ReaderSpreadPlanner? planner, bool rtl)
    {
        var result = new List<FilmItem>();
        for (var i = 0; i < count;)
        {
            var (first, second) = planner?.SpreadFor(i) ?? (i, null);
            var (left, right) = ReaderSpreadPlanner.Arrange(first, second, rtl);
            result.Add(new(first, second, left, right));
            i = (second ?? first) + 1;
        }
        return result;
    }
}

public static class ReaderNavigation
{
    public static double PreviewStart(double center, double length, double bounds, double inset) =>
        Math.Clamp(center - length / 2, inset, Math.Max(inset, bounds - length - inset));

    public static double SearchWidth(double window, double sidebar, double titleEnd, double captionInset) =>
        Math.Clamp(window - 2 * (Math.Max(sidebar, Math.Max(titleEnd, captionInset)) + 12), 0, 480);

    public static double ShelfWidth(double available, double minimum, double spacing)
    {
        var count = Math.Max(1, Math.Floor((available + spacing) / (minimum + spacing)));
        return (available + spacing) / count - spacing;
    }
}

// Cumulative heights in units of strip width. A drag keeps one snapshot even as images arrive.
public sealed class StripMap
{
    private readonly double[] edges;
    public StripMap(int count, IReadOnlyDictionary<int, double> aspects)
    {
        edges = new double[count + 1];
        for (var i = 0; i < count; i++)
        {
            edges[i + 1] = edges[i] + aspects.GetValueOrDefault(i, 1.45);
        }
    }
    public double Top(int page) => edges[page];
    public double Range(double viewport) => Math.Max(0, edges[^1] - viewport);
    public double Offset(double fraction, double viewport) => Math.Clamp(fraction, 0, 1) * Range(viewport);
    public double Fraction(double offset, double viewport)
    {
        var range = Range(viewport);
        return range > 0 ? Math.Clamp(offset / range, 0, 1) : 0;
    }
    public int Page(double offset)
    {
        var at = Array.BinarySearch(edges, offset);
        return Math.Clamp(at < 0 ? ~at - 1 : at, 0, edges.Length - 2);
    }
}
