using Tsuzuki.Presentation;
using Xunit;

namespace Tsuzuki.Presentation.Tests;

public sealed class ToastQueueTests
{
    [Fact]
    public void A_fourth_toast_evicts_the_oldest_and_keeps_the_recent_three()
    {
        var queue = new ToastQueue();
        var first = queue.Enqueue("a", 5000).Entry;
        var second = queue.Enqueue("b", 5000).Entry;
        var third = queue.Enqueue("c", 5000).Entry;
        var (fourth, evicted) = queue.Enqueue("d", 5000);
        Assert.Same(first, evicted);
        Assert.Equal([second, third, fourth], queue.Entries);
    }

    [Fact]
    public void The_same_key_replaces_in_place_and_does_not_evict()
    {
        var expired = new List<ToastEntry>();
        var queue = new ToastQueue();
        queue.Expired += expired.Add;
        var first = queue.Enqueue("a", 5000).Entry;
        queue.Tick(4000);
        var (again, evicted) = queue.Enqueue("a", 5000);
        Assert.Same(first, again);
        Assert.Null(evicted);
        queue.Tick(2000);
        Assert.Empty(expired);
        Assert.Equal(["a"], queue.Entries.Select(e => e.Key));
        queue.Tick(3500);
        Assert.Equal(["a"], expired.Select(e => e.Key));
        Assert.Empty(queue.Entries);
    }

    [Fact]
    public void Hovering_pauses_only_that_toasts_timer()
    {
        var expired = new List<ToastEntry>();
        var queue = new ToastQueue();
        queue.Expired += expired.Add;
        var first = queue.Enqueue("a", 5000).Entry;
        var second = queue.Enqueue("b", 5000).Entry;
        queue.Tick(1000);
        queue.Pause(second);
        queue.Tick(6000);
        Assert.Equal([first], expired);
        Assert.Equal([second], queue.Entries);
        queue.Resume(second, 5000);
        queue.Tick(6000);
        Assert.Equal([first, second], expired);
        Assert.Empty(queue.Entries);
    }

    [Fact]
    public void An_unkeyed_toast_is_tracked_without_colliding_with_keyed_ones()
    {
        var queue = new ToastQueue();
        _ = queue.Enqueue(null, 5000);
        var (again, evicted) = queue.Enqueue(null, 5000);
        Assert.NotSame(queue.Entries[0], again);
        Assert.Null(evicted);
        Assert.Equal(2, queue.Entries.Count);
    }

    [Fact]
    public void A_manual_removal_frees_the_capacity_slot()
    {
        var queue = new ToastQueue();
        var first = queue.Enqueue("a", 5000).Entry;
        var second = queue.Enqueue("b", 5000).Entry;
        var third = queue.Enqueue("c", 5000).Entry;
        queue.Remove(first);
        var (fourth, evicted) = queue.Enqueue("d", 5000);
        Assert.Null(evicted);
        Assert.Equal([second, third, fourth], queue.Entries);
    }
}
