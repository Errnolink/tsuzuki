using Tsuzuki.Presentation;
using Xunit;

namespace Tsuzuki.Presentation.Tests;

public sealed class WindowClassTests
{
    [Theory]
    [InlineData(0, WidthClass.Narrow)]
    [InlineData(719, WidthClass.Narrow)]
    [InlineData(720, WidthClass.Regular)]
    [InlineData(1399, WidthClass.Regular)]
    [InlineData(1400, WidthClass.Wide)]
    [InlineData(4000, WidthClass.Wide)]
    public void ClassifySplitsAt720And1400(double contentWidth, WidthClass expected) =>
        Assert.Equal(expected, WindowClass.Classify(contentWidth));
}
