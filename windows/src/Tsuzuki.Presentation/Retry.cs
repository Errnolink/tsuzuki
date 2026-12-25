namespace Tsuzuki.Presentation;

public static class Retry
{
    public static async Task<T> RunAsync<T>(Func<Task<T>> work, IReadOnlyList<TimeSpan> waits, Action<Exception> failed, CancellationToken ct = default)
    {
        for (var attempt = 0; ; attempt++)
        {
            try
            {
                return await work();
            }
            catch (Exception e) when (!ct.IsCancellationRequested)
            {
                failed(e);
                if (attempt == waits.Count)
                {
                    throw;
                }
            }
            await Task.Delay(waits[attempt], ct);
        }
    }
}
