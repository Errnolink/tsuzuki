namespace Tsuzuki.Core.Merging.Graph;

public static class MergeConverter
{
    private static readonly string[] RowLists = ["chapters", "history", "tracking", "mergedMangaReferences"];
    private static readonly string[] EdgeColumns = ["mangaSourceId", "mangaUrl", "isInfoManga", "getChapterUpdates", "downloadChapters", "chapterPriority"];
    private static readonly string[] FilledTrackerFields = ["score", "startedReadingDate", "finishedReadingDate", "libraryId"];
    private static readonly string[] Reasons = ["sharedPart", "nestedParent", "unusableEdge", "noParts", "newerManifest", "parentMissing"];
    private static readonly string[] Reviews = ["severalFavorites", "weakOwner", "severalInfo", "trackers", "recovery", "peer"];

    private sealed class Entry
    {
        public required OriginKey Key { get; init; }
        public required LegacyMessage Header { get; set; }
        public required IReadOnlyList<LegacyMessage> Chapters { get; init; }
        public required IReadOnlyList<LegacyMessage> History { get; init; }
        public required IReadOnlyList<LegacyMessage> Tracking { get; init; }
        public required IReadOnlyList<LegacyMessage> Edges { get; init; }
        public required IReadOnlyList<LegacyMessage> Raw { get; init; }
        public required List<MergeConflict> Conflicts { get; init; }
        public JsonTree? Manifest { get; init; }
        /// <summary>The memo beside the manifest, as the file has it.</summary>
        public byte[] Beside { get; init; } = [];
        public LibraryTitle? Followed { get; set; }

        public bool IsParent => Key.Source == OriginKey.MergedSource;
        public bool Favorite => Header.Flag("favorite");
        public bool IsBare => Tracking.Count == 0 && !Favorite && Header.Without("source", "url", "favorite").ToTree().IsEmpty;
    }

    public static MergeGraph Convert(LegacyMessage backup, IReadOnlyDictionary<OriginKey, OriginKey>? chosenOwners = null)
    {
        var entries = backup.Messages("backupManga").GroupBy(OriginKey.Of).Select(group => Fold(group.Key, [.. group])).OrderBy(entry => entry.Key).ToList();
        var byKey = entries.ToDictionary(entry => entry.Key);
        var parents = entries.Where(entry => entry.IsParent).ToList();
        var partsOf = parents.ToDictionary(parent => parent.Key, parent => parent.Edges.Where(edge => !IsSelfEdge(edge, parent.Key, byKey)).ToList());

        var orphans = FollowManifests(entries, byKey, partsOf);
        var quarantine = Quarantine(entries, parents, partsOf, orphans, out var held);

        var carriers = entries.Where(entry => entry.Followed is { NeedsParent: true }).ToDictionary(entry => entry.Followed!.ParentKey);
        var titles = new List<LibraryTitle>();
        var retired = new List<LegacyMessage>();
        var used = new HashSet<OriginKey>();
        foreach (var parent in parents.Where(parent => !held.Contains(parent.Key)))
        {
            var carrier = carriers.GetValueOrDefault(parent.Key);
            if (carrier is null && partsOf[parent.Key].Count == 0)
            {
                retired.AddRange(parent.Raw);
                continue;
            }
            var title = carrier is not null
                ? Rebuild(carrier.Followed!, carrier, parent, byKey)
                : Group(parent, partsOf[parent.Key], byKey, chosenOwners);
            used.UnionWith(title.Origins.Select(origin => origin.Key));
            titles.Add(title);
        }
        foreach (var entry in entries.Where(entry => !entry.IsParent && !held.Contains(entry.Key) && !used.Contains(entry.Key)))
            titles.Add(entry.Followed is { NeedsParent: false } known ? Rebuild(known, entry, null, byKey) : Plain(entry));

        return new([.. titles.OrderBy(title => title.Owner)], retired, quarantine, backup.Without("backupManga"));
    }

    internal static bool ReadsBackAs(LegacyMessage record, LibraryTitle title)
    {
        var entry = Fold(OriginKey.Of(record), [record]);
        return entry.Manifest is null && Plain(entry).ToTree().SameAs(title.ToTree());
    }

