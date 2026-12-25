using Google.Protobuf;
using Microsoft.Data.Sqlite;
using Tsuzuki.Core.Merging.Graph;
using Tsuzuki.Core.Proto;
using Tsuzuki.Core.Storage;
using BackupMessage = Tsuzuki.Core.Proto.Backup;
using static Tsuzuki.Core.Storage.SyncRows;

namespace Tsuzuki.Core.Sync;

/// <summary>
/// The two forms of the wire, both drawn from the hub's legacy rows (a 6969 parent with its
/// listings) through the graph: the old form for an old partner, the native form (W1) for
/// one that knows the contract. Nothing here writes.
/// </summary>
internal static class MergeForms
{
    public static LegacyMessage Read(BackupMessage backup) => LegacyMessage.Read(MessageShape.Backup, backup.ToByteArray());
    public static LegacyMessage Read(SyncItem manga) => LegacyMessage.Read(MessageShape.Manga, manga.Payload);
    public static BackupMessage ToBackup(LegacyMessage backup) => BackupMessage.Parser.ParseFrom(backup.Write());


    public static Dictionary<long, string> CategoryOrders(SqliteConnection db, ItemStore store) =>
        store.LoadAllCategories(db).Where(category => !category.Deleted).Select(category => BackupCategory.Parser.ParseFrom(category.Payload))
            .GroupBy(category => category.Order).ToDictionary(group => group.Key, group => CategoryKey(group.First()));

    public static LegacyMessage WithCategories(SyncItem manga, IReadOnlyDictionary<long, string> orders)
    {
        var numbers = orders.Where(pair => manga.Refs.Contains(pair.Value)).Select(pair => pair.Key).Order().ToList();
        return Read(manga).Set("categories", numbers.Count > 0 ? numbers : null);
    }

    /// <summary>The title a record's manifest names, when the manifest is valid on it (M5).</summary>
    public static ArrivedTitle? ArrivedTitle(LegacyMessage record)
    {
        var (_, manifest) = MergeManifest.Detach(record.Bytes("memo"));
        if (manifest == null) return null;
        var title = MergeManifest.Read(manifest, OriginKey.Of(record));
        if (title == null) return null;
        var native = manifest["native"] is { Kind: JsonKind.Bool } flag && flag.AsBool();
        long generation = 0;
        if (manifest["generation"] is { Kind: JsonKind.Number } number)
        {
            try { generation = Math.Max(0, number.AsLong()); }
            catch (FormatException) { generation = 0; }
        }
        return new ArrivedTitle(title, generation, native);
    }

    public static byte[] NativeMemo(LibraryTitle title, long generation, byte[] rest)
    {
        var tree = JsonTree.Parse(LegacyMessage.MemoToText(MergeManifest.Attach(rest, title)));
        var manifest = tree[MergeManifest.Entry]!.Put("native", JsonTree.Of(true)).Put("generation", JsonTree.Of(generation));
        var whole = title.ToTree();
        if (whole["wrapper"] is { } wrapper) manifest["title"]!.Put("wrapper", wrapper);
        if (whole["recovery"] is { } recovery) manifest["title"]!.Put("recovery", recovery);
        return LegacyMessage.MemoFromText(tree.ToString());
    }

    public static string Topology(LibraryTitle title) => JsonTree.Map()
        .Put("origins", JsonTree.List(title.Origins.OrderBy(origin => origin.Key).Select(origin => JsonTree.Map()
            .Put("role", JsonTree.Of((origin.Role == OriginRole.Pending ? OriginRole.Attached : origin.Role).ToString().ToLowerInvariant()))
            .Put("source", JsonTree.Of(origin.Key.Source))
            .Put("url", JsonTree.Of(origin.Key.Url)))))
        .Put("owner", JsonTree.Of(Key(title.Owner)))
        .Put("wrapper", JsonTree.Of(title.Wrapper is { } wrapper ? Key(wrapper.Key) : ""))
        .ToString();

