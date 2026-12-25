using Tsuzuki.Core.Library;
using Tsuzuki.Presentation;
using Xunit;

namespace Tsuzuki.Presentation.Tests;

public sealed class LibraryCheckTextTests
{
    [Theory]
    [InlineData(0, 0, 0)]
    [InlineData(5, 0, 5)]
    [InlineData(5, 0, 1)]
    public void Only_a_complete_check_says_up_to_date(int looked, int added, int failed) =>
        Assert.NotEqual(LibraryCheckText.For(new UpdateRunResult(5, 0, 0, [])).Title, LibraryCheckText.For(new UpdateRunResult(looked, added, failed, [])).Title);

    [Fact]
    public void New_chapters_never_hide_the_titles_that_failed() =>
        Assert.Contains("2 of 5", LibraryCheckText.For(new UpdateRunResult(5, 3, 2, [])).Body);
}