    private static bool IsSelfEdge(LegacyMessage edge, OriginKey parent, Dictionary<OriginKey, Entry> byKey)
    {
        var key = OriginKey.OfEdge(edge);
        return key.Source == OriginKey.MergedSource && (key == parent || !byKey.ContainsKey(key));
    }

    private static Entry Fold(OriginKey key, IReadOnlyList<LegacyMessage> raw)
    {
        var ordered = raw.OrderByDescending(record => record.Whole("version")).ThenByDescending(record => record.Whole("lastModifiedAt")).ToList();
        var listLess = HeaderFieldsOnly(ordered[0]);
        var (memo, manifest) = MergeManifest.Detach(listLess.Bytes("memo"));
        var title = manifest is null || key.Source == OriginKey.MergedSource ? null : MergeManifest.Read(manifest, key);
        var header = listLess
            .Set("memo", memo)
            .Set("favorite", ordered.Any(record => record.Flag("favorite")))
            .Set("categories", Categories(ordered));
        if (key.Source != OriginKey.MergedSource) header.Set("mergedMangaReferences", ordered.SelectMany(record => record.Messages("mergedMangaReferences")).ToList());
        return new Entry
        {
            Key = key,
            Header = header,
            Chapters = [.. ordered.SelectMany(record => record.Messages("chapters"))],
            History = [.. ordered.SelectMany(record => record.Messages("history"))],
            Tracking = [.. ordered.SelectMany(record => record.Messages("tracking"))],
            Edges = [.. ordered.SelectMany(record => record.Messages("mergedMangaReferences"))],
            Raw = raw,
            Conflicts = [.. ordered.Skip(1).Select(record => new MergeConflict("duplicateRecord", key, null, HeaderFieldsOnly(record).ToTree()))],
            Manifest = manifest,
            Beside = memo,
            Followed = title,
        };

        LegacyMessage HeaderFieldsOnly(LegacyMessage record) =>
            record.Without(key.Source == OriginKey.MergedSource ? RowLists : RowLists[..3]);
    }

    private static List<long> Categories(IEnumerable<LegacyMessage> records) =>
        [.. records.SelectMany(record => record.Items<long>("categories")).Distinct().Order()];

    private static List<Entry> FollowManifests(List<Entry> entries, Dictionary<OriginKey, Entry> byKey, Dictionary<OriginKey, List<LegacyMessage>> partsOf)
    {
        var claimed = new HashSet<OriginKey>();
        var homeless = new List<Entry>();
        foreach (var entry in entries.Where(entry => entry.Followed is { NeedsParent: true }))
        {
            var parent = entry.Followed!.ParentKey;
            if (!byKey.ContainsKey(parent))
            {
                homeless.Add(entry);
                entry.Followed = null;
            }
            else if (!claimed.Add(parent)) entry.Followed = null;
        }
        var grouped = entries.Where(entry => entry.Followed is { NeedsParent: true }).SelectMany(entry => entry.Followed!.Origins).Select(origin => origin.Key).ToHashSet();
        var named = partsOf.Where(pair => !claimed.Contains(pair.Key)).SelectMany(pair => pair.Value).Select(OriginKey.OfEdge).ToHashSet();
        foreach (var entry in entries.Where(entry => entry.Followed is { NeedsParent: false } && (grouped.Contains(entry.Key) || named.Contains(entry.Key)))) entry.Followed = null;
        var anyEdge = partsOf.Values.SelectMany(edges => edges).Select(OriginKey.OfEdge).ToHashSet();
        homeless.RemoveAll(entry => grouped.Contains(entry.Key) || anyEdge.Contains(entry.Key));
        foreach (var entry in entries.Where(entry => entry.Followed is not null))
            entry.Header = entry.Header.Copy().Set("memo", MergeManifest.Restore(entry.Header.Bytes("memo"), entry.Manifest!));
        foreach (var entry in entries.Where(entry => entry is { Manifest: not null, Followed: null }))
            entry.Conflicts.Add(new("manifest", entry.Key, null, entry.Manifest!));
        return homeless;
    }