    public static LibraryTitle WithRecord(LibraryTitle title, LegacyMessage record)
    {
        var state = MergeTitles.Pick(record, OldShape.StateFields).Set("favorite", record.Flag("favorite"));
        var shown = title with { State = state, Trackers = record.Messages("tracking") };
        if (record.Whole("source") != OriginKey.MergedSource) return shown;
        var edges = record.Messages("mergedMangaReferences").Where(edge => edge.Whole("mangaSourceId") != OriginKey.MergedSource)
            .GroupBy(OriginKey.OfEdge).ToDictionary(group => group.Key, group => group.First());
        var self = record.Messages("mergedMangaReferences").FirstOrDefault(edge => edge.Whole("mangaSourceId") == OriginKey.MergedSource);
        return shown with
        {
            InfoOrigin = title.Origins.Select(origin => origin.Key).Where(key => edges.TryGetValue(key, out var edge) && edge.Flag("isInfoManga"))
                .DefaultIfEmpty(title.InfoOrigin).First(),
            SortMode = self is null ? title.SortMode : (int)self.Whole("chapterSortMode"),
            Origins = [.. title.Origins.Select(origin => edges.TryGetValue(origin.Key, out var edge)
                ? origin with { Update = edge.Flag("getChapterUpdates"), Download = edge.Flag("downloadChapters"), Priority = (int)edge.Whole("chapterPriority") }
                : origin)],
            Wrapper = title.Wrapper is { } wrapper ? wrapper with { Header = record.Without("chapters", "history", "tracking", "mergedMangaReferences") } : null,
            Recovery = [],
        };
    }

    public static LibraryTitle? Carry(IDictionary<string, LegacyMessage> records, HeldTitle held)
    {
        var ownerKey = Key(held.Title.Owner);
        var home = held.Title.NeedsParent ? records.TryGetValue(held.ParentKey, out var parent) ? parent : null : records.TryGetValue(ownerKey, out var plain) ? plain : null;
        var title = home is null || held.ConvertedId is not null ? held.Title : WithRecord(held.Title, home);
        if (!records.TryGetValue(ownerKey, out var owner))
        {
            if (!title.NeedsParent) return null;
            owner = records[ownerKey] = new LegacyMessage(MessageShape.Manga).Set("source", title.Owner.Source).Set("url", title.Owner.Url).Set("favorite", false);
        }
        if (held.ConvertedId is not null)
        {
            records[held.ParentKey] = ParentRecord(title).CopyField("chapters", home!).CopyField("history", home!);
            foreach (var part in title.Origins.Where(origin => origin.Role != OriginRole.Detached).Where(origin => records.ContainsKey(Key(origin.Key))).Select(origin => records[Key(origin.Key)]))
                part.Set("favorite", false).Set("categories", null).Set("tracking", null);
        }
        else if (title.NeedsParent)
        {
            var drawn = ParentRecord(title);
            if (home is null) records[held.ParentKey] = drawn;
            else if (drawn.Messages("mergedMangaReferences").Select(OriginKey.OfEdge).ToHashSet().SetEquals(home.Messages("mergedMangaReferences").Select(OriginKey.OfEdge)))
                home.CopyField("mergedMangaReferences", drawn);
            foreach (var origin in title.Origins.Where(origin => origin.Header is not null && records.ContainsKey(Key(origin.Key))))
            {
                var part = records[Key(origin.Key)];
                if (part.SameField("categories", origin.Header!)) part.Set("categories", null);
                if (origin.Header!.Flag("favorite")) part.Set("favorite", false);
                var known = title.TrackerRecords.Where(tracker => tracker.From == origin.Key).Select(tracker => tracker.Record).ToList();
                if (part.Messages("tracking").All(tracker => known.Any(tracker.SameAs))) part.Set("tracking", null);
            }
        }
        owner.Set("memo", MergeManifest.Attach(MergeManifest.Detach(owner.Bytes("memo")).Memo, WithoutDetached(title)));
        return title;
    }

    private static LibraryTitle WithoutDetached(LibraryTitle title)
    {
        var rest = title with { Origins = [.. title.Origins.Where(origin => origin.Role != OriginRole.Detached)] };
        return rest.NeedsParent ? rest : title;
    }

    private static LibraryTitle WithDetached(LibraryTitle title, HeldTitle? held) => held is null ? title : title with
    {
        Origins = [.. title.Origins, .. held.Title.Origins.Where(origin => origin.Role == OriginRole.Detached && title.Origins.All(known => known.Key != origin.Key))
            .Select(origin => origin with { Header = null, Releases = [], OrphanHistory = [] })],
    };

    public static OldShapeResult Project(LibraryTitle title) =>
        OldShape.Project(new MergeGraph([title], [], [], new LegacyMessage(MessageShape.Backup)));

