namespace Tsuzuki.Core.Sources;

public sealed class SiteBusyException(string message, DateTimeOffset until) : HttpRequestException(message)
{
    public DateTimeOffset Until { get; } = until;
}

public sealed class SitePace
{
    private static readonly TimeSpan LongestWait = TimeSpan.FromSeconds(90);

    private readonly string site;
    private readonly TimeProvider time;
    private readonly PaceRule rule;
    private readonly long origin;
    private readonly object gate = new();
    private readonly List<Waiter> line = [];
    private long tickets;
    private TimeSpan blockedUntil = TimeSpan.Zero;
    private TimeSpan? wakeAt;
    private ITimer? timer;

    public SitePace(string site, PaceRule rule, TimeProvider? clock = null)
    {
        this.site = site;
        this.rule = rule;
        time = clock ?? TimeProvider.System;
        origin = time.GetTimestamp();
    }

    public Turn NextTurn(PaceRule? also = null) => new(this, also, RequestOrder.InBackground, Interlocked.Increment(ref tickets));

    public SiteBusyException Pause(TimeSpan duration)
    {
        lock (gate)
        {
            var now = Now();
            if (now + duration > blockedUntil)
            {
                blockedUntil = now + duration;
            }
            Advance();
            return Busy(now);
        }
    }

    private Task EnterAsync(Turn turn, CancellationToken ct)
    {
        if (ct.IsCancellationRequested)
        {
            return Task.FromCanceled(ct);
        }
        var waiter = new Waiter(turn);
        lock (gate)
        {
            var at = line.FindIndex(w => turn.Before(w.Turn));
            line.Insert(at < 0 ? line.Count : at, waiter);
            Advance();
        }
        return waiter.Granted.Task.IsCompleted ? waiter.Granted.Task : LeaveOnCancelAsync(waiter, ct);
    }

    private async Task LeaveOnCancelAsync(Waiter waiter, CancellationToken ct)
    {
        using var leave = ct.Register(() =>
        {
            lock (gate)
            {
                if (line.Remove(waiter))
                {
                    waiter.Granted.TrySetCanceled(ct);
                }
            }
        });
        await waiter.Granted.Task.ConfigureAwait(false);
    }

    private void Advance()
    {
        var now = Now();
        if (blockedUntil > now + LongestWait)
        {
            foreach (var waiter in line)
            {
                waiter.Granted.TrySetException(Busy(now));
            }
            line.Clear();
        }
        TimeSpan? next = null;
        for (var i = 0; i < line.Count;)
        {
            var waiter = line[i];
            var free = FreeAt(waiter.Turn);
            if (free > now)
            {
                next = next < free ? next : free;
                i++;
                continue;
            }
            line.RemoveAt(i);
            rule.Take(now);
            waiter.Turn.Also?.Take(now);
            waiter.Granted.TrySetResult();
        }
        WakeAt(next, now);
    }

    private TimeSpan FreeAt(Turn turn)
    {
        var free = rule.FreeAt(turn.Background);
        if (turn.Also?.FreeAt(turn.Background) is { } also && also > free)
        {
            free = also;
        }
        return blockedUntil > free ? blockedUntil : free;
    }

    private void WakeAt(TimeSpan? next, TimeSpan now)
    {
        if (next == wakeAt)
        {
            return;
        }
        timer?.Dispose();
        timer = null;
        wakeAt = next;
        if (next is { } at)
        {
            timer = time.CreateTimer(_ => Wake(at), null, TimeSpan.FromMilliseconds(Math.Ceiling((at - now).TotalMilliseconds)), Timeout.InfiniteTimeSpan);
        }
    }

    private void Wake(TimeSpan at)
    {
        lock (gate)
        {
            if (wakeAt == at)
            {
                wakeAt = null;
                Advance();
            }
        }
    }

    private TimeSpan Now() => time.GetElapsedTime(origin);

    private SiteBusyException Busy(TimeSpan now) =>
        new(site + " asked for a pause. Tsuzuki tries again later.", time.GetUtcNow() + (blockedUntil - now));

    public sealed class Turn
    {
        private readonly SitePace pace;
        private readonly long ticket;

        internal Turn(SitePace pace, PaceRule? also, bool background, long ticket)
        {
            this.pace = pace;
            Also = also;
            Background = background;
            this.ticket = ticket;
        }

        internal PaceRule? Also { get; }

        internal bool Background { get; }

        internal bool Before(Turn other) => Background == other.Background ? ticket < other.ticket : !Background;

        public Task WaitAsync(CancellationToken ct = default) => pace.EnterAsync(this, ct);

        public SiteBusyException Pause(TimeSpan duration) => pace.Pause(duration);
    }

    private sealed class Waiter(Turn turn)
    {
        public Turn Turn { get; } = turn;

        public TaskCompletionSource Granted { get; } = new(TaskCreationOptions.RunContinuationsAsynchronously);
    }
}