    private static List<QuarantinedGroup> Quarantine(List<Entry> entries, List<Entry> parents, Dictionary<OriginKey, List<LegacyMessage>> partsOf, List<Entry> homeless, out HashSet<OriginKey> held)
    {
        var roots = new Dictionary<OriginKey, OriginKey>();
        var reasons = new List<(OriginKey Key, string Reason)>();
        var claims = new Dictionary<OriginKey, HashSet<OriginKey>>();
        var followed = entries.Where(entry => entry.Followed is { NeedsParent: true }).ToDictionary(entry => entry.Followed!.ParentKey, entry => entry.Followed!);
        var parentKeys = parents.Select(parent => parent.Key).ToHashSet();
        foreach (var parent in parents)
        {
            foreach (var part in partsOf[parent.Key].Select(OriginKey.OfEdge))
            {
                Join(parent.Key, part);
                if (parentKeys.Contains(part)) reasons.Add((parent.Key, "nestedParent"));
                else if (part.Url.Length == 0) reasons.Add((parent.Key, "unusableEdge"));
                else Claim(part, parent.Key);
            }
            if (followed.TryGetValue(parent.Key, out var title))
            {
                foreach (var origin in title.Origins)
                {
                    Join(parent.Key, origin.Key);
                    Claim(origin.Key, parent.Key);
                }
            }
            else if (partsOf[parent.Key].Count == 0
                && (parent.Favorite || parent.Chapters.Count + parent.History.Count + parent.Tracking.Count + parent.Header.Items<long>("categories").Count > 0))
                reasons.Add((parent.Key, "noParts"));
        }
        foreach (var claim in claims.Where(claim => claim.Value.Count > 1)) reasons.Add((claim.Key, "sharedPart"));
        foreach (var entry in entries.Where(entry => entry.Manifest is { } manifest && MergeManifest.IsNewer(manifest))) reasons.Add((entry.Key, "newerManifest"));
        foreach (var entry in homeless)
        {
            reasons.Add((entry.Key, "parentMissing"));
            foreach (var origin in MergeManifest.Read(entry.Manifest!, entry.Key)!.Origins) Join(entry.Key, origin.Key);
        }

        var worst = reasons.GroupBy(reason => Root(reason.Key)).ToDictionary(group => group.Key, group => group.Min(reason => Array.IndexOf(Reasons, reason.Reason)));
        var groups = entries.Where(entry => worst.ContainsKey(Root(entry.Key))).GroupBy(entry => Root(entry.Key)).ToList();
        held = [.. groups.SelectMany(group => group).Select(entry => entry.Key)];
        return [.. groups.Select(group => new QuarantinedGroup(Reasons[worst[group.Key]], [.. group.SelectMany(entry => entry.Raw)]))];

        void Claim(OriginKey part, OriginKey parent)
        {
            if (!claims.TryGetValue(part, out var owners)) claims[part] = owners = [];
            owners.Add(parent);
        }
        OriginKey Root(OriginKey key)
        {
            while (roots.TryGetValue(key, out var next)) key = next;
            return key;
        }
        void Join(OriginKey left, OriginKey right)
        {
            var (first, second) = (Root(left), Root(right));
            if (first != second) roots[second] = first;
        }
    }

    private static LibraryTitle Plain(Entry entry)
    {
        var state = State(null, entry.Header, null, [entry]);
        var (trackers, records, blocked) = Trackers([entry]);
        return new LibraryTitle
        {
            Owner = entry.Key,
            State = state,
            InfoOrigin = entry.Key,
            Trackers = trackers,
            TrackerRecords = records,
            BlockedTrackers = blocked,
            Origins = [Origin(entry.Key, OriginRole.Primary, true, true, 0, new(MessageShape.Edge), entry)],
            Conflicts = entry.Conflicts,
            Review = blocked.Count > 0 ? ["trackers"] : [],
        };
    }

