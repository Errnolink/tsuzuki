using System.Text;

namespace Tsuzuki.Core.Merging.Graph;

public readonly record struct OriginKey(long Source, string Url) : IComparable<OriginKey>
{
    public const long MergedSource = 6969;

    public int CompareTo(OriginKey other)
    {
        var bySource = Source.CompareTo(other.Source);
        return bySource != 0 ? bySource : CompareUrls(Url, other.Url);
    }

    public static int CompareUrls(string left, string right) =>
        left == right ? 0 : Encoding.UTF8.GetBytes(left).AsSpan().SequenceCompareTo(Encoding.UTF8.GetBytes(right));

    public static readonly IComparer<string> UrlOrder = Comparer<string>.Create(CompareUrls);

    public static OriginKey Of(LegacyMessage record) => new(record.Whole("source"), record.Text("url"));
    public static OriginKey OfEdge(LegacyMessage edge) => new(edge.Whole("mangaSourceId"), edge.Text("mangaUrl"));

    public JsonTree ToTree() => JsonTree.Map().Put("source", JsonTree.Of(Source)).Put("url", JsonTree.Of(Url));

    public static OriginKey FromTree(JsonTree? tree)
    {
        if (tree?.AsMap() is not { } map || map["source"] is not { } source || map["url"] is not { } url) throw new FormatException("A key is not complete.");
        return new(source.AsLong(), url.AsText());
    }
}

public enum OriginRole { Primary, Attached, Pending, Detached }

public sealed record MergeConflict(string Field, OriginKey From, JsonTree? Kept, JsonTree Lost)
{
    public JsonTree ToTree() => JsonTree.Map().Put("field", JsonTree.Of(Field)).Put("from", From.ToTree())
        .PutUnlessEmpty("kept", Kept).Put("lost", Lost);

    public static MergeConflict FromTree(JsonTree tree) => new(
        tree.AsMap()["field"]?.AsText() ?? throw new FormatException("A conflict has no field."),
        OriginKey.FromTree(tree["from"]), tree["kept"], tree["lost"] ?? throw new FormatException("A conflict has no value."));
}

public sealed record TrackerRecord(OriginKey From, LegacyMessage Record);

public sealed record RecoveryEntry(string Url, IReadOnlyList<LegacyMessage> Chapters, IReadOnlyList<LegacyMessage> History, IReadOnlyList<OriginKey> Candidates);

public sealed record QuarantinedGroup(string Reason, IReadOnlyList<LegacyMessage> Records);

public sealed record Release(LegacyMessage Chapter, LegacyMessage? History, IReadOnlyList<LegacyMessage> ChapterVariants, IReadOnlyList<LegacyMessage> HistoryVariants)
{
    public string Url => Chapter.Text("url");
}

public sealed record TitleOrigin
{
    public required OriginKey Key { get; init; }
    public required OriginRole Role { get; init; }
    public bool Update { get; init; }
    public bool Download { get; init; }
    public int Priority { get; init; }
    public LegacyMessage EdgeExtra { get; init; } = new(MessageShape.Edge);
    public LegacyMessage? Header { get; init; }
    public IReadOnlyList<Release> Releases { get; init; } = [];
    public IReadOnlyList<LegacyMessage> OrphanHistory { get; init; } = [];
}

public sealed record TitleWrapper(OriginKey Key, LegacyMessage Header, LegacyMessage? SelfEdge);

public sealed record LibraryTitle
{
    public required OriginKey Owner { get; init; }
    public required LegacyMessage State { get; init; }
    public required OriginKey InfoOrigin { get; init; }
    public int SortMode { get; init; }
    public IReadOnlyList<LegacyMessage> Trackers { get; init; } = [];
    public IReadOnlyList<TrackerRecord> TrackerRecords { get; init; } = [];
    public IReadOnlyList<int> BlockedTrackers { get; init; } = [];
    public required IReadOnlyList<TitleOrigin> Origins { get; init; }
    public TitleWrapper? Wrapper { get; init; }
    public IReadOnlyList<RecoveryEntry> Recovery { get; init; } = [];
    public IReadOnlyList<MergeConflict> Conflicts { get; init; } = [];
    public IReadOnlyList<string> Review { get; init; } = [];

    public bool NeedsParent => Wrapper is not null || Origins.Count > 1;
    public OriginKey ParentKey => Wrapper?.Key ?? new OriginKey(OriginKey.MergedSource, Owner.Url);

