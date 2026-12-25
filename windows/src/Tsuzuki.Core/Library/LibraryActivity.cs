namespace Tsuzuki.Core.Library;

public sealed class LibraryActivity
{
    private readonly Lock gate = new();
    private int running;
    private TaskCompletionSource idle = Finished();

    public bool Busy
    {
        get
        {
            lock (gate) return running > 0;
        }
    }

    public IDisposable Enter()
    {
        lock (gate)
        {
            if (running++ == 0) idle = new(TaskCreationOptions.RunContinuationsAsynchronously);
        }
        return new Visit(this);
    }

    public async Task WhenIdleAsync(CancellationToken ct = default)
    {
        while (true)
        {
            Task wait;
            lock (gate)
            {
                if (running == 0) return;
                wait = idle.Task;
            }
            await wait.WaitAsync(ct).ConfigureAwait(false);
        }
    }

    private void Leave()
    {
        lock (gate)
        {
            if (--running == 0) idle.SetResult();
        }
    }

    private static TaskCompletionSource Finished()
    {
        var done = new TaskCompletionSource();
        done.SetResult();
        return done;
    }

    private sealed class Visit(LibraryActivity owner) : IDisposable
    {
        private int left;

        public void Dispose()
        {
            if (Interlocked.Exchange(ref left, 1) == 0) owner.Leave();
        }
    }
}