    public static string Key(OriginKey key) => MangaKey(key.Source, key.Url);
    /// <summary>
    /// The parent record of the old form (P4, P5). A title that came from a manifest has thin
    /// headers, so the record gets its address here rather than from a header.
    /// </summary>
    public static LegacyMessage ParentRecord(LibraryTitle title) =>
        Project(title).Backup.Messages("backupManga").Last().Copy().Set("source", title.ParentKey.Source).Set("url", title.ParentKey.Url);


    /// <summary>P2 to P5 without the parent: one record per real listing, the owner's with state, trackers and manifest.</summary>
    public static List<LegacyMessage> NativeRecords(LibraryTitle title, long? generation)
    {
        var projected = Project(title);
        if (projected.Blocked.Count > 0) return [];
        if (generation is not { } counted) return [.. projected.Backup.Messages("backupManga")];
        return projected.Backup.Messages("backupManga")
            .Where(record => record.Whole("source") != OriginKey.MergedSource)
            .Select(record => OriginKey.Of(record) == title.Owner
                ? OwnerRecord(record, title, counted)
                : record)
            .ToList();
    }

    /// <summary>The owner's record in the native form: its own header with the title's state and active trackers (P3), and the manifest.</summary>
    private static LegacyMessage OwnerRecord(LegacyMessage projected, LibraryTitle title, long generation) =>
        OldShape.Overwrite(projected, title.State, OldShape.StateFields).Set("tracking", title.Trackers)
            .Set("memo", NativeMemo(title, generation, MergeManifest.Detach(projected.Bytes("memo")).Memo));

    /// <summary>
    /// The title as the hub holds it: the stored records of its keys, the manifest on the
    /// owner's memo, the parent record when the rows do not have one. Null when the graph
    /// does not make exactly this title of them.
    /// </summary>
    public static LibraryTitle? Resolve(SqliteConnection db, ItemStore store, IReadOnlyCollection<string> keys, OriginKey owner, HeldTitle? held)
    {
        var manga = store.LoadMangaItems(db, [.. keys]);
        var chapters = store.LoadChapterItems(db, manga.Select(m => m.Key).ToList());
        var orders = CategoryOrders(db, store);
        var records = manga.ToDictionary(m => m.Key, item => WithCategories(item, orders));
        foreach (var chapter in chapters.GroupBy(c => c.ParentKey))
        {
            var record = records[chapter.Key];
            record.Set("chapters", chapter.Select(c => LegacyMessage.Read(MessageShape.Chapter, c.Payload)).ToList());
        }
        if (held is not null) Carry(records, held);
        var graph = MergeConverter.Convert(new LegacyMessage(MessageShape.Backup).Set("backupManga", records.Values.ToList()));
        return graph.Quarantine.Count == 0 && graph.Titles.SingleOrDefault(t => t.Owner == owner) is { } title ? WithDetached(title, held) : null;
    }

    /// <summary>A legacy group of the rows that no phone has claimed: its parent and the listings of its edges.</summary>
    public static LibraryTitle? ResolveLegacyGroup(SqliteConnection db, ItemStore store, string parentKey)
    {
        var parentItems = store.LoadMangaItems(db, [parentKey]);
        if (parentItems.Count == 0) return null;
        var orders = CategoryOrders(db, store);
        var parent = WithCategories(parentItems[0], orders);
        var partKeys = parent.Messages("mergedMangaReferences")
            .Where(edge => edge.Whole("mangaSourceId") != OriginKey.MergedSource && edge.Text("mangaUrl").Length > 0)
            .Select(edge => MangaKey(edge.Whole("mangaSourceId"), edge.Text("mangaUrl"))).ToList();
        var records = new List<LegacyMessage> { parent };
        var manga = store.LoadMangaItems(db, partKeys);
        records.AddRange(manga.Select(item => WithCategories(item, orders)));
        var keys = new HashSet<string>(StringComparer.Ordinal) { parentKey };
        keys.UnionWith(partKeys);
        var chapters = store.LoadChapterItems(db, [.. keys]);
        foreach (var group in chapters.GroupBy(c => c.ParentKey))
        {
            var record = records.FirstOrDefault(r => MangaKey(r.Whole("source"), r.Text("url")) == group.Key);
            record?.Set("chapters", group.Select(c => LegacyMessage.Read(MessageShape.Chapter, c.Payload)).ToList());
        }
        var graph = MergeConverter.Convert(new LegacyMessage(MessageShape.Backup).Set("backupManga", records));
        return graph.Quarantine.Count == 0 ? graph.Titles.SingleOrDefault() is { } title && title.Wrapper is not null ? title : null : null;
    }

