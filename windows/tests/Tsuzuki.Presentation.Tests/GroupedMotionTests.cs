using Tsuzuki.Presentation;
using Xunit;

namespace Tsuzuki.Presentation.Tests;

public sealed class GroupedMotionTests
{
    private static GroupSnapshot<string> Group(string key, params string[] items) => new(key, items);

    private static IReadOnlyList<ListChange> Patch(
        IReadOnlyList<GroupSnapshot<string>> current,
        IReadOnlyList<GroupSnapshot<string>> next) => GroupedMotion.Patch(current, next, item => item);

    [Fact]
    public void Removing_an_item_fades_it_out_at_its_position()
    {
        var changes = Patch([Group("today", "a", "b", "c")], [Group("today", "a", "c")]);
        var change = Assert.Single(changes);
        Assert.Equal(ListChangeKind.ItemRemove, change.Kind);
        Assert.Equal("b", change.ItemSignature);
        Assert.Equal(1, change.Index);
    }

    [Fact]
    public void Adding_an_item_inserts_it_at_the_new_position()
    {
        var changes = Patch([Group("today", "a", "c")], [Group("today", "a", "b", "c")]);
        var change = Assert.Single(changes);
        Assert.Equal(ListChangeKind.ItemAdd, change.Kind);
        Assert.Equal("b", change.ItemSignature);
        Assert.Equal(1, change.Index);
    }

    [Fact]
    public void Reordering_items_moves_the_displaced_one()
    {
        var changes = Patch([Group("today", "a", "b", "c")], [Group("today", "a", "c", "b")]);
        var change = Assert.Single(changes);
        Assert.Equal(ListChangeKind.ItemMove, change.Kind);
        Assert.Equal("c", change.ItemSignature);
        Assert.Equal(2, change.FromIndex);
        Assert.Equal(1, change.Index);
    }

    [Fact]
    public void Removing_a_whole_group_removes_it_and_not_its_items_one_by_one()
    {
        var changes = Patch([Group("today", "a"), Group("yesterday", "b")], [Group("today", "a")]);
        var change = Assert.Single(changes);
        Assert.Equal(ListChangeKind.GroupRemove, change.Kind);
        Assert.Equal("yesterday", change.GroupKey);
        Assert.Equal(1, change.Index);
    }

    [Fact]
    public void A_new_group_inserts_at_its_day_position_with_its_items()
    {
        var changes = Patch([Group("yesterday", "b")], [Group("today", "a"), Group("yesterday", "b")]);
        Assert.Equal(2, changes.Count);
        Assert.Equal(ListChangeKind.GroupInsert, changes[0].Kind);
        Assert.Equal("today", changes[0].GroupKey);
        Assert.Equal(0, changes[0].Index);
        Assert.Equal(ListChangeKind.ItemAdd, changes[1].Kind);
        Assert.Equal("a", changes[1].ItemSignature);
    }

    [Fact]
    public void Days_moving_order_moves_the_group()
    {
        var changes = Patch([Group("mon", "a"), Group("tue", "b")], [Group("tue", "b"), Group("mon", "a")]);
        var change = Assert.Single(changes);
        Assert.Equal(ListChangeKind.GroupMove, change.Kind);
        Assert.Equal("tue", change.GroupKey);
        Assert.Equal(1, change.FromIndex);
        Assert.Equal(0, change.Index);
    }

    [Fact]
    public void Identical_data_produces_no_changes()
    {
        var changes = Patch([Group("today", "a", "b")], [Group("today", "a", "b")]);
        Assert.Empty(changes);
    }

    [Fact]
    public void Duplicate_signatures_remove_only_the_surplus()
    {
        var changes = Patch([Group("today", "a", "a")], [Group("today", "a")]);
        var change = Assert.Single(changes);
        Assert.Equal(ListChangeKind.ItemRemove, change.Kind);
        Assert.Equal("a", change.ItemSignature);
        Assert.Equal(0, change.Index);
    }

    [Fact]
    public void A_replacement_item_becomes_remove_plus_add()
    {
        var changes = Patch([Group("today", "a")], [Group("today", "b")]);
        Assert.Equal(2, changes.Count);
        Assert.Equal(ListChangeKind.ItemRemove, changes[0].Kind);
        Assert.Equal("a", changes[0].ItemSignature);
        Assert.Equal(ListChangeKind.ItemAdd, changes[1].Kind);
        Assert.Equal("b", changes[1].ItemSignature);
    }

    [Fact]
    public void Emptying_a_group_removes_only_its_items()
    {
        var changes = Patch([Group("today", "a", "b")], [Group("today")]);
        Assert.Equal(2, changes.Count);
        Assert.All(changes, change => Assert.Equal(ListChangeKind.ItemRemove, change.Kind));
    }
}
