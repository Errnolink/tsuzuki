using Tsuzuki.Core.Backup;

namespace Tsuzuki.Core.Storage;

public enum MergeUpdateOutcome { Done, DownloadsQueued, NoBackup, Stopped, Unfinished, AlreadyRunning }

public sealed record MergeUpdateResult(MergeUpdateOutcome Outcome, int Updated = 0, int Kept = 0, Exception? Error = null);

public sealed record MergeUpdateProgress(int Done, int Total);

public sealed class MergeUpdate(LibraryDatabase db, MergeStore merges, IBackupService backups, IBackupTarget folder, Func<bool> downloadsQueued)
{
    private readonly Lock gate = new();
    private CancellationTokenSource? stop;
    private Task running = Task.CompletedTask;

    public MergeUpdateProgress? Progress { get; private set; }

    public event Action? Changed;

    public async Task<int> LeftAsync(CancellationToken ct = default) => (await merges.OldTitlesAsync(ct).ConfigureAwait(false)).Count;

    public Task<MergeUpdateResult> RunAsync(Func<long, long, Task> move, Func<long, Task>? forget = null)
    {
        lock (gate)
        {
            if (stop is not null) return Task.FromResult(new MergeUpdateResult(MergeUpdateOutcome.AlreadyRunning));
            if (downloadsQueued()) return Task.FromResult(new MergeUpdateResult(MergeUpdateOutcome.DownloadsQueued));
            stop = new();
            var token = stop.Token;
            var run = Task.Run(() => RunCoreAsync(move, forget, token));
            running = run;
            return run;
        }
    }

    public async Task StopAsync()
    {
        Task last;
        lock (gate)
        {
            stop?.Cancel();
            last = running;
        }
        await last.ConfigureAwait(ConfigureAwaitOptions.SuppressThrowing);
    }

    private async Task<MergeUpdateResult> RunCoreAsync(Func<long, long, Task> move, Func<long, Task>? forget, CancellationToken ct)
    {
        var (updated, kept) = (0, 0);
        MergeConversionRunner? runner = null;
        try
        {
            var shown = (await merges.OldTitlesAsync(ct).ConfigureAwait(false)).ToHashSet();
            Report(new(0, shown.Count));
            runner = new MergeConversionRunner(db, merges, backups, new KeptBackups(folder), move, forget)
            {
                Ready = db.Activity.WhenIdleAsync,
                Finished = (id, converted) =>
                {
                    if (!shown.Contains(id)) return;
                    if (converted) updated++;
                    else kept++;
                    Report(new(updated + kept, shown.Count));
                },
            };
            using var batch = merges.BeginBatch();
            var report = await runner.RunAsync(ct).ConfigureAwait(false);
            return new(report.Stopped ? MergeUpdateOutcome.Stopped : MergeUpdateOutcome.Done, updated, kept);
        }
        catch (OperationCanceledException) when (ct.IsCancellationRequested)
        {
            return new(MergeUpdateOutcome.Stopped, updated, kept);
        }
        catch (Exception e) when (runner is { BackupFailed: true } && updated == 0)
        {
            return new(MergeUpdateOutcome.NoBackup, Error: e);
        }
        catch (Exception e)
        {
            return new(MergeUpdateOutcome.Unfinished, updated, kept, e);
        }
        finally
        {
            lock (gate)
            {
                stop?.Dispose();
                stop = null;
            }
            Report(null);
        }
    }

    private void Report(MergeUpdateProgress? progress)
    {
        Progress = progress;
        Changed?.Invoke();
    }
}
