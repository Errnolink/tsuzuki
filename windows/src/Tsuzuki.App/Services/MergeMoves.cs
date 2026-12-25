using Tsuzuki.App.Reader;
using Tsuzuki.Core;
using Tsuzuki.Presentation;

namespace Tsuzuki.App;

public static class MergeMoves
{
    public static Task FinishAsync(Engine engine) => Log.Guard("merge-moves", () => engine.MergedTitles.DrainAsync(MoveAsync, ForgetAsync));

    public static Task MoveAsync(long from, long to) => OnWindowAsync(moves => moves.Move(from, to));

    public static Task ForgetAsync(long from) => OnWindowAsync(moves => moves.Forget(from));

    private static async Task OnWindowAsync(Action<TitleNumberMoves> work)
    {
        var profiles = await ReaderPage.ProfilesAsync();
        var done = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var queued = App.MainWindow.DispatcherQueue.TryEnqueue(() =>
        {
            try
            {
                work(new TitleNumberMoves(Services.Settings, profiles));
                done.SetResult();
            }
            catch (Exception e)
            {
                done.SetException(e);
            }
        });
        if (!queued)
        {
            throw new InvalidOperationException("The window is closing.");
        }
        await done.Task;
    }
}
