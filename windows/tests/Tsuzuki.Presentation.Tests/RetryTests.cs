using Tsuzuki.Presentation;
using Xunit;

namespace Tsuzuki.Presentation.Tests;

public sealed class RetryTests
{
    private static readonly TimeSpan[] Twice = [TimeSpan.Zero, TimeSpan.Zero];

    [Fact]
    public async Task A_page_that_fails_at_first_still_arrives()
    {
        var asked = 0;
        var result = await Retry.RunAsync(
            () => ++asked < 3 ? Task.FromException<string>(new HttpRequestException("offline")) : Task.FromResult("page"),
            Twice, _ => { }, TestContext.Current.CancellationToken);
        Assert.Equal("page", result);
    }

    [Fact]
    public async Task A_page_that_keeps_failing_is_reported_and_not_asked_for_ever()
    {
        var asked = 0;
        await Assert.ThrowsAsync<HttpRequestException>(() => Retry.RunAsync<string>(
            () => { asked++; throw new HttpRequestException("offline"); }, Twice, _ => { }, TestContext.Current.CancellationToken));
        Assert.Equal(3, asked);
    }

    [Fact]
    public async Task Leaving_the_chapter_stops_asking()
    {
        using var left = new CancellationTokenSource();
        var asked = 0;
        await Assert.ThrowsAnyAsync<Exception>(() => Retry.RunAsync<string>(
            () => { asked++; left.Cancel(); throw new HttpRequestException("offline"); }, Twice, _ => { }, left.Token));
        Assert.Equal(1, asked);
    }
}