    private static TitleOrigin Origin(OriginKey key, OriginRole role, bool update, bool download, int priority, LegacyMessage extra, Entry? entry)
    {
        var (releases, orphans) = entry is null ? ([], []) : Releases(entry.Chapters, entry.History, []);
        return new TitleOrigin
        {
            Key = key, Role = role, Update = update, Download = download, Priority = priority, EdgeExtra = extra,
            Header = entry?.Header, Releases = releases, OrphanHistory = orphans,
        };
    }

    private static LibraryTitle Group(Entry parent, List<LegacyMessage> partEdges, Dictionary<OriginKey, Entry> byKey, IReadOnlyDictionary<OriginKey, OriginKey>? chosenOwners)
    {
        var conflicts = new List<MergeConflict>();
        var review = new HashSet<string>();
        var parts = new List<(OriginKey Key, LegacyMessage Edge, Entry? Entry)>();
        foreach (var same in partEdges.GroupBy(OriginKey.OfEdge).OrderBy(group => group.Key))
        {
            var ordered = same.OrderByDescending(edge => edge.Flag("isInfoManga")).ThenBy(edge => edge.Whole("chapterPriority")).ToList();
            parts.Add((same.Key, ordered[0], byKey.GetValueOrDefault(same.Key)));
            conflicts.AddRange(ordered.Skip(1).Select(edge => new MergeConflict("duplicateEdge", same.Key, null, edge.ToTree())));
        }
        parts = [.. parts.OrderBy(part => part.Edge.Whole("chapterPriority")).ThenBy(part => part.Key)];

        var selfEdges = parent.Edges.Except(partEdges, ReferenceEqualityComparer.Instance).Cast<LegacyMessage>().ToList();
        conflicts.AddRange(selfEdges.Skip(1).OrderBy(edge => edge.Whole("chapterPriority")).ThenBy(OriginKey.OfEdge)
            .Select(edge => new MergeConflict("selfEdge", OriginKey.OfEdge(edge), null, edge.ToTree())));

        var owner = ChooseOwner(parent, parts, chosenOwners, review);
        var informing = parts.Where(part => part.Edge.Flag("isInfoManga")).ToList();
        var info = informing.Count > 0 ? informing[0].Key : owner;
        if (informing.Count > 1) review.Add("severalInfo");
        conflicts.AddRange(informing.Skip(1).Select(part => new MergeConflict("infoOrigin", part.Key, null, part.Edge.Without("mangaSourceId", "mangaUrl").ToTree())));

        parts = [.. parts.Where(part => part.Key == owner), .. parts.Where(part => part.Key != owner)];
        var present = parts.Where(part => part.Entry is not null).Select(part => part.Entry!).ToList();
        var ownerHeader = parts[0].Entry?.Header;
        var state = State(parent.Header, ownerHeader, parts.First(part => part.Key == info).Entry?.Header, [parent, .. present]);
        foreach (var field in OldShape.Personal)
            foreach (var part in present.Where(part => !part.Header.IsAbsent(field) && !part.Header.SameField(field, state)))
                conflicts.Add(new(field, part.Key, state.FieldTree(field), part.Header.FieldTree(field)));
        conflicts.AddRange(present.SelectMany(part => part.Conflicts));
        conflicts.AddRange(parent.Conflicts);

        var (trackers, records, blocked) = Trackers([parent, .. present]);
        if (blocked.Count > 0) review.Add("trackers");
        var origins = parts.Select(part => Origin(part.Key,
            part.Key == owner ? OriginRole.Primary : part.Entry is null ? OriginRole.Pending : OriginRole.Attached,
            part.Edge.Flag("getChapterUpdates"), part.Edge.Flag("downloadChapters"), (int)part.Edge.Whole("chapterPriority"),
            WithoutOwnMergeUrl(part.Edge.Without(EdgeColumns), parent.Key), part.Entry)).ToList();
        var recovery = Recovery(parent, origins);
        if (recovery.Count > 0) review.Add("recovery");
        return new LibraryTitle
        {
            Owner = owner,
            State = state,
            InfoOrigin = info,
            SortMode = selfEdges.Count > 0 ? (int)selfEdges[0].Whole("chapterSortMode") : 0,
            Trackers = trackers,
            TrackerRecords = records,
            BlockedTrackers = blocked,
            Origins = origins,
            Wrapper = new(parent.Key, parent.Header, selfEdges.Count > 0 ? WithoutOwnMergeUrl(selfEdges[0].Without("chapterSortMode"), parent.Key) : null),
            Recovery = recovery,
            Conflicts = Distinct(conflicts),
            Review = [.. Reviews.Where(review.Contains)],
        };
    }

