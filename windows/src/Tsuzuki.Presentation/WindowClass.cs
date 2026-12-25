namespace Tsuzuki.Presentation;

public enum WidthClass
{
    Narrow,
    Regular,
    Wide,
}

public static class WindowClass
{
    public const double NarrowBelow = 720;
    public const double TightBelow = 1000;
    public const double WideFrom = 1400;
    public const double LowBelow = 600;

    public static WidthClass Classify(double contentWidth) =>
        contentWidth < NarrowBelow ? WidthClass.Narrow
        : contentWidth < WideFrom ? WidthClass.Regular
        : WidthClass.Wide;
}
