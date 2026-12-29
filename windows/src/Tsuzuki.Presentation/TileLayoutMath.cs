using Windows.Foundation;

namespace Tsuzuki.Presentation;

public readonly record struct TileMetrics(int Columns, double TileWidth, double CellWidth, double CellHeight);

public enum MasonryDirection
{
    Left,
    Right,
    Up,
    Down,
}

public sealed class MasonryPlan
{
    private readonly Rect[] cells;
    private readonly int[][] columnItems;
    private readonly double[][] columnSuffixMax;
    private readonly int[] columnOf;

    public static readonly MasonryPlan Empty = new([], [], [], [], 0, 0, 0);

    public MasonryPlan(Rect[] cells, int[][] columnItems, double[][] columnSuffixMax, int[] columnOf, int columns, double tileWidth, double extentHeight)
    {
        this.cells = cells;
        this.columnItems = columnItems;
        this.columnSuffixMax = columnSuffixMax;
        this.columnOf = columnOf;
        Columns = columns;
        TileWidth = tileWidth;
        ExtentHeight = extentHeight;
    }

    public IReadOnlyList<Rect> Cells => cells;

    public int Columns { get; }

    public double TileWidth { get; }

    public double ExtentHeight { get; }

    public (int First, int Last) IndexRangeIntersecting(double top, double height)
    {
        var first = int.MaxValue;
        var last = int.MinValue;
        foreach (var index in IndicesIntersecting(top, height))
        {
            first = Math.Min(first, index);
            last = Math.Max(last, index);
        }
        return first == int.MaxValue ? (0, -1) : (first, last);
    }

    public IEnumerable<int> IndicesIntersecting(double top, double height)
    {
        if (!IsFinite(top) || !IsFinite(height) || height <= 0)
        {
            yield break;
        }
        var bottom = top + height;
        var hits = new List<int>();
        for (var column = 0; column < columnItems.Length; column++)
        {
            var items = columnItems[column];
            if (items.Length == 0)
            {
                continue;
            }
            var start = FirstCandidate(column, top);
            var end = LastWithTopAtOrBefore(items, bottom);
            for (var position = start; position <= end; position++)
            {
                var index = items[position];
                var cell = cells[index];
                if (cell.Y + cell.Height >= top && cell.Y <= bottom)
                {
                    hits.Add(index);
                }
            }
        }
        hits.Sort();
        foreach (var index in hits)
        {
            yield return index;
        }
    }

    public int Neighbour(int index, MasonryDirection direction)
    {
        if (index < 0 || index >= cells.Length || columnOf.Length != cells.Length)
        {
            return index;
        }
        var column = columnOf[index];
        var items = columnItems[column];
        var position = Array.BinarySearch(items, index);
        if (position < 0)
        {
            return index;
        }
        switch (direction)
        {
            case MasonryDirection.Up:
                return position > 0 ? items[position - 1] : index;
            case MasonryDirection.Down:
                return position < items.Length - 1 ? items[position + 1] : index;
            case MasonryDirection.Left when column > 0:
                return NearestCenter(columnItems[column - 1], Center(index));
            case MasonryDirection.Right when column < columnItems.Length - 1 && columnItems[column + 1].Length > 0:
                return NearestCenter(columnItems[column + 1], Center(index));
            default:
                return index;
        }
    }

    private int NearestCenter(int[] items, double center)
    {
        var best = items[0];
        var bestDistance = Math.Abs(Center(best) - center);
        for (var i = 1; i < items.Length; i++)
        {
            var candidate = items[i];
            var distance = Math.Abs(Center(candidate) - center);
            if (distance < bestDistance || (distance == bestDistance && candidate < best))
            {
                best = candidate;
                bestDistance = distance;
            }
        }
        return best;
    }

    private double Center(int index) => cells[index].Y + cells[index].Height / 2;

    private int FirstCandidate(int column, double top)
    {
        var max = columnSuffixMax[column];
        var low = 0;
        var high = max.Length;
        while (low < high)
        {
            var mid = (low + high) / 2;
            if (max[mid] >= top)
            {
                high = mid;
            }
            else
            {
                low = mid + 1;
            }
        }
        return low;
    }

    private int LastWithTopAtOrBefore(int[] items, double bottom)
    {
        var low = 0;
        var high = items.Length - 1;
        var result = -1;
        while (low <= high)
        {
            var mid = (low + high) / 2;
            if (cells[items[mid]].Y <= bottom)
            {
                result = mid;
                low = mid + 1;
            }
            else
            {
                high = mid - 1;
            }
        }
        return result;
    }

    private static bool IsFinite(double value) => !double.IsNaN(value) && !double.IsInfinity(value);
}

public static class TileLayoutMath
{
    public const int MinimumColumns = 2;
    public const double DefaultCoverRatio = 1.5;

    private const double AndroidRatioMin = 0.45;
    private const double AndroidRatioMax = 1.8;

    public const double CoverRatioMin = 1 / AndroidRatioMax;
    public const double CoverRatioMax = 1 / AndroidRatioMin;