    private static LegacyMessage WithoutOwnMergeUrl(LegacyMessage edge, OriginKey parent) =>
        edge.Text("mergeUrl") == parent.Url ? edge.Without("mergeUrl") : edge;

    private static OriginKey ChooseOwner(Entry parent, List<(OriginKey Key, LegacyMessage Edge, Entry? Entry)> parts, IReadOnlyDictionary<OriginKey, OriginKey>? chosenOwners, HashSet<string> review)
    {
        var favorites = parts.Where(part => part.Entry is { Favorite: true }).ToList();
        if (favorites.Count > 1) review.Add("severalFavorites");
        if (chosenOwners is not null && chosenOwners.TryGetValue(parent.Key, out var chosen) && parts.Any(part => part.Key == chosen)) return chosen;
        var named = parts.Where(part => part.Entry?.Manifest is not null).Select(part => MergeManifest.NamedOwner(part.Entry!.Manifest!)).ToHashSet();
        if (parts.Any(part => named.Contains(part.Key))) return parts.First(part => named.Contains(part.Key)).Key;
        if (favorites.Count == 1) return favorites[0].Key;
        var candidates = favorites.Count > 1 ? favorites : parts;
        var sameAddress = candidates.Where(part => part.Key.Url == parent.Key.Url).ToList();
        if (sameAddress.Count == 1) return sameAddress[0].Key;
        var informing = candidates.Where(part => part.Edge.Flag("isInfoManga")).ToList();
        if (informing.Count == 1) return informing[0].Key;
        if (candidates.Count > 1) review.Add("weakOwner");
        return candidates[0].Key;
    }

    private static LegacyMessage State(LegacyMessage? parent, LegacyMessage? owner, LegacyMessage? info, IReadOnlyList<Entry> all)
    {
        var state = new LegacyMessage(MessageShape.Manga)
            .Set("favorite", all.Any(entry => entry.Favorite))
            .Set("categories", Categories(all.Select(entry => entry.Header)));
        var dated = new[] { parent, owner }.FirstOrDefault(header => header is not null && header.Flag("favorite") && header.Whole("dateAdded") != 0);
        state.Set("dateAdded", dated?.Whole("dateAdded") ?? all.Select(entry => entry.Header.Whole("dateAdded")).Where(date => date > 0).DefaultIfEmpty(0).Min());
        foreach (var field in OldShape.Described) Win(field, parent, info, owner);
        foreach (var field in OldShape.Personal) Win(field, parent, owner);
        foreach (var field in OldShape.Viewing) state.CopyField(field, parent ?? owner!);
        return state;

        void Win(string field, params LegacyMessage?[] headers)
        {
            if (headers.FirstOrDefault(header => header is not null && !header.IsAbsent(field)) is { } winner) state.CopyField(field, winner);
        }
    }

    private static List<RecoveryEntry> Recovery(Entry parent, List<TitleOrigin> origins)
    {
        var chapters = parent.Chapters.ToLookup(row => row.Text("url"));
        var history = parent.History.ToLookup(row => row.Text("url"));
        return [.. chapters.Select(rows => rows.Key).Union(history.Select(rows => rows.Key)).Order(OriginKey.UrlOrder).Select(url => new RecoveryEntry(
            url, [.. chapters[url]], [.. history[url]],
            [.. origins.Where(origin => origin.Releases.Any(release => release.Url == url)).Select(origin => origin.Key)]))];
    }

