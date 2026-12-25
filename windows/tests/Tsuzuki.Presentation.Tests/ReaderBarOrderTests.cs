using Tsuzuki.Presentation;
using Xunit;

namespace Tsuzuki.Presentation.Tests;

public sealed class ReaderBarOrderTests
{
    [Fact]
    public void Left_to_right_rows_lead_with_previous_and_end_with_the_next_chapter()
    {
        var row = ReaderBarOrder.For(rightToLeft: false);

        Assert.Equal(
            [ReaderBarPart.PrevChapter, ReaderBarPart.Track, ReaderBarPart.Position, ReaderBarPart.NextChapter],
            row.LeftToRight);
        Assert.False(row.NextOnLeft);
    }


    [Fact]
    public void Right_to_left_rows_mirror_so_the_current_page_and_next_chapter_hold_the_reading_side()
    {
        var row = ReaderBarOrder.For(rightToLeft: true);

        Assert.Equal(
            [ReaderBarPart.NextChapter, ReaderBarPart.Track, ReaderBarPart.Position, ReaderBarPart.PrevChapter],
            row.LeftToRight);
        Assert.True(row.NextOnLeft);
    }
}
