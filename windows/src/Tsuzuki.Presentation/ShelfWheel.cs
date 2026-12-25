namespace Tsuzuki.Presentation;

public enum ShelfWheelTarget
{
    Page,
    Shelf,
}

public readonly record struct ShelfWheelResult(ShelfWheelTarget Target, double Offset);

public static class ShelfWheel
{
    public static ShelfWheelResult Decide(double vertical, double horizontal, bool shift, double offset, double maxOffset)
    {
        if (Math.Abs(vertical) < double.Epsilon && Math.Abs(horizontal) < double.Epsilon)
        {
            return new(ShelfWheelTarget.Page, offset);
        }

        var shelfDelta = shift ? vertical : horizontal;
        var pageDelta = shift ? horizontal : vertical;
        if (Math.Abs(shelfDelta) <= Math.Abs(pageDelta) || maxOffset <= 0)
        {
            return new(ShelfWheelTarget.Page, offset);
        }

        // Horizontal tilt grows rightward; shifted vertical wheel retains the usual wheel sign.
        var delta = shift ? -shelfDelta : shelfDelta;
        var target = Math.Clamp(offset + delta, 0, maxOffset);
        return Math.Abs(target - offset) > 0.01
            ? new(ShelfWheelTarget.Shelf, target)
            : new(ShelfWheelTarget.Page, offset);
    }
}
