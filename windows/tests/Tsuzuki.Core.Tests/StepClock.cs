using System.Diagnostics;
using Xunit;

namespace Tsuzuki.Core.Tests;

internal sealed class StepClock : TimeProvider
{
    private readonly object gate = new();
    private readonly List<Timer> timers = [];
    private DateTimeOffset now = new(2026, 1, 10, 12, 0, 0, TimeSpan.Zero);
    private long touched;

    public override long TimestampFrequency => TimeSpan.TicksPerSecond;

    public override DateTimeOffset GetUtcNow()
    {
        lock (gate) return now;
    }

    public override long GetTimestamp() => GetUtcNow().UtcTicks;

    public void Touch() => Interlocked.Increment(ref touched);

    public void Advance(TimeSpan by)
    {
        List<Timer> due;
        lock (gate)
        {
            now += by;
            due = [.. timers.Where(t => t.At <= now)];
            timers.RemoveAll(due.Contains);
        }
        Touch();
        due.ForEach(t => t.Fire());
    }

    public async Task RunAsync(Task work)
    {
        await RunUntilAsync(() => work.IsCompleted);
        await work;
    }

    public async Task RunUntilAsync(Func<bool> done)
    {
        var patience = Stopwatch.StartNew();
        while (true)
        {
            Assert.True(patience.Elapsed < TimeSpan.FromSeconds(20), "the work never finished");
            await SettleAsync();
            if (done())
            {
                return;
            }
            TimeSpan step;
            lock (gate)
            {
                if (timers.Count == 0)
                {
                    continue;
                }
                step = timers.Min(t => t.At) - now;
            }
            Advance(step);
        }
    }

    public static Task WhileItStandsAsync(Task work) => work.WaitAsync(TimeSpan.FromSeconds(10));

    public async Task SettleAsync()
    {
        var quiet = 0;
        var seen = Interlocked.Read(ref touched);
        while (quiet < 5)
        {
            await Task.Delay(2, CancellationToken.None);
            var latest = Interlocked.Read(ref touched);
            quiet = latest == seen && ThreadPool.PendingWorkItemCount == 0 ? quiet + 1 : 0;
            seen = latest;
        }
    }

    public override ITimer CreateTimer(TimerCallback callback, object? state, TimeSpan dueTime, TimeSpan period)
    {
        Touch();
        lock (gate)
        {
            var timer = new Timer(this, callback, state, dueTime == Timeout.InfiniteTimeSpan ? DateTimeOffset.MaxValue : now + dueTime);
            if (dueTime != Timeout.InfiniteTimeSpan)
            {
                timers.Add(timer);
            }
            return timer;
        }
    }

    private sealed class Timer(StepClock clock, TimerCallback callback, object? state, DateTimeOffset at) : ITimer
    {
        public DateTimeOffset At { get; private set; } = at;

        public void Fire() => callback(state);

        public bool Change(TimeSpan dueTime, TimeSpan period)
        {
            lock (clock.gate)
            {
                clock.timers.Remove(this);
                if (dueTime != Timeout.InfiniteTimeSpan)
                {
                    At = clock.now + dueTime;
                    clock.timers.Add(this);
                }
            }
            return true;
        }

        public void Dispose()
        {
            lock (clock.gate) clock.timers.Remove(this);
        }

        public ValueTask DisposeAsync()
        {
            Dispose();
            return ValueTask.CompletedTask;
        }
    }
}