    public JsonTree ToTree() => Tree(false);

    internal JsonTree ToManifestTree() => Tree(true);

    private JsonTree Tree(bool manifest)
    {
        var state = State.ToTree().Put("favorite", JsonTree.Of(State.Flag("favorite")));
        var tree = JsonTree.Map().Put("owner", Owner.ToTree()).Put("state", state).Put("infoOrigin", InfoOrigin.ToTree())
            .PutUnlessEmpty("sortMode", JsonTree.Of(SortMode))
            .PutUnlessEmpty("trackers", Trees(Trackers))
            .PutUnlessEmpty("trackerRecords", JsonTree.List(TrackerRecords.Select(tracker => JsonTree.Map().Put("from", tracker.From.ToTree()).Put("record", tracker.Record.ToTree()))))
            .PutUnlessEmpty("blockedTrackers", JsonTree.List(BlockedTrackers.Select(service => JsonTree.Of(service))))
            .Put("origins", JsonTree.List(Origins.Select(origin => OriginTree(origin, manifest))));
        if (Wrapper is { } wrapper)
        {
            var header = manifest ? OldShape.Overwritten(wrapper.Header, true) : wrapper.Header;
            var inner = JsonTree.Map().Put("key", wrapper.Key.ToTree()).Put("header", header.ToTree());
            if (wrapper.SelfEdge is { } self) inner.Put("selfEdge", self.ToTree());
            tree.Put("wrapper", inner);
        }
        if (!manifest)
            tree.PutUnlessEmpty("recovery", JsonTree.List(Recovery.Select(entry => JsonTree.Map().Put("url", JsonTree.Of(entry.Url))
                .PutUnlessEmpty("chapters", Trees(entry.Chapters)).PutUnlessEmpty("history", Trees(entry.History))
                .PutUnlessEmpty("candidates", JsonTree.List(entry.Candidates.Select(key => key.ToTree()))))));
        return tree.PutUnlessEmpty("conflicts", JsonTree.List(Conflicts.Select(conflict => conflict.ToTree())))
            .PutUnlessEmpty("review", JsonTree.List(Review.Select(JsonTree.Of)));
    }

    private JsonTree OriginTree(TitleOrigin origin, bool manifest)
    {
        var tree = JsonTree.Map().Put("key", origin.Key.ToTree()).Put("role", JsonTree.Of(origin.Role.ToString().ToLowerInvariant()))
            .PutUnlessEmpty("update", JsonTree.Of(origin.Update)).PutUnlessEmpty("download", JsonTree.Of(origin.Download))
            .PutUnlessEmpty("priority", JsonTree.Of(origin.Priority)).PutUnlessEmpty("edgeExtra", origin.EdgeExtra.ToTree());
        if (origin.Header is { } header) tree.Put("header", (manifest ? OldShape.Overwritten(header, !NeedsParent) : header).ToTree());
        var releases = manifest
            ? origin.Releases.Where(release => release.ChapterVariants.Count + release.HistoryVariants.Count > 0)
            : origin.Releases;
        tree.PutUnlessEmpty("releases", JsonTree.List(releases.Select(release =>
        {
            var entry = JsonTree.Map().PutUnlessEmpty("chapter", release.Chapter.ToTree()).PutUnlessEmpty("history", release.History?.ToTree());
            return entry.PutUnlessEmpty("chapterVariants", Trees(release.ChapterVariants)).PutUnlessEmpty("historyVariants", Trees(release.HistoryVariants));
        })));
        return manifest ? tree : tree.PutUnlessEmpty("orphanHistory", Trees(origin.OrphanHistory));
    }

    private static JsonTree Trees(IEnumerable<LegacyMessage> messages) => JsonTree.List(messages.Select(message => message.ToTree()));

