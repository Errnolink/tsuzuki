using System.Collections.Concurrent;

namespace Tsuzuki.Presentation.Tests;

// Like the app's dispatcher: work posted here, and everything awaited from it, stays on one thread.
internal sealed class SerialUi : IUiThread, IDisposable
{
    private readonly BlockingCollection<Action> work = [];

    public SerialUi()
    {
        new Thread(() =>
        {
            SynchronizationContext.SetSynchronizationContext(new Context(this));
            foreach (var item in work.GetConsumingEnumerable())
            {
                item();
            }
        }) { IsBackground = true }.Start();
    }

    public void Post(Action action) => work.Add(action);

    public Task IdleAsync() => RunAsync(() => Task.CompletedTask);

    public Task RunAsync(Func<Task> action)
    {
        var done = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        Post(async () =>
        {
            try
            {
                await action();
                done.SetResult();
            }
            catch (Exception e)
            {
                done.SetException(e);
            }
        });
        return done.Task;
    }

    public void Dispose() => work.CompleteAdding();

    private sealed class Context(SerialUi ui) : SynchronizationContext
    {
        public override void Post(SendOrPostCallback d, object? state)
        {
            try
            {
                ui.work.Add(() => d(state));
            }
            catch (InvalidOperationException)
            {
                // The test ended while a reload was still in flight.
            }
        }

        public override SynchronizationContext CreateCopy() => this;
    }
}
