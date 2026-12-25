namespace Tsuzuki.Presentation;

public static class StripZoom
{
    public const double Least = 0.5;
    public const double Most = 4;
    private const double Step = 1.1;
    private const double SnapWithin = 0.04;

    public static double Next(double zoom, double steps)
    {
        var next = Usable(zoom * Math.Pow(Step, steps));
        return Math.Abs(next - 1) < SnapWithin ? 1 : next;
    }

    public static double Usable(double saved) => double.IsFinite(saved) && saved > 0 ? Math.Clamp(saved, Least, Most) : 1;
}
