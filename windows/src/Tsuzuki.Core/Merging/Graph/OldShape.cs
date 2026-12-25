namespace Tsuzuki.Core.Merging.Graph;

public sealed record OldShapeResult(LegacyMessage Backup, IReadOnlyList<LibraryTitle> Blocked);

public static class OldShape
{
    internal static readonly string[] Described = ["title", "artist", "author", "description", "genre", "status", "thumbnailUrl"];
    internal static readonly string[] Personal = ["customTitle", "customArtist", "customAuthor", "customDescription", "customGenre", "customThumbnailUrl", "customStatus", "notes"];
    internal static readonly string[] Viewing = ["viewer", "viewer_flags", "chapterFlags", "excludedScanlators"];
    internal static readonly string[] StateFields = ["favorite", "dateAdded", "categories", .. Described, .. Personal, .. Viewing];
    internal static readonly string[] PartFields = ["favorite", "categories"];

    internal static LegacyMessage Overwritten(LegacyMessage header, bool wholeState)
    {
        var part = new LegacyMessage(MessageShape.Manga);
        foreach (var name in wholeState ? StateFields : PartFields) part.CopyField(name, header);
        return part;
    }

    internal static LegacyMessage Overwrite(LegacyMessage record, LegacyMessage values, IEnumerable<string> names)
    {
        var copy = record.Copy();
        foreach (var name in names) copy.CopyField(name, values);
        return copy;
    }

    public static OldShapeResult Project(MergeGraph graph)
    {
        var taken = graph.Titles.Where(title => title.Wrapper is not null).Select(title => title.ParentKey)
            .Concat(graph.Retired.Select(OriginKey.Of))
            .Concat(graph.Quarantine.SelectMany(group => group.Records).Select(OriginKey.Of)).ToHashSet();
        var twice = graph.Titles.Where(title => title.Wrapper is null && title.NeedsParent)
            .GroupBy(title => title.ParentKey).Where(group => group.Count() > 1).Select(group => group.Key).ToHashSet();
        var blocked = new List<LibraryTitle>();
        var records = new List<LegacyMessage>();
        foreach (var title in graph.Titles)
        {
            if (title.Wrapper is null && title.NeedsParent && (taken.Contains(title.ParentKey) || twice.Contains(title.ParentKey))) blocked.Add(title);
            else records.AddRange(Records(title));
        }
        records.AddRange(graph.Retired);
        records.AddRange(graph.Quarantine.SelectMany(group => group.Records));
        return new(graph.Rest.Copy().Set("backupManga", records), blocked);
    }

    private static List<LegacyMessage> Records(LibraryTitle title)
    {
        if (!title.NeedsParent)
        {
            var plain = PlainRecord(title);
            return [MergeConverter.ReadsBackAs(plain, title) ? plain : WithManifest(plain, title)];
        }
        var records = new List<LegacyMessage>();
        foreach (var origin in title.Origins)
        {
            var owner = origin.Key == title.Owner;
            if (!owner && origin.Header is null && origin.Releases.Count == 0 && origin.OrphanHistory.Count == 0) continue;
            var record = WithRows(origin).Set("favorite", false).Set("categories", null);
            records.Add(owner ? WithManifest(record, title) : record);
        }
        records.Add(ParentRecord(title));
        return records;
    }

    internal static LegacyMessage PlainRecord(LibraryTitle title) =>
        Overwrite(WithRows(title.Origins[0]), title.State, StateFields).Set("tracking", title.Trackers);

    internal static LegacyMessage ParentRecord(LibraryTitle title)
    {
        var header = title.Wrapper?.Header ?? (title.Origins[0].Header ?? new(MessageShape.Manga)).Without("memo", "flatMetadata").WithoutUnknown()
            .Set("source", OriginKey.MergedSource).Set("url", title.Owner.Url);
        return Overwrite(header, title.State, StateFields)
            .Set("chapters", title.Recovery.SelectMany(entry => entry.Chapters).ToList())
            .Set("history", title.Recovery.SelectMany(entry => entry.History).ToList())
            .Set("tracking", title.Trackers)
            .Set("mergedMangaReferences", Edges(title));
    }

    private static LegacyMessage WithRows(TitleOrigin origin) =>
        (origin.Header?.Copy() ?? new LegacyMessage(MessageShape.Manga).Set("source", origin.Key.Source).Set("url", origin.Key.Url).Set("favorite", false))
            .Set("chapters", origin.Releases.Select(release => release.Chapter).ToList())
            .Set("history", origin.Releases.Where(release => release.History is not null).Select(release => release.History!).Concat(origin.OrphanHistory).ToList());

    private static LegacyMessage WithManifest(LegacyMessage record, LibraryTitle title) =>
        record.Copy().Set("memo", MergeManifest.Attach(record.Bytes("memo"), title));

    private static List<LegacyMessage> Edges(LibraryTitle title)
    {
        var parent = title.ParentKey;
        var edges = new List<LegacyMessage>();
        var self = title.Wrapper is { } wrapper
            ? wrapper.SelfEdge
            : new LegacyMessage(MessageShape.Edge).Set("mangaSourceId", parent.Source).Set("mangaUrl", parent.Url).Set("chapterPriority", -1);
        if (self is not null) edges.Add(Addressed(self).Set("chapterSortMode", title.SortMode));
        foreach (var origin in title.Origins.Where(origin => origin.Role != OriginRole.Detached))
            edges.Add(Addressed(origin.EdgeExtra)
                .Set("mangaSourceId", origin.Key.Source).Set("mangaUrl", origin.Key.Url)
                .Set("isInfoManga", origin.Key == title.InfoOrigin)
                .Set("getChapterUpdates", origin.Update).Set("downloadChapters", origin.Download).Set("chapterPriority", origin.Priority));
        return edges;

        LegacyMessage Addressed(LegacyMessage edge) => edge.IsAbsent("mergeUrl") ? edge.Copy().Set("mergeUrl", parent.Url) : edge.Copy();
    }
}
