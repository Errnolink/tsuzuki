using Tsuzuki.Core.Library;
using Xunit;

namespace Tsuzuki.Core.Tests;

public sealed class UpdateScheduleTests
{
    private static readonly DateTimeOffset Now = new(2026, 12, 24, 12, 0, 0, TimeSpan.Zero);

    [Theory]
    [InlineData(-13, 12, true, true)]
    [InlineData(-11, 12, true, false)]
    [InlineData(-13, 12, false, false)]
    [InlineData(-13, 0, true, false)]
    [InlineData(5, 12, true, true)]
    public void New_chapters_are_looked_for_when_the_interval_has_passed(int lastCheckHours, int everyHours, bool canDownload, bool due) =>
        Assert.Equal(due, UpdateSchedule.Due(Now, Now.AddHours(lastCheckHours), everyHours, canDownload));
}
