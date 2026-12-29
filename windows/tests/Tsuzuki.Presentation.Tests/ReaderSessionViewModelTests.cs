using Tsuzuki.Core.Library;
using Xunit;

namespace Tsuzuki.Presentation.Tests;

public sealed class ReaderSessionViewModelTests
{
    private static ChapterRow Row(long id, double number, string? group = null, bool readable = true) =>
        new(id, 1, 2499283573021220255, $"/chapter/{id}", $"Ch. {number}", group, number, 0, (long)(100 - number), false, false, 0, 20, 0, null, readable);

    private static ReaderSessionViewModel Session(params ChapterRow[] rows)
    {
        var session = new ReaderSessionViewModel();
        session.SetChapters(rows.OrderByDescending(r => r.ChapterNumber).ToList(), 1);
        return session;
    }

    [Fact]
    public async Task A_failed_save_retries_the_same_page_without_another_page_turn()
    {
        var session = new ReaderSessionViewModel();
        session.QueueProgress(12, 7);
        var retries = 0;
        await Assert.ThrowsAsync<IOException>(() => session.FlushProgressAsync((_, _) => throw new IOException(), () => retries++));
        Assert.Equal(1, retries);
        (long, int)? saved = null;
        await session.FlushProgressAsync((id, page) => { saved = (id, page); return Task.CompletedTask; }, () => retries++);
        Assert.Equal((12L, 7), saved);
    }

    [Fact]
    public async Task A_newer_page_takes_priority_over_a_failing_in_flight_save()
    {
        var session = new ReaderSessionViewModel();
        session.QueueProgress(12, 7);
        await Assert.ThrowsAsync<IOException>(() => session.FlushProgressAsync((_, _) =>
        {
            session.QueueProgress(12, 8);
            throw new IOException();
        }, () => Assert.Fail("The new page already has a save scheduled.")));
        var saved = -1;
        await session.FlushProgressAsync((_, page) => { saved = page; return Task.CompletedTask; }, () => Assert.Fail());
        Assert.Equal(8, saved);
    }

    [Fact]
    public void Turning_past_the_last_page_shows_the_end_card_instead_of_opening_the_next_chapter()
    {
        var session = Session(Row(1, 1), Row(2, 2));
        session.Chapter = session.Ascending[0].Primary;

        var atEnd = session.Next(strip: false, endCardShown: false, pageCount: 20, lastShown: 19);
        var fromCard = session.Next(strip: false, endCardShown: true, pageCount: 20, lastShown: 19);

        Assert.Equal(ReaderStepKind.FinishChapter, atEnd.Kind);
        Assert.Equal(ReaderStepKind.NextChapter, fromCard.Kind);
        Assert.Equal(2, fromCard.Chapter!.ChapterId);
    }

    [Fact]
    public void The_next_chapter_keeps_the_same_group_and_skips_chapters_only_on_the_phone()
    {
        var session = Session(Row(1, 1, "A"), Row(2, 2, "B"), Row(3, 2, "A", readable: false), Row(4, 3, "B", readable: false), Row(5, 4, "A"));
        session.Chapter = session.Ascending[0].Primary;

        var next = session.Neighbour(1);
        session.Chapter = next;
        var after = session.Neighbour(1);

        Assert.Equal(2, next!.ChapterId);
        Assert.Equal(5, after!.ChapterId);
    }

    [Fact]
    public void Going_back_from_the_first_page_opens_the_previous_chapter_and_from_the_end_card_just_closes_it()
    {
        var session = Session(Row(1, 1), Row(2, 2));
        session.Chapter = session.Ascending[1].Primary;

        Assert.Equal(1, session.Previous(false, false, 20, 0).Chapter!.ChapterId);
        Assert.Equal(ReaderStepKind.HideEndCard, session.Previous(false, true, 20, 19).Kind);
        Assert.Equal(new ReaderStep(ReaderStepKind.Page, 4), session.Previous(false, false, 20, 5));
    }

    [Theory]
    [InlineData(18, 1000, 1000, 19)]
    [InlineData(18, 999.5, 1000, 19)]
    [InlineData(20, 910, 1000, 19)]
    [InlineData(18, 850, 1000, 18)]
    [InlineData(0, 0, 0, 0)]
    public void Strip_progress_includes_short_final_pages_and_the_footer(int centered, double offset, double height, int expected)
    {
        Assert.Equal(expected, ReaderSessionViewModel.StripPage(centered, 20, offset, height));
    }

    [Fact]
    public void Skipping_mid_chapter_or_in_strip_mode_skips_without_finishing()
    {
        var session = Session(Row(1, 1), Row(2, 2));
        session.Chapter = session.Ascending[0].Primary;

        var pagedMid = session.SkipNext(strip: false, endCardShown: false, pageCount: 20, lastShown: 0);
        var stripMid = session.SkipNext(strip: true, endCardShown: false, pageCount: 20, lastShown: 19);

        Assert.Equal(ReaderStepKind.SkipChapter, pagedMid.Kind);
        Assert.Equal(2, pagedMid.Chapter!.ChapterId);
        Assert.Equal(ReaderStepKind.SkipChapter, stripMid.Kind);
        Assert.Equal(2, stripMid.Chapter!.ChapterId);

        session.Chapter = session.Ascending[1].Primary;
        Assert.Equal(ReaderStepKind.None, session.SkipNext(strip: false, endCardShown: false, pageCount: 20, lastShown: 0).Kind);
        Assert.Equal(ReaderStepKind.None, session.SkipNext(strip: true, endCardShown: false, pageCount: 20, lastShown: 19).Kind);
    }

    [Fact]
    public void Skipping_from_the_last_page_or_end_card_finishes_normally()
    {
        var session = Session(Row(1, 1), Row(2, 2));
        session.Chapter = session.Ascending[0].Primary;

        var lastPage = session.SkipNext(strip: false, endCardShown: false, pageCount: 20, lastShown: 19);
        var fromCard = session.SkipNext(strip: false, endCardShown: true, pageCount: 20, lastShown: 19);

        Assert.Equal(ReaderStepKind.FinishChapter, lastPage.Kind);
        Assert.Equal(ReaderStepKind.NextChapter, fromCard.Kind);
        Assert.Equal(2, fromCard.Chapter!.ChapterId);
    }
}
