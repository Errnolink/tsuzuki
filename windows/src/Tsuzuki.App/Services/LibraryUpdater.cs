using Microsoft.UI.Dispatching;
using Tsuzuki.App.Design;
using Tsuzuki.Core.Library;
using Tsuzuki.Presentation;

namespace Tsuzuki.App;

public static class LibraryUpdater
{
    private static readonly TimeSpan FirstLook = TimeSpan.FromMinutes(2);
    private static readonly TimeSpan LookAgain = TimeSpan.FromMinutes(10);
    private static readonly TimeSpan AfterFailure = TimeSpan.FromHours(1);
    private static DispatcherQueueTimer? timer;
    private static DateTimeOffset notBefore;
    private static int asked;
    private static int waiting;

    public static event Action<UpdateRunResult>? FoundInBackground;

    public static void Start(DispatcherQueue queue)
    {
        timer = queue.CreateTimer();
        timer.Interval = FirstLook;
        timer.Tick += (_, _) =>
        {
            timer.Interval = LookAgain;
            _ = Log.Guard("library-check", RunIfDueAsync);
        };
        timer.Start();
    }

    public static async Task CheckNowAsync(IProgress<(int Done, int Total)>? progress = null)
    {
        asked++;
        waiting++;
        try
        {
            var (title, body, failed) = LibraryCheckText.For(await RunAsync(progress));
            Toasts.Show(title, body, failed ? Icons.Alert : Icons.Sparkles);
        }
        finally
        {
            waiting--;
        }
    }

    private static async Task<UpdateRunResult> RunAsync(IProgress<(int Done, int Total)>? progress = null)
    {
        if (Services.Engine is not { } engine)
        {
            return new UpdateRunResult(0, 0, 0, []);
        }
        var result = await engine.Refresher.RefreshLibraryAsync(progress);
        if (result.Checked > result.Failed)
        {
            Services.Settings.LastLibraryCheck = DateTimeOffset.Now;
            Services.Settings.Save();
        }
        else if (result.Failed > 0)
        {
            notBefore = DateTimeOffset.Now + AfterFailure;
        }
        return result;
    }

    private static async Task RunIfDueAsync()
    {
        var settings = Services.Settings;
        var now = DateTimeOffset.Now;
        if (waiting > 0 || now < notBefore || !UpdateSchedule.Due(now, settings.LastLibraryCheck, settings.LibraryCheckHours, AppHost.CanDownloadQuietly()))
        {
            return;
        }
        var before = asked;
        var result = await RunAsync();
        if (result.NewChapters > 0 && asked == before)
        {
            FoundInBackground?.Invoke(result);
        }
    }
}
