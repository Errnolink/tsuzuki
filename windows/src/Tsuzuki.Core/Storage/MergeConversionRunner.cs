using Tsuzuki.Core.Backup;
using Tsuzuki.Core.Merging.Graph;

namespace Tsuzuki.Core.Storage;

public sealed record MergeRefusal(long MangaId, string Title, string Reason);

public sealed record MergeRunReport(int Converted, IReadOnlyList<MergeRefusal> Refused, bool Stopped);

public sealed class MergeConversionRunner(LibraryDatabase db, MergeStore merges, IBackupService backups, IBackupTarget target,
    Func<long, long, Task> move, Func<long, Task>? forget = null)
{
    private readonly SemaphoreSlim gate = new(1, 1);

    internal Func<CancellationToken, Task> Ready { get; init; } = _ => Task.CompletedTask;

    internal Action<long, bool>? Finished { get; init; }

    internal bool BackupFailed { get; private set; }

    public Task<int> FinishAsync() => merges.DrainAsync(move, forget);

    public async Task<MergeRunReport> RunAsync(CancellationToken ct = default)
    {
        var converted = 0;
        var refused = new List<MergeRefusal>();
        if (!db.MergeStore) return new(0, refused, false);
        await gate.WaitAsync(CancellationToken.None).ConfigureAwait(false);
        try
        {
            await FinishAsync().ConfigureAwait(false);
            var candidates = await merges.CandidatesAsync(CancellationToken.None).ConfigureAwait(false);
            if (candidates.Count == 0) return new(0, refused, false);
            await Ready(ct).ConfigureAwait(false);
            var backup = await BackUpAsync(ct).ConfigureAwait(false);
            foreach (var parentId in candidates)
            {
                await Ready(ct).ConfigureAwait(false);
                ct.ThrowIfCancellationRequested();
                var title = await TitleAsync(parentId).ConfigureAwait(false);
                var reason = await ConvertAsync(parentId, backup).ConfigureAwait(false);
                if (reason == "backup")
                {
                    backup = await BackUpAsync(ct).ConfigureAwait(false);
                    reason = await ConvertAsync(parentId, backup).ConfigureAwait(false);
                }
                if (reason.Length == 0)
                {
                    converted++;
                    await FinishAsync().ConfigureAwait(false);
                }
                else if (reason != "retired") refused.Add(new(parentId, title, reason));
                Finished?.Invoke(parentId, reason.Length == 0);
            }
            return new(converted, refused, false);
        }
        catch (OperationCanceledException) when (ct.IsCancellationRequested)
        {
            return new(converted, refused, true);
        }
        finally
        {
            gate.Release();
        }
    }

    private async Task<string> ConvertAsync(long parentId, VerifiedBackup backup)
    {
        try
        {
            return (await merges.ConvertAsync(parentId, backup).ConfigureAwait(false)).Reason;
        }
        catch (MergeCheckFailedException failed)
        {
            return "check:" + failed.Message;
        }
    }

    private async Task<VerifiedBackup> BackUpAsync(CancellationToken ct)
    {
        var needed = await KeysAsync().ConfigureAwait(false);
        string? made = null;
        try
        {
            made = (await backups.CreateAsync(target, ct).ConfigureAwait(false)).Location;
            var backup = await VerifiedBackup.ReadAsync(made, ct).ConfigureAwait(false);
            needed.IntersectWith(await KeysAsync().ConfigureAwait(false));
            if (needed.Count(key => !backup.Holds(key)) is > 0 and var lacking) throw new InvalidDataException($"The backup lacks {lacking} of {needed.Count} titles.");
            return backup;
        }
        catch
        {
            if (made is not null) Discard(made);
            BackupFailed = true;
            throw;
        }
    }

    private static void Discard(string path)
    {
        try
        {
            File.Delete(path);
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException)
        {
        }
    }

    private Task<HashSet<OriginKey>> KeysAsync() => db.ReadAsync(conn => conn.Query("""
        SELECT source, url FROM manga
        WHERE favorite = 1 OR source = 6969 OR (source, url) IN (SELECT child_source, child_url FROM merged_ref)
           OR id IN (SELECT listing_id FROM merge_origin WHERE role <> 'detached')
        """).Select(row => new OriginKey(row.Long("source"), row.Text("url"))).ToHashSet());

    private Task<string> TitleAsync(long parentId) =>
        db.ReadAsync(conn => conn.Scalar<string>("SELECT title FROM manga WHERE id = $id", ("$id", parentId)) ?? "");
}
