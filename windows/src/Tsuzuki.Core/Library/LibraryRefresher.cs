using Tsuzuki.Core.Sources;

namespace Tsuzuki.Core.Library;

public sealed record UpdateRunResult(int Checked, int NewChapters, int Failed, IReadOnlyList<string> Titles);

public sealed class LibraryRefresher(ILibraryStore store, ISourceRegistry sources, LibraryActivity? activity = null)
{
    public const long MergedSourceId = 6969;

    private readonly Lock gate = new();
    private Task<UpdateRunResult>? running;
    private readonly SemaphoreSlim refreshGate = new(1, 1);

    public async Task<ChapterSyncResult?> RefreshAsync(long mangaId, bool includeDetails, CancellationToken ct = default)
    {
        using var busy = activity?.Enter();
        var manga = await store.GetMangaAsync(mangaId, ct).ConfigureAwait(false);
        if (manga is null)
        {
            return null;
        }
        if (store is IMergedListings merged && await merged.GetListingsAsync(mangaId, ct).ConfigureAwait(false) is { } listings)
        {
            return await RefreshListingsAsync(listings, includeDetails, ct).ConfigureAwait(false);
        }
        if (manga.Source != MergedSourceId)
        {
            return await RefreshSingleAsync(manga, includeDetails, ct).ConfigureAwait(false);
        }
        var children = new List<MergedListing>();
        foreach (var child in manga.MergedRefs)
        {
            if (!sources.IsReadable(child.Source)) continue;
            var id = await store.FindMangaIdAsync(child.Source, child.Url, ct).ConfigureAwait(false);
            if (id is not null && await store.GetMangaAsync(id.Value, ct).ConfigureAwait(false) is { } details)
            {
                children.Add(new MergedListing(id, child.Source, child.Url, details.Title, child.IsInfoManga));
            }
        }
        return await RefreshListingsAsync(children, includeDetails, ct).ConfigureAwait(false);
    }

    private async Task<ChapterSyncResult?> RefreshListingsAsync(IReadOnlyList<MergedListing> listings, bool includeDetails, CancellationToken ct)
    {
        ChapterSyncResult? sum = null;
        Exception? failure = null;
        foreach (var listing in listings)
        {
            ct.ThrowIfCancellationRequested();
            if (!sources.IsReadable(listing.Source) || sources.Get(listing.Source) is not { } source) continue;
            var (id, title) = (listing.ListingId, listing.Title);
            IReadOnlyList<SChapter> chapters;
            try
            {
                if (id is null || (includeDetails && listing.IsInfoManga))
                {
                    var details = await source.GetMangaDetailsAsync(listing.Url, ct).ConfigureAwait(false);
                    id = await store.UpsertFromSourceAsync(listing.Source, details with { Url = listing.Url }, ct).ConfigureAwait(false);
                    if (details.Title.Length > 0) title = details.Title;
                }
                chapters = await source.GetChapterListAsync(listing.Url, ct).ConfigureAwait(false);
                if (chapters.Count == 0 && (await store.GetChaptersAsync(id.Value, ct).ConfigureAwait(false)).Any(c => c.OwnerMangaId == id))
                {
                    throw new InvalidOperationException($"{source.Name} returned no chapters for {title}; keeping the chapters already in the library.");
                }
            }
            catch (Exception e) when (!ct.IsCancellationRequested && e is HttpRequestException or IOException or InvalidDataException
                or InvalidOperationException or Extensions.ExtensionHostException or System.Text.Json.JsonException
                or TimeoutException or OperationCanceledException)
            {
                failure ??= e;
                continue;
            }
            var result = await store.SyncChaptersFromSourceAsync(id.Value, ChapterRecognition.PrepareForSync(title, chapters), ct).ConfigureAwait(false);
            sum = sum is null ? result : new ChapterSyncResult(sum.Added + result.Added, sum.Updated + result.Updated, sum.Removed + result.Removed);
        }
        if (sum is null && failure is not null) System.Runtime.ExceptionServices.ExceptionDispatchInfo.Throw(failure);
        return sum;
    }

    private async Task<ChapterSyncResult?> RefreshSingleAsync(MangaDetails manga, bool includeDetails, CancellationToken ct)
    {
        var source = sources.Get(manga.Source);
        if (source is null)
        {
            return null;
        }
        if (includeDetails)
        {
            var details = await source.GetMangaDetailsAsync(manga.Url, ct).ConfigureAwait(false);
            await store.UpsertFromSourceAsync(manga.Source, details with { Url = manga.Url }, ct).ConfigureAwait(false);
        }
        var chapters = await source.GetChapterListAsync(manga.Url, ct).ConfigureAwait(false);
        if (chapters.Count == 0 && (await store.GetChaptersAsync(manga.MangaId, ct).ConfigureAwait(false)).Count > 0)
        {
            throw new InvalidOperationException($"{source.Name} returned no chapters for {manga.Title}; keeping the chapters already in the library.");
        }
        return await store.SyncChaptersFromSourceAsync(manga.MangaId, ChapterRecognition.PrepareForSync(manga.Title, chapters), ct).ConfigureAwait(false);
    }

    public async Task<long> AddToLibraryAsync(long sourceId, SManga manga, CancellationToken ct = default)
    {
        var id = await store.UpsertFromSourceAsync(sourceId, manga, ct).ConfigureAwait(false);
        await store.SetFavoriteAsync(id, true, ct).ConfigureAwait(false);
        return id;
    }

    public async Task<ChapterSyncResult?> RefreshQueuedAsync(long mangaId, CancellationToken ct = default)
    {
        await refreshGate.WaitAsync(ct).ConfigureAwait(false);
        try
        {
            return await RefreshAsync(mangaId, includeDetails: false, ct).ConfigureAwait(false);
        }
        finally
        {
            refreshGate.Release();
        }
    }

    /// <summary>Checks the whole library. A second caller gets the result of the check already running.</summary>
    public Task<UpdateRunResult> RefreshLibraryAsync(IProgress<(int Done, int Total)>? progress = null, CancellationToken ct = default)
    {
        lock (gate)
        {
            return running is { IsCompleted: false } ? running : running = Task.Run(() => CheckLibraryAsync(progress, ct), ct);
        }
    }

    private async Task<UpdateRunResult> CheckLibraryAsync(IProgress<(int Done, int Total)>? progress, CancellationToken ct)
    {
        using var busy = activity?.Enter();
        using var order = RequestOrder.Background();
        var library = await store.GetLibraryAsync(ct).ConfigureAwait(false);
        var targets = library.Where(e => e.Readable || e.IsMerged).ToList();
        var done = 0;
        var added = 0;
        var failed = 0;
        var titles = new System.Collections.Concurrent.ConcurrentBag<string>();
        using (store.BeginBatch())
        {
            await Parallel.ForEachAsync(targets, new ParallelOptions { MaxDegreeOfParallelism = 2, CancellationToken = ct }, async (entry, token) =>
            {
                try
                {
                    var result = await RefreshAsync(entry.MangaId, includeDetails: false, token).ConfigureAwait(false);
                    if (result is { Added: > 0 })
                    {
                        titles.Add(entry.Title);
                        Interlocked.Add(ref added, result.Added);
                    }
                }
                catch (Exception) when (!token.IsCancellationRequested)
                {
                    Interlocked.Increment(ref failed);
                }
                progress?.Report((Interlocked.Increment(ref done), targets.Count));
            }).ConfigureAwait(false);
        }
        return new UpdateRunResult(targets.Count, added, failed, [.. titles.Order(StringComparer.CurrentCultureIgnoreCase)]);
    }
}