    public static double CoverRatio(double? heightOverWidth) =>
        heightOverWidth is { } ratio && double.IsFinite(ratio) && ratio > 0
            ? Math.Clamp(ratio, CoverRatioMin, CoverRatioMax)
            : DefaultCoverRatio;

    public static double GridRatio(double? heightOverWidth, bool titles) =>
        titles ? DefaultCoverRatio : CoverRatio(heightOverWidth);

    public static Rect FitFrame(double width, double height, double? heightOverWidth, double border)
    {
        if (heightOverWidth is not > 0 || !double.IsFinite(heightOverWidth.Value))
        {
            return new Rect(0, 0, width, height);
        }
        var edge = 2 * border;
        var innerWidth = Math.Max(0, width - edge);
        var innerHeight = Math.Max(0, height - edge);
        var frameWidth = Math.Min(innerWidth, innerHeight / heightOverWidth.Value) + edge;
        var frameHeight = Math.Min(innerHeight, innerWidth * heightOverWidth.Value) + edge;
        return new Rect((width - frameWidth) / 2, height - frameHeight, frameWidth, frameHeight);
    }

    public static TileMetrics Uniform(double available, double tileWidthSetting, double spacing, double textBlockHeight)
    {
        if (!IsUsableWidth(available) || double.IsNaN(tileWidthSetting) || tileWidthSetting <= 0)
        {
            return new TileMetrics(MinimumColumns, 0, spacing, 0);
        }
        var columns = (int)Math.Floor((available + spacing) / (tileWidthSetting + spacing));
        if (columns < MinimumColumns)
        {
            columns = MinimumColumns;
        }
        var width = Math.Floor((available - 1) / columns) - spacing;
        return new TileMetrics(columns, width, width + spacing, width * 1.5 + textBlockHeight);
    }

    public static Windows.Foundation.Rect CellRect(int index, in TileMetrics metrics, double spacing, double rowSpacing)
    {
        var column = index % metrics.Columns;
        var row = index / metrics.Columns;
        return new Windows.Foundation.Rect(column * (metrics.TileWidth + spacing), row * (metrics.CellHeight + rowSpacing), metrics.TileWidth, metrics.CellHeight);
    }

    public static MasonryPlan Masonry(IReadOnlyList<double> ratios, double available, double tileWidthSetting,
        double spacing, double rowSpacing, double textBlockHeight)
    {
        var metrics = Uniform(available, tileWidthSetting, spacing, textBlockHeight);
        if (ratios.Count == 0 || metrics.TileWidth <= 0 || metrics.Columns <= 0)
        {
            return MasonryPlan.Empty;
        }
        var cells = new Rect[ratios.Count];
        var columnOf = new int[ratios.Count];
        var columns = metrics.Columns;
        var columnItems = new int[columns][];
        var lists = new List<int>[columns];
        var heights = new double[columns];
        for (var column = 0; column < columns; column++)
        {
            lists[column] = [];
        }
        for (var i = 0; i < ratios.Count; i++)
        {
            var ratio = double.IsFinite(ratios[i]) && ratios[i] > 0 ? ratios[i] : DefaultCoverRatio;
            var column = ShortestColumn(heights);
            var height = metrics.TileWidth * ratio + textBlockHeight;
            columnOf[i] = column;
            cells[i] = new Rect(column * (metrics.TileWidth + spacing), heights[column], metrics.TileWidth, height);
            lists[column].Add(i);
            heights[column] += height + rowSpacing;
        }
        var extent = 0.0;
        var suffixMax = new double[columns][];
        for (var column = 0; column < columns; column++)
        {
            columnItems[column] = [.. lists[column]];
            var items = columnItems[column];
            var max = new double[items.Length];
            var running = double.NegativeInfinity;
            for (var i = items.Length - 1; i >= 0; i--)
            {
                var cell = cells[items[i]];
                running = Math.Max(running, cell.Y + cell.Height);
                max[i] = running;
            }
            suffixMax[column] = max;
            extent = Math.Max(extent, heights[column]);
        }
        return new MasonryPlan(cells, columnItems, suffixMax, columnOf, columns, metrics.TileWidth, extent);
    }

    public static double[] LateRatios(double[] applied, IReadOnlyList<double> current, int keepThroughIndex)
    {
        var merged = new double[current.Count];
        for (var i = 0; i < merged.Length; i++)
        {
            merged[i] = i <= keepThroughIndex && i < applied.Length ? applied[i] : current[i];
        }
        return merged;
    }

    private static bool IsUsableWidth(double available) =>
        !double.IsNaN(available) && !double.IsInfinity(available) && available > 0;

    private static int ShortestColumn(double[] columnHeights)
    {
        var best = 0;
        for (var i = 1; i < columnHeights.Length; i++)
        {
            if (columnHeights[i] < columnHeights[best])
            {
                best = i;
            }
        }
        return best;
    }

    private static bool IsFinite(double value) => !double.IsNaN(value) && !double.IsInfinity(value);
}