    public static BackupMessage RenderFull(BackupMessage stored, string form, HeldTitles held)
    {
        MergeGraph graph;
        try
        {
            var read = Read(stored);
            var records = read.Messages("backupManga").ToDictionary(record => MangaKey(record.Whole("source"), record.Text("url")));
            foreach (var title in held.All) Carry(records, title);
            graph = MergeConverter.Convert(read.Copy().Set("backupManga", records.Values.ToList()));
        }
        catch (FormatException)
        {
            return WithoutParents(stored, form);
        }
        if (form == MergeSync.LegacyForm)
        {
            var old = OldShape.Project(graph);
            return old.Blocked.Count > 0 ? stored : WithConverted(ToBackup(old.Backup), stored, held);
        }
        var native = new List<LegacyMessage>();
        foreach (var title in graph.Titles)
        {
            var known = held.ByOwner(Key(title.Owner));
            native.AddRange(NativeRecords(WithDetached(title, known), GenerationOf(title, known)));
        }
        native.AddRange(graph.Retired);
        native.AddRange(graph.Quarantine.SelectMany(group => group.Records));
        return ToBackup(graph.Rest.Copy().Set("backupManga", native));
    }

    private static BackupMessage WithConverted(BackupMessage drawn, BackupMessage stored, HeldTitles held)
    {
        var keys = held.All.Where(title => title.ConvertedId is not null).SelectMany(title => title.Keys()).ToHashSet(StringComparer.Ordinal);
        if (keys.Count == 0) return drawn;
        var kept = stored.BackupManga.Where(manga => keys.Contains(MangaKey(manga.Source, manga.Url))).ToDictionary(manga => MangaKey(manga.Source, manga.Url));
        for (var i = 0; i < drawn.BackupManga.Count; i++)
            if (kept.TryGetValue(MangaKey(drawn.BackupManga[i].Source, drawn.BackupManga[i].Url), out var manga)) drawn.BackupManga[i] = manga;
        return drawn;
    }

    private static long? GenerationOf(LibraryTitle title, HeldTitle? held) => held?.Generation ?? (title.NeedsParent ? 0 : null);

    private static BackupMessage WithoutParents(BackupMessage stored, string form)
    {
        if (form == MergeSync.LegacyForm) return stored;
        var copy = stored.Clone();
        copy.BackupManga.Clear();
        copy.BackupManga.AddRange(stored.BackupManga.Where(m => m.Source != OriginKey.MergedSource));
        return copy;
    }

