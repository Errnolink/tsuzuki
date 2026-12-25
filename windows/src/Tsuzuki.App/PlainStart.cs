using System.Diagnostics;
using Tsuzuki.Core;

namespace Tsuzuki.App;

public sealed class PlainStart
{
    private PlainStart()
    {
    }

    public static PlainStart? Current => null;
    public static bool Active => false;
    public static bool HoverForced => false;

    public string? Instance => null;
    public string? Sheet => null;
    public string? RenderOutput => null;
    public long? ReaderManga => null;
    public ReaderMode? Mode => null;
    public double? WindowWidth => null;
    public double? WindowHeight => null;
    public int? HubPort => null;

    public static AppPaths ResolvePaths() => AppPaths.Default;

    [Conditional("TSUZUKI_DEV")]
    public static void Mark(string what)
    {
    }
}