    private static (List<Release> Releases, List<LegacyMessage> Orphans) Releases(IReadOnlyList<LegacyMessage> chapters, IReadOnlyList<LegacyMessage> history, IReadOnlyList<Release> kept)
    {
        var chapterRows = chapters.ToLookup(row => row.Text("url"));
        var historyRows = history.ToLookup(row => row.Text("url"));
        var remembered = kept.ToLookup(release => release.Url);
        var releases = new List<Release>();
        foreach (var url in chapterRows.Select(rows => rows.Key).Union(remembered.Select(rows => rows.Key)).Order(OriginKey.UrlOrder))
        {
            var old = remembered[url].FirstOrDefault();
            if (!chapterRows.Contains(url))
            {
                // A release the file no longer has comes back as the manifest kept it: missing never means removed.
                var (session, _) = FoldHistory([.. old!.History is { } last ? [last] : Array.Empty<LegacyMessage>(), .. historyRows[url]]);
                releases.Add(old with { History = session, HistoryVariants = Together(old.HistoryVariants, historyRows[url].Where(row => !row.SameAs(session!))) });
                continue;
            }
            var (chapter, chapterVariants) = FoldChapters([.. chapterRows[url]]);
            var (read, historyVariants) = FoldHistory([.. historyRows[url]]);
            var release = new Release(chapter, read, chapterVariants, historyVariants);
            releases.Add(old is null ? release : WithStored(release, old));
        }
        return (releases, [.. history.Where(row => !chapterRows.Contains(row.Text("url")) && !remembered.Contains(row.Text("url")))]);
    }

    /// <summary>What the file says of a release together with the row its manifest kept (M5): reading never goes down.</summary>
    private static Release WithStored(Release file, Release old)
    {
        var chapter = file.Chapter;
        var further = (old.Chapter.Flag("read"), old.Chapter.Whole("lastPageRead")).CompareTo((chapter.Flag("read"), chapter.Whole("lastPageRead"))) > 0;
        if (further) chapter = chapter.Copy().CopyField("read", old.Chapter).CopyField("lastPageRead", old.Chapter);
        if (old.Chapter.Flag("bookmark") && !chapter.Flag("bookmark")) chapter = chapter.Copy().Set("bookmark", true);
        var (session, _) = FoldHistory([.. new[] { file.History, old.History }.OfType<LegacyMessage>()]);
        return new(chapter, session,
            [.. Together(old.ChapterVariants, [.. file.ChapterVariants, file.Chapter]).Where(row => !row.SameAs(chapter))],
            [.. Together(old.HistoryVariants, [.. file.HistoryVariants, .. file.History is { } last ? [last] : Array.Empty<LegacyMessage>()]).Where(row => !row.SameAs(session!))]);
    }

    private static List<LegacyMessage> Together(IReadOnlyList<LegacyMessage> old, IEnumerable<LegacyMessage> added)
    {
        List<LegacyMessage> all = [.. old];
        foreach (var row in added) if (!all.Any(row.SameAs)) all.Add(row);
        return all;
    }

    private static (LegacyMessage Result, List<LegacyMessage> Variants) FoldChapters(IReadOnlyList<LegacyMessage> rows)
    {
        if (rows.Count == 1) return (rows[0], []);
        var result = rows.OrderByDescending(row => row.Flag("read")).ThenByDescending(row => row.Whole("lastPageRead")).ThenByDescending(row => row.Whole("version")).First()
            .Copy().Set("bookmark", rows.Any(row => row.Flag("bookmark")));
        return (result, [.. rows.Where(row => !row.SameAs(result))]);
    }

    private static (LegacyMessage? Result, List<LegacyMessage> Variants) FoldHistory(IReadOnlyList<LegacyMessage> rows)
    {
        if (rows.Count <= 1) return (rows.FirstOrDefault(), []);
        var result = rows.MaxBy(row => row.Whole("lastRead"))!.Copy().Set("readDuration", rows.Max(row => row.Whole("readDuration")));
        return (result, [.. rows.Where(row => !row.SameAs(result))]);
    }

    internal static long RemoteId(LegacyMessage tracker) => tracker.Whole("mediaId") is not 0 and var id ? id : tracker.Whole("mediaIdInt");

    internal static bool SameTarget(LegacyMessage left, LegacyMessage right)
    {
        var (first, second) = (RemoteId(left), RemoteId(right));
        return first != 0 && second != 0 ? first == second : left.Text("trackingUrl").Length > 0 && left.Text("trackingUrl") == right.Text("trackingUrl");
    }

