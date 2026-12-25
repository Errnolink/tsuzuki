using Tsuzuki.Presentation;
using Xunit;

namespace Tsuzuki.Presentation.Tests;

public sealed class ShelfWheelTests
{
    [Fact]
    public void Plain_vertical_wheel_goes_to_the_page() =>
        Assert.Equal(new ShelfWheelResult(ShelfWheelTarget.Page, 0), ShelfWheel.Decide(-120, 0, false, 0, 500));

    [Fact]
    public void Shifted_vertical_wheel_moves_right_and_left() {
        Assert.Equal(new ShelfWheelResult(ShelfWheelTarget.Shelf, 120), ShelfWheel.Decide(-120, 0, true, 0, 500));
        Assert.Equal(new ShelfWheelResult(ShelfWheelTarget.Shelf, 380), ShelfWheel.Decide(120, 0, true, 500, 500));
    }

    [Fact]
    public void Horizontal_wheel_moves_right_and_left() {
        Assert.Equal(new ShelfWheelResult(ShelfWheelTarget.Shelf, 180), ShelfWheel.Decide(0, 80, false, 100, 500));
        Assert.Equal(new ShelfWheelResult(ShelfWheelTarget.Shelf, 20), ShelfWheel.Decide(0, -80, false, 100, 500));
    }

    [Fact]
    public void Mostly_vertical_diagonal_goes_to_the_page() =>
        Assert.Equal(new ShelfWheelResult(ShelfWheelTarget.Page, 100), ShelfWheel.Decide(-120, -40, false, 100, 500));

    [Fact]
    public void A_shelf_at_either_end_leaves_the_wheel_to_the_page() {
        Assert.Equal(new ShelfWheelResult(ShelfWheelTarget.Page, 0), ShelfWheel.Decide(0, -120, false, 0, 500));
        Assert.Equal(new ShelfWheelResult(ShelfWheelTarget.Page, 500), ShelfWheel.Decide(0, 120, false, 500, 500));
    }

    [Fact]
    public void A_shelf_that_does_not_overflow_leaves_the_wheel_to_the_page() =>
        Assert.Equal(new ShelfWheelResult(ShelfWheelTarget.Page, 0), ShelfWheel.Decide(-120, 0, true, 0, 0));
}
