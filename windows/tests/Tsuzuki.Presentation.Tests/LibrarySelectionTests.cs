using Tsuzuki.Presentation;
using Xunit;

namespace Tsuzuki.Presentation.Tests;

public sealed class LibrarySelectionTests
{
    private static readonly long[] Order = [101, 102, 103, 104, 105, 106, 107, 108, 109];

    [Fact]
    public void Toggle_adds_then_removes()
    {
        var selection = new LibrarySelection();

        Assert.True(selection.Toggle(104));
        Assert.Equal(1, selection.Count);
        Assert.True(selection.IsSelected(104));

        Assert.False(selection.Toggle(104));
        Assert.Equal(0, selection.Count);
        Assert.False(selection.IsSelected(104));
    }

    [Fact]
    public void Range_from_index_3_to_7_selects_five()
    {
        var selection = new LibrarySelection();
        selection.SelectRange(Order, Order[3]);
        selection.SelectRange(Order, Order[7]);

        Assert.Equal(5, selection.Count);
        foreach (var id in new long[] { 104, 105, 106, 107, 108 })
        {
            Assert.True(selection.IsSelected(id));
        }
    }

    [Fact]
    public void Range_backwards_selects_the_same_set()
    {
        var selection = new LibrarySelection();
        selection.SelectRange(Order, Order[7]);
        selection.SelectRange(Order, Order[3]);

        Assert.Equal(5, selection.Count);
    }

    [Fact]
    public void Range_after_a_filter_change_uses_the_current_order()
    {
        var selection = new LibrarySelection();
        selection.SelectRange(Order, Order[2]);
        selection.SelectRange(Order, Order[4]);

        var filtered = new long[] { 105, 103, 101 };
        selection.SelectRange(filtered, filtered[2]);

        Assert.Equal(4, selection.Count);
        Assert.True(selection.IsSelected(101));
        Assert.True(selection.IsSelected(105));
        Assert.False(selection.IsSelected(102));
    }

    [Fact]
    public void Range_without_an_anchor_selects_the_target_only()
    {
        var selection = new LibrarySelection();
        selection.SelectRange(Order, Order[5]);

        Assert.Equal(1, selection.Count);
        Assert.True(selection.IsSelected(106));
    }

    [Fact]
    public void Select_all_then_toggle_one_leaves_count_minus_one()
    {
        var selection = new LibrarySelection();
        selection.SelectAll(Order);
        Assert.Equal(Order.Length, selection.Count);

        selection.Toggle(105);
        Assert.Equal(Order.Length - 1, selection.Count);
        Assert.False(selection.IsSelected(105));
    }

    [Fact]
    public void Clear_empties_and_drops_the_anchor()
    {
        var selection = new LibrarySelection();
        selection.SelectRange(Order, Order[1]);
        selection.Clear();

        Assert.Equal(0, selection.Count);
        selection.SelectRange(Order, Order[6]);
        Assert.Equal(1, selection.Count);
        Assert.True(selection.IsSelected(107));
    }
}