    private static (List<LegacyMessage> Active, List<TrackerRecord> Records, List<int> Blocked) Trackers(IReadOnlyList<Entry> entries) =>
        Trackers([.. entries.SelectMany(entry => entry.Tracking.Select(tracker => new TrackerRecord(entry.Key, tracker)))]);

    internal static (List<LegacyMessage> Active, List<TrackerRecord> Records, List<int> Blocked) Trackers(List<TrackerRecord> records)
    {
        var active = new List<LegacyMessage>();
        var blocked = new List<int>();
        foreach (var service in records.Select(tracker => tracker.Record).GroupBy(tracker => (int)tracker.Whole("syncId")).OrderBy(group => group.Key))
        {
            var first = service.First();
            var same = service.Where(tracker => ReferenceEquals(tracker, first) || SameTarget(first, tracker)).ToList();
            var result = first.Copy();
            foreach (var tracker in same)
            {
                if (tracker.Decimal("lastChapterRead") > result.Decimal("lastChapterRead")) result.CopyField("lastChapterRead", tracker);
                if (tracker.Flag("private")) result.Set("private", true);
            }
            foreach (var field in FilledTrackerFields)
                if (result.FieldTree(field).IsEmpty && same.FirstOrDefault(tracker => !tracker.FieldTree(field).IsEmpty) is { } filled) result.CopyField(field, filled);
            active.Add(result);
            var disputed = same.Count < service.Count()
                || same.Any(tracker => tracker.Whole("status") != first.Whole("status"))
                || FilledTrackerFields.Any(field => same.Select(tracker => tracker.FieldTree(field)).Where(value => !value.IsEmpty).Select(value => value.Canonical()).Distinct().Count() > 1)
                || service.Any(tracker => tracker.Whole("mediaId") != 0 && tracker.Whole("mediaIdInt") != 0 && tracker.Whole("mediaId") != tracker.Whole("mediaIdInt"));
            if (disputed) blocked.Add(service.Key);
        }
        return (active, records, blocked);
    }

    private static LibraryTitle Rebuild(LibraryTitle known, Entry carrier, Entry? parent, Dictionary<OriginKey, Entry> byKey)
    {
        var home = parent ?? carrier;
        var state = known.State.Copy().CopyField("categories", home.Header);
        foreach (var field in OldShape.Described) state.CopyField(field, home.Header);
        var overwritten = parent is null ? OldShape.StateFields : OldShape.PartFields;

        var origins = new List<TitleOrigin>();
        foreach (var origin in known.Origins)
        {
            var entry = byKey.GetValueOrDefault(origin.Key);
            var bare = origin.Header is null && entry is { IsBare: true };
            var header = entry is null || bare ? null : origin.Header is null ? entry.Header : OldShape.Overwrite(entry.Header, origin.Header, overwritten);
            // No record says nothing about reading.
            var (releases, orphans) = entry is null ? ([], []) : Releases(entry.Chapters, entry.History, origin.Releases);
            origins.Add(new TitleOrigin
            {
                Key = origin.Key,
                Role = origin.Role switch
                {
                    OriginRole.Pending when header is not null => OriginRole.Attached,
                    OriginRole.Attached when header is null => OriginRole.Pending,
                    var role => role,
                },
                Update = origin.Update, Download = origin.Download, Priority = origin.Priority, EdgeExtra = origin.EdgeExtra,
                Header = header, Releases = releases, OrphanHistory = orphans,
            });
        }

        var present = known.Origins.Select(origin => byKey.GetValueOrDefault(origin.Key)).OfType<Entry>().ToList();
        var recovery = parent is null ? [] : Recovery(parent, origins);
        var title = new LibraryTitle
        {
            Owner = known.Owner,
            State = state,
            InfoOrigin = known.InfoOrigin,
            SortMode = known.SortMode,
            Trackers = [.. known.Trackers.Select(tracker => Raise(tracker, home.Tracking))],
            TrackerRecords = known.TrackerRecords,
            BlockedTrackers = known.BlockedTrackers,
            Origins = origins,
            Wrapper = known.Wrapper is { } wrapper ? wrapper with { Header = OldShape.Overwrite(parent!.Header, wrapper.Header, OldShape.StateFields) } : null,
            Recovery = recovery,
        };

        var changes = PeerChanges(title, home, parent is null ? [] : present);
        // The stored text wins over an entry an old app added to a memo that is no object.
        if (MergeManifest.Lost(carrier.Beside, carrier.Manifest!) is { } lost) changes.Insert(0, lost with { From = known.Owner });
        var review = known.Review.Where(mark => mark != "recovery").ToHashSet();
        if (recovery.Count > 0) review.Add("recovery");
        if (changes.Count > 0) review.Add("peer");
        return new LibraryTitle
        {
            Owner = title.Owner, State = title.State, InfoOrigin = title.InfoOrigin, SortMode = title.SortMode, Trackers = title.Trackers,
            TrackerRecords = title.TrackerRecords, BlockedTrackers = title.BlockedTrackers, Origins = title.Origins, Wrapper = title.Wrapper, Recovery = title.Recovery,
            Conflicts = Distinct([.. known.Conflicts, .. present.SelectMany(entry => entry.Conflicts), .. parent?.Conflicts ?? [], .. changes]),
            Review = [.. Reviews.Where(review.Contains)],
        };
    }

