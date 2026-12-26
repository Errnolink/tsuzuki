using Microsoft.UI.Dispatching;
using Tsuzuki.App.Design;
using Tsuzuki.Core.Updates;
using Velopack;

namespace Tsuzuki.App;

public enum UpdateCheck
{
    NotInstalled,
    UpToDate,
    Ready,
    Failed,
    DownloadFailed,
}

public static class AppUpdates
{
    private static DispatcherQueueTimer? timer;
    private static UpdateManager? manager;
    private static Task<UpdateCheck>? running;
    private static UpdateInfo? downloading;
    private static int percent;
    private static bool asked;

    public static void Start(MainWindow window)
    {
        timer = window.DispatcherQueue.CreateTimer();
        timer.Interval = TimeSpan.FromHours(24);
        timer.IsRepeating = true;
        timer.Tick += (_, _) => CheckAutomatically();
        timer.Start();
        CheckAutomatically();
    }

    private static void CheckAutomatically()
    {
        if (Services.Settings.CheckForUpdates)
        {
            _ = CheckAsync();
        }
    }

    public static Task<UpdateCheck> CheckAsync() =>
        running is { IsCompleted: false } inFlight ? inFlight : running = RunAsync();

    public static async Task CheckNowAsync()
    {
        asked = true;
        if (downloading is not null)
        {
            ShowDownload();
        }
        var result = await CheckAsync();
        asked = false;
        if (result != UpdateCheck.Ready)
        {
            AppInfoBars.Dismiss("update");
        }
        switch (result)
        {
            case UpdateCheck.UpToDate:
                Toasts.Show("You're up to date", $"Tsuzuki {manager?.CurrentVersion} is the newest Windows build.", Icons.CircleCheck);
                break;
            case UpdateCheck.NotInstalled:
                Toasts.Show("Updates need the installed app", "Install Tsuzuki with its setup file to get updates.", Icons.Download);
                break;
            case UpdateCheck.Failed:
                Toasts.Show("Could not check for updates", "GitHub could not be reached. Try again later.", Icons.Download);
                break;
            case UpdateCheck.DownloadFailed:
                Toasts.Show("Could not download the update", "Check your connection, then try again.", Icons.Download);
                break;
        }
    }

    private static async Task<UpdateCheck> RunAsync()
    {
        if (DevHarness.Active)
        {
            return UpdateCheck.NotInstalled;
        }
        try
        {
            manager ??= new UpdateManager(new WindowsUpdateSource(), new UpdateOptions { ExplicitChannel = Tsuzuki.Core.AppIdentity.UpdateChannel });
            if (!manager.IsInstalled)
            {
                return UpdateCheck.NotInstalled;
            }
            if (manager.UpdatePendingRestart is { } pending)
            {
                Offer(pending.Version);
                return UpdateCheck.Ready;
            }
            var update = await manager.CheckForUpdatesAsync();
            if (update is null)
            {
                return UpdateCheck.UpToDate;
            }
            percent = 0;
            downloading = update;
            if (asked)
            {
                ShowDownload();
            }
            var ui = DispatcherQueue.GetForCurrentThread();
            await manager.DownloadUpdatesAsync(update, value => ui.TryEnqueue(() =>
            {
                percent = value;
                if (asked && downloading == update)
                {
                    AppInfoBars.SetMessage("update", Progress(update));
                }
            }));
            Offer(update.TargetFullRelease.Version);
            return UpdateCheck.Ready;
        }
        catch (Exception e)
        {
            Log.Error("updates", e);
            return downloading is null ? UpdateCheck.Failed : UpdateCheck.DownloadFailed;
        }
        finally
        {
            downloading = null;
        }
    }

    private static void ShowDownload()
    {
        if (downloading is not { } update)
        {
            return;
        }
        AppInfoBars.Show("update", Microsoft.UI.Xaml.Controls.InfoBarSeverity.Informational,
            $"Downloading Tsuzuki {update.TargetFullRelease.Version}",
            Progress(update));
    }

    private static string Progress(UpdateInfo update)
    {
        var done = update.DeltasToTarget.Length == 0 ? $"{percent}% of {update.TargetFullRelease.Size / 1_000_000} MB" : $"{percent}%";
        return $"{done}. You can keep reading; a restart button appears here when it's done.";
    }

    private static void Offer(SemanticVersion version)
    {
        AppInfoBars.Show("update", Microsoft.UI.Xaml.Controls.InfoBarSeverity.Informational,
            $"Tsuzuki {version} available",
            "It's downloaded. Restart when you're ready; your library and reading place are kept.",
            "Restart to update", () => _ = Log.Guard("update-restart", RestartAsync));
    }

    private static async Task RestartAsync()
    {
        if (manager is not { IsInstalled: true } updates)
        {
            return;
        }
        var asset = updates.UpdatePendingRestart;
        if (asset is null)
        {
            return;
        }
        await AppHost.PrepareExitAsync();
        try
        {
            updates.ApplyUpdatesAndRestart(asset);
        }
        catch (Exception e)
        {
            Log.Error("update apply", e);
            await Dialogs.ConfirmAsync("The update couldn't be installed", "Tsuzuki will close now. Open it again to keep reading; the update will be offered again.", "Close Tsuzuki");
            Microsoft.UI.Xaml.Application.Current.Exit();
        }
    }
}