    /// <summary>
    /// Turns the manga items of a delta into the partner's form. A merged title leaves as a
    /// whole: the old form with its parent, the native form with the owner's record whenever
    /// anything of the title rides and the other origins that changed.
    /// </summary>
    public static void Rewrite(Dictionary<(SyncKind, string), SyncItem> want, SqliteConnection db, ItemStore store, string form, HeldTitles held)
    {
        var mangaKeys = want.Keys.Where(k => k.Item1 == SyncKind.Manga).Select(k => k.Item2).ToList();
        if (mangaKeys.Count == 0) return;
        var orders = CategoryOrders(db, store);
        var handled = new HashSet<string>(StringComparer.Ordinal);
        var storedById = new Dictionary<string, SyncItem>(StringComparer.Ordinal);
        var titles = new List<(LibraryTitle Title, long Generation, bool Held)>();
        foreach (var key in mangaKeys)
        {
            if (handled.Contains(key)) continue;
            var byKey = held.ByKey(key);
            if (byKey?.ConvertedId is not null && form == MergeSync.LegacyForm) continue;
            LibraryTitle? title;
            bool wasHeld;
            if (byKey is { Title.NeedsParent: false } && (form == MergeSync.LegacyForm || key == byKey.ParentKey))
            {
                if (form == MergeSync.NativeForm) want.Remove((SyncKind.Manga, key));
                continue;
            }
            if (byKey is not null)
            {
                wasHeld = true;
                title = Resolve(db, store, [.. byKey.Keys()], byKey.Title.Owner, byKey);
                if (title is not null) foreach (var k in byKey.Keys()) handled.Add(k);
            }
            else if (MangaKeyParts(key) is { Source: OriginKey.MergedSource })
            {
                wasHeld = false;
                title = ResolveLegacyGroup(db, store, key);
            }
            else if (ParentOfPart(db, store, key) is { } parentKey)
            {
                wasHeld = false;
                title = ResolveLegacyGroup(db, store, parentKey);
            }
            else continue;
            if (title is null)
            {
                // The graph cannot draw this group whole. Its parent still never goes to a native partner.
                if (form == MergeSync.NativeForm) want.Remove((SyncKind.Manga, key));
                continue;
            }
            foreach (var k in KeysOf(title)) handled.Add(k);
            if (wasHeld || title.Wrapper is not null || title.Origins.Count > 1) titles.Add((title, byKey?.Generation ?? 0, wasHeld));
        }
        if (titles.Count == 0) return;

        foreach (var item in store.LoadMangaItems(db, [.. titles.SelectMany(t => KeysOf(t.Title))])) storedById[item.Key] = item;
        foreach (var (title, generation, wasHeld) in titles)
        {
            foreach (var key in KeysOf(title)) want.Remove((SyncKind.Manga, key));
            var parentKey = MangaKey(title.ParentKey.Source, title.ParentKey.Url);
            if (form == MergeSync.NativeForm)
            {
                foreach (var k in want.Keys.Where(k => k.Item1 == SyncKind.Chapter && k.Item2 == parentKey).ToList()) want.Remove(k);
                var ownerKey = Key(title.Owner);
                foreach (var record in NativeRecords(title, generation))
                {
                    var key = MangaKey(record.Whole("source"), record.Text("url"));
                    // An origin the answer does not name is unchanged on the phone, not changed.
                    if (key != ownerKey && !mangaKeys.Contains(key)) continue;
                    Add(want, record, storedById.GetValueOrDefault(key), orders);
                }
            }
            else
            {
                var old = Project(title);
                if (old.Blocked.Count > 0) continue;
                foreach (var record in old.Backup.Messages("backupManga"))
                    Add(want, record, storedById.GetValueOrDefault(MangaKey(record.Whole("source"), record.Text("url"))), orders);
            }
        }
    }


    private static IEnumerable<string> KeysOf(LibraryTitle title) =>
        title.Origins.Where(origin => origin.Role != OriginRole.Detached).Select(origin => Key(origin.Key)).Concat(title.NeedsParent ? [Key(title.ParentKey)] : []);

    public static string? ParentOfPart(SqliteConnection db, ItemStore store, string listingKey)
    {
        var parts = MangaKeyParts(listingKey);
        if (parts is not { } p) return null;
        if (store.Database.MergeStore && db.Scalar<string?>("""
            SELECT t.parent_url FROM merge_origin o JOIN merge_title t ON t.manga_id = o.manga_id WHERE o.source = $s AND o.url = $u AND o.role <> 'detached'
            """, ("$s", p.Source), ("$u", p.Url)) is { } converted) return MangaKey(OriginKey.MergedSource, converted);
        var row = db.Query("""
            SELECT m.source AS ps, m.url AS pu FROM merged_ref r JOIN manga m ON m.id = r.parent_id
            WHERE r.child_source = $s AND r.child_url = $u LIMIT 1
            """, ("$s", p.Source), ("$u", p.Url)).FirstOrDefault();
        return row == null ? null : MangaKey(row.Long("ps"), row.Text("pu"));
    }

    /// <summary>A record as a manga item: its own chapters and categories travel apart, as in Split.</summary>
    public static SyncItem Item(LegacyMessage record, SyncItem? stored, IReadOnlyDictionary<long, string> orders)
    {
        var key = MangaKey(record.Whole("source"), record.Text("url"));
        var proto = BackupManga.Parser.ParseFrom(record.Without("chapters").Write());
        var refs = record.Items<long>("categories").Select(order => orders.GetValueOrDefault(order, "uid:" + order)).ToList();
        return new SyncItem
        {
            Kind = SyncKind.Manga,
            Key = key,
            Version = stored?.Version ?? proto.Version,
            ModifiedAt = stored?.ModifiedAt ?? proto.LastModifiedAt,
            Refs = refs,
            Payload = proto.ToByteArray(),
        };
    }

    private static void Add(Dictionary<(SyncKind, string), SyncItem> want, LegacyMessage record, SyncItem? stored, IReadOnlyDictionary<long, string> orders)
    {
        var item = Item(record, stored, orders);
        want[(SyncKind.Manga, item.Key)] = item;
    }
}

internal sealed record ArrivedTitle(LibraryTitle Title, long Generation, bool Native);
