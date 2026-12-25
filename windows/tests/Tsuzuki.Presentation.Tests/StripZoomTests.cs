using Tsuzuki.Presentation;
using Xunit;

namespace Tsuzuki.Presentation.Tests;

public sealed class StripZoomTests
{
    [Fact]
    public void Zooming_in_and_back_out_returns_to_exactly_actual_size()
    {
        var zoom = 1.0;
        for (var i = 0; i < 5; i++) zoom = StripZoom.Next(zoom, 1);
        Assert.True(zoom > 1.5);
        for (var i = 0; i < 5; i++) zoom = StripZoom.Next(zoom, -1);
        Assert.Equal(1, zoom);
    }

    [Fact]
    public void Zoom_stops_at_both_ends_however_far_the_wheel_turns()
    {
        Assert.Equal(StripZoom.Most, StripZoom.Next(1, 500));
        Assert.Equal(StripZoom.Least, StripZoom.Next(1, -500));
    }

    [Theory]
    [InlineData(0, 1)]
    [InlineData(double.NaN, 1)]
    [InlineData(-2, 1)]
    [InlineData(90, 4)]
    public void A_damaged_saved_zoom_still_opens_a_readable_page(double saved, double shown) =>
        Assert.Equal(shown, StripZoom.Usable(saved));
}
