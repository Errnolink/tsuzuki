using Tsuzuki.Core.Library;
using Tsuzuki.Presentation;
using Xunit;

namespace Tsuzuki.Presentation.Tests;

public sealed class SidebarTests
{
    [Theory]
    [InlineData(false, true, true)]
    [InlineData(true, true, false)]
    [InlineData(false, false, false)]
    public void Categories_are_inline_only_when_sidebar_is_open(bool compact, bool expanded, bool inline) =>
        Assert.Equal(inline, Sidebar.InlineCategories(compact, expanded));

    [Fact]
    public void Category_rows_keep_all_and_uncategorized_at_the_end()
    {
        var rows = Sidebar.Categories([
            new CategoryInfo(8, "Reading", 1),
            new CategoryInfo(3, "Finished", 0),
        ], uncategorized: true);
        Assert.Equal([null, 3, 8, 0], rows.Select(x => x.Uid));
        Assert.Equal("Finished", rows[1].Name);
    }

    [Fact]
    public void Closed_sidebar_has_no_inline_categories_but_the_items_remain_available()
    {
        Assert.False(Sidebar.InlineCategories(compact: true, expanded: true));
        Assert.Equal(3, Sidebar.Categories([new CategoryInfo(1, "Reading", 0)], true).Count);
    }
}
