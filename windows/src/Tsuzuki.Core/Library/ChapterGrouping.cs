namespace Tsuzuki.Core.Library;

public sealed record ReadingStart(ChapterRow Copy, int Page, ChapterRow? LeftBehind);

public sealed record ChapterGroup(ChapterRow Primary, IReadOnlyList<ChapterRow> Alternates, bool Nested = false)
{
    public bool Read => Primary.Read || Alternates.Any(a => a.Read);
    public bool InProgress => Resume is not null;
    public bool Finished => Read && !InProgress;
    public ChapterRow? Resume
    {
        get
        {
            var latest = Copies.Where(c => !c.Read && c.LastPageRead > 0).OrderByDescending(c => c.LastReadAt).ThenByDescending(c => c.LastPageRead).FirstOrDefault();
            return latest is not null && Copies.All(c => !c.Read || c.LastReadAt < latest.LastReadAt) ? latest : null;
        }
    }
    public IEnumerable<ChapterRow> Copies => Alternates.Prepend(Primary);
    public long LastReadAt => Math.Max(Primary.LastReadAt, Alternates.Count == 0 ? 0 : Alternates.Max(a => a.LastReadAt));
    public double Number => Primary.ChapterNumber;

    public ReadingStart? Start(Func<ChapterRow, bool> canOpen)
    {
        var resume = Resume;
        var copy = new[] { resume, Primary }.OfType<ChapterRow>().Concat(Alternates).FirstOrDefault(canOpen);
        if (copy is null)
        {
            return null;
        }
        var page = copy.Read || (Read && resume is null) ? 0 : Math.Max(copy.LastPageRead, 0);
        return new ReadingStart(copy, page, resume is not null && resume != copy ? resume : null);
    }
}

public static class ChapterGrouping
{
    public static Func<long, string?>? PreferredFor { get; set; }

    public static IReadOnlyList<ChapterGroup> Group(IReadOnlyList<ChapterRow> rows, long mangaId = 0) =>
        Group(rows, mangaId, Tsuzuki.Core.Storage.MergeStoreSwitch.Enabled);

    internal static IReadOnlyList<ChapterGroup> Group(IReadOnlyList<ChapterRow> rows, long mangaId, bool byListing)
    {
        var preferred = mangaId == 0 ? null : PreferredFor?.Invoke(mangaId);
        var scanlatorCounts = rows
            .Where(r => !string.IsNullOrEmpty(r.Scanlator))
            .GroupBy(r => r.Scanlator!)
            .ToDictionary(g => g.Key, g => g.Count());
        var lastReadScanlator = rows
            .Where(r => r.LastReadAt > 0 && !string.IsNullOrEmpty(r.Scanlator))
            .OrderByDescending(r => r.LastReadAt)
            .Select(r => r.Scanlator)
            .FirstOrDefault();

        var groups = new List<ChapterGroup>();
        foreach (var bucket in rows.GroupBy(r => r.ChapterNumber >= 0 ? Math.Round(r.ChapterNumber, 3).ToString(System.Globalization.CultureInfo.InvariantCulture) : "u:" + (byListing ? r.OwnerMangaId + "|" : "") + r.Url))
        {
            var copies = bucket.ToList();
            var primary = copies
                .OrderByDescending(c => preferred is not null && c.Readable && string.Equals(c.Scanlator?.Trim(), preferred, StringComparison.OrdinalIgnoreCase) ? 1 : 0)
                .ThenByDescending(c => !c.Read && c.LastPageRead > 0 ? 1 : 0)
                .ThenByDescending(c => c.Readable ? 1 : 0)
                .ThenByDescending(c => lastReadScanlator is not null && c.Scanlator == lastReadScanlator ? 1 : 0)
                .ThenByDescending(c => c.Scanlator is not null && scanlatorCounts.TryGetValue(c.Scanlator, out var n) ? n : 0)
                .ThenByDescending(c => c.ExternalUrl is null ? 1 : 0)
                .ThenByDescending(c => c.DateUpload)
                .First();
            groups.Add(new ChapterGroup(primary, copies.Where(c => c != primary).ToList()));
        }
        return groups
            .OrderByDescending(g => g.Number)
            .ThenBy(g => g.Primary.SourceOrder)
            .ToList();
    }

    public static ChapterGroup? NextToRead(IReadOnlyList<ChapterGroup> descending)
    {
        if (descending.Count == 0)
        {
            return null;
        }
        var lastRead = descending.Where(g => g.LastReadAt > 0).OrderByDescending(g => g.LastReadAt).FirstOrDefault();
        var ascending = descending.Reverse().ToList();
        if (lastRead is not null)
        {
            if (!lastRead.Read || lastRead.InProgress)
            {
                return lastRead;
            }
            var index = ascending.IndexOf(lastRead);
            var next = ascending.Skip(index + 1).FirstOrDefault(g => !g.Read);
            return next ?? lastRead;
        }
        return ascending.FirstOrDefault(g => !g.Read) ?? ascending[0];
    }
}