    private static LegacyMessage Raise(LegacyMessage active, IReadOnlyList<LegacyMessage> present)
    {
        var raised = active.Copy();
        foreach (var tracker in present.Where(tracker => tracker.Whole("syncId") == active.Whole("syncId") && SameTarget(tracker, active)))
        {
            if (tracker.Decimal("lastChapterRead") > raised.Decimal("lastChapterRead")) raised.CopyField("lastChapterRead", tracker);
            if (tracker.Whole("totalChapters") > raised.Whole("totalChapters")) raised.CopyField("totalChapters", tracker);
        }
        return raised;
    }

    private static List<MergeConflict> PeerChanges(LibraryTitle title, Entry home, List<Entry> parts)
    {
        var changes = new List<MergeConflict>();
        var expected = home.IsParent ? OldShape.ParentRecord(title) : OldShape.PlainRecord(title);
        foreach (var field in new[] { "favorite", "dateAdded" }.Concat(OldShape.Personal).Concat(OldShape.Viewing))
            if (!expected.SameField(field, home.Header))
                changes.Add(new("peer:" + field, home.Key, expected.FieldTree(field), home.Header.FieldTree(field)));
        if (!Comparable(expected.Messages("tracking"), expected.Messages("tracking")).SameAs(Comparable(home.Tracking, expected.Messages("tracking"))))
            changes.Add(new("peer:tracking", home.Key, expected.FieldTree("tracking"), Trees(home.Tracking)));
        if (home.IsParent && !expected.FieldTree("mergedMangaReferences").SameAs(Trees(home.Edges)))
            changes.Add(new("peer:edges", home.Key, expected.FieldTree("mergedMangaReferences"), Trees(home.Edges)));
        foreach (var part in parts)
        {
            if (part.Favorite) changes.Add(new("peer:favorite", part.Key, JsonTree.False, JsonTree.True));
            if (part.Header.Has("categories")) changes.Add(new("peer:categories", part.Key, null, part.Header.FieldTree("categories")));
            if (part.Tracking.Count > 0) changes.Add(new("peer:tracking", part.Key, null, Trees(part.Tracking)));
        }
        return changes;

        static JsonTree Comparable(IReadOnlyList<LegacyMessage> trackers, IReadOnlyList<LegacyMessage> active) => Trees(trackers.Select(tracker =>
            active.Any(own => own.Whole("syncId") == tracker.Whole("syncId") && SameTarget(own, tracker))
                ? tracker.Without("lastChapterRead", "totalChapters") : tracker));
    }

    private static JsonTree Trees(IEnumerable<LegacyMessage> messages) => JsonTree.List(messages.Select(message => message.ToTree()));

    private static List<MergeConflict> Distinct(IEnumerable<MergeConflict> conflicts) =>
        [.. conflicts.DistinctBy(conflict => conflict.ToTree().Canonical())];
}