    public static LibraryTitle FromTree(JsonTree tree)
    {
        tree.AsMap();
        return new LibraryTitle
        {
            Owner = OriginKey.FromTree(tree["owner"]),
            State = Message(MessageShape.Manga, tree["state"]),
            InfoOrigin = OriginKey.FromTree(tree["infoOrigin"]),
            SortMode = Whole32(tree["sortMode"]),
            Trackers = Messages(MessageShape.Tracking, tree["trackers"]),
            TrackerRecords = Each(tree["trackerRecords"], item => new TrackerRecord(OriginKey.FromTree(item["from"]), Message(MessageShape.Tracking, item["record"]))),
            BlockedTrackers = Each(tree["blockedTrackers"], Whole32),
            Origins = Each(tree["origins"], ReadOrigin),
            Wrapper = tree["wrapper"] is { } wrapper
                ? new(OriginKey.FromTree(wrapper.AsMap()["key"]), Message(MessageShape.Manga, wrapper["header"]),
                    wrapper["selfEdge"] is { } self ? Message(MessageShape.Edge, self) : null)
                : null,
            Recovery = Each(tree["recovery"], item => new RecoveryEntry(item.AsMap()["url"]?.AsText() ?? "", Messages(MessageShape.Chapter, item["chapters"]),
                Messages(MessageShape.History, item["history"]), Each(item["candidates"], OriginKey.FromTree))),
            Conflicts = Each(tree["conflicts"], MergeConflict.FromTree),
            Review = Each(tree["review"], item => item.AsText()),
        };
    }

    private static TitleOrigin ReadOrigin(JsonTree tree) => new()
    {
        Key = OriginKey.FromTree(tree.AsMap()["key"]),
        Role = tree["role"]?.AsText() switch
        {
            "primary" => OriginRole.Primary,
            "attached" => OriginRole.Attached,
            "pending" => OriginRole.Pending,
            "detached" => OriginRole.Detached,
            _ => throw new FormatException("An origin has an unknown role."),
        },
        Update = tree["update"]?.AsBool() ?? false,
        Download = tree["download"]?.AsBool() ?? false,
        Priority = Whole32(tree["priority"]),
        EdgeExtra = Message(MessageShape.Edge, tree["edgeExtra"]),
        Header = tree["header"] is { } header ? Message(MessageShape.Manga, header) : null,
        Releases = Each(tree["releases"], item => new Release(Message(MessageShape.Chapter, item.AsMap()["chapter"]),
            item["history"] is { } history ? Message(MessageShape.History, history) : null,
            Messages(MessageShape.Chapter, item["chapterVariants"]), Messages(MessageShape.History, item["historyVariants"]))),
        OrphanHistory = Messages(MessageShape.History, tree["orphanHistory"]),
    };

    private static int Whole32(JsonTree? tree)
    {
        var value = tree?.AsLong() ?? 0;
        return value is >= int.MinValue and <= int.MaxValue ? (int)value : throw new FormatException("The number is not a whole 32-bit number.");
    }

    private static LegacyMessage Message(MessageShape shape, JsonTree? tree) => tree is null ? new(shape) : LegacyMessage.FromTree(shape, tree);
    private static List<LegacyMessage> Messages(MessageShape shape, JsonTree? tree) => Each(tree, item => LegacyMessage.FromTree(shape, item));
    private static List<T> Each<T>(JsonTree? tree, Func<JsonTree, T> read) => tree is null ? [] : tree.AsList().Select(read).ToList();
}

public sealed record MergeGraph(IReadOnlyList<LibraryTitle> Titles, IReadOnlyList<LegacyMessage> Retired, IReadOnlyList<QuarantinedGroup> Quarantine, LegacyMessage Rest)
{
    public JsonTree ToTree() => JsonTree.Map()
        .PutUnlessEmpty("titles", JsonTree.List(Titles.Select(title => title.ToTree())))
        .PutUnlessEmpty("retired", JsonTree.List(Retired.Select(record => record.ToTree())))
        .PutUnlessEmpty("quarantine", JsonTree.List(Quarantine.Select(group => JsonTree.Map().Put("reason", JsonTree.Of(group.Reason))
            .Put("records", JsonTree.List(group.Records.Select(record => record.ToTree()))))))
        .PutUnlessEmpty("rest", Rest.ToTree());

    public static MergeGraph FromTree(JsonTree tree)
    {
        tree.AsMap();
        return new(
            tree["titles"]?.AsList().Select(LibraryTitle.FromTree).ToList() ?? [],
            Records(tree["retired"]),
            tree["quarantine"]?.AsList().Select(group => new QuarantinedGroup(group["reason"]!.AsText(), Records(group["records"]))).ToList() ?? [],
            tree["rest"] is { } rest ? LegacyMessage.FromTree(MessageShape.Backup, rest) : new(MessageShape.Backup));

        static List<LegacyMessage> Records(JsonTree? list) => list?.AsList().Select(item => LegacyMessage.FromTree(MessageShape.Manga, item)).ToList() ?? [];
    }
}
