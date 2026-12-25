using Tsuzuki.Core.Sources;

namespace Tsuzuki.Presentation;

public enum SourceAnswerState
{
    Found,
    Nothing,
    Failed,
}

public sealed record SourceAnswer(ISource Source, SourceAnswerState State, IReadOnlyList<SManga> Mangas);

public sealed class GlobalSearch(int atOnce = 4, TimeSpan? patience = null) : IDisposable
{
    private readonly TimeSpan patience = patience ?? TimeSpan.FromSeconds(20);
    private CancellationTokenSource? running;

    public async Task<bool> RunAsync(string text, IReadOnlyList<ISource> sources, Action<SourceAnswer> answered)
    {
        running?.Cancel();
        var mine = running = new CancellationTokenSource();
        var token = mine.Token;
        using var slots = new SemaphoreSlim(atOnce);
        var asking = sources.Select(source => AskAsync(source, text, slots, token)).ToList();
        while (asking.Count > 0)
        {
            var done = await Task.WhenAny(asking);
            asking.Remove(done);
            var answer = await done;
            if (answer is not null && !token.IsCancellationRequested)
            {
                answered(answer);
            }
        }
        return !token.IsCancellationRequested;
    }

    public void Dispose() => running?.Cancel();

    private async Task<SourceAnswer?> AskAsync(ISource source, string text, SemaphoreSlim slots, CancellationToken token)
    {
        try
        {
            await slots.WaitAsync(token);
        }
        catch (OperationCanceledException)
        {
            return null;
        }
        try
        {
            using var limit = CancellationTokenSource.CreateLinkedTokenSource(token);
            limit.CancelAfter(patience);
            var page = await source.SearchAsync(SearchQuery.ForText(text), 1, limit.Token).WaitAsync(limit.Token);
            var mangas = page.Mangas.DistinctBy(m => m.Url).ToList();
            return new SourceAnswer(source, mangas.Count > 0 ? SourceAnswerState.Found : SourceAnswerState.Nothing, mangas);
        }
        catch (Exception) when (token.IsCancellationRequested)
        {
            return null;
        }
        catch (Exception)
        {
            return new SourceAnswer(source, SourceAnswerState.Failed, []);
        }
        finally
        {
            slots.Release();
        }
    }
}
