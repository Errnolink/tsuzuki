using Microsoft.UI.Dispatching;
using Tsuzuki.App.Design;
using Tsuzuki.Core;
using Tsuzuki.Presentation;

namespace Tsuzuki.App;

public static class MergeUpdates
{
    private static readonly TimeSpan LookAgain = TimeSpan.FromSeconds(2);
    private static MergeUpdateViewModel? view;
    private static DispatcherQueueTimer? timer;
    private static bool asking;

    public static event Action? Changed;

    public static bool Running => view?.Running == true;

    public static Task<string?> RowAsync() => view?.RowAsync() ?? Task.FromResult<string?>(null);

    public static void Start(MainWindow window, Engine engine)
    {
        view = new MergeUpdateViewModel(engine.MergeUpdate, engine.Library, Services.Settings, MergeMoves.MoveAsync, MergeMoves.ForgetAsync);
        engine.MergeUpdate.Changed += () => window.DispatcherQueue.TryEnqueue(() => Changed?.Invoke());
        Changed?.Invoke();
        if (!DevHarness.Active)
        {
            _ = Log.Guard("merge-update-start", () => AskWhenFreeAsync(window));
        }
    }

    public static async Task AskAsync()
    {
        if (view is not { Running: false } update || asking)
        {
            return;
        }
        asking = true;
        try
        {
            if (!await Dialogs.ConfirmAsync(MergeUpdateViewModel.Question, MergeUpdateViewModel.Explanation + "\n\n" + MergeUpdateViewModel.OtherDevices,
                    MergeUpdateViewModel.Yes, MergeUpdateViewModel.No))
            {
                update.Decline();
                return;
            }
        }
        finally
        {
            asking = false;
        }
        var (notice, error) = await update.RunAsync();
        if (error is not null)
        {
            Log.Error("merge-update", error);
        }
        if (notice is not null)
        {
            Toasts.Show(notice.Title, notice.Body, notice.Failed ? Icons.Alert : Icons.CircleCheck);
        }
    }

    private static async Task AskWhenFreeAsync(MainWindow window)
    {
        if (!await view!.ShouldAskAsync())
        {
            return;
        }
        timer = window.DispatcherQueue.CreateTimer();
        timer.Interval = LookAgain;
        timer.Tick += (_, _) => _ = Log.Guard("merge-update-ask", async () =>
        {
            if (!window.AppWindow.IsVisible || window.SheetOpen || window.PaletteOpen || Ui.ReaderOpen || Dialogs.Open)
            {
                return;
            }
            timer.Stop();
            if (await view.ShouldAskAsync())
            {
                await AskAsync();
            }
        });
        timer.Start();
    }
}
