using System.Security.Cryptography;
using System.Text.Json;
using System.Text.Json.Nodes;
using Google.Protobuf;
using Tsuzuki.Core.Proto;
using Tsuzuki.Core.Storage;
using Tsuzuki.Core.Sync;
using Tsuzuki.Core.Tracking;
using Xunit;
using BackupMessage = Tsuzuki.Core.Proto.Backup;

namespace Tsuzuki.Core.Tests;

/// <summary>
/// The merge cases shared with the Android app: the hub holds one copy, the phone sends the other.
/// docs/swarm/merge-cases.md explains the file and how to change it in both repositories.
/// </summary>
public sealed class SyncMergeCasesTests : IDisposable
{
    private const string SharedFile = "cb67e923d99db9e51fa64bb31ac6291b8533507816beac643584f6d0d3984553";
    private const int UnknownField = 30001;

    private static readonly string FilePath = Path.Combine(AppContext.BaseDirectory, "Sync", "merge-cases.json");
    private static readonly JsonObject File = JsonNode.Parse(System.IO.File.ReadAllText(FilePath))!.AsObject();
    private static readonly long LastSync = (long)File["lastSync"]!;

    private readonly (LibraryDatabase Db, SqliteLibraryStore Store) _library = TestLib.NewLibrary();
    private readonly SyncEngine _engine;

    public SyncMergeCasesTests() => _engine = new SyncEngine(_library.Db, _library.Store);

    public void Dispose() => _library.Db.Dispose();

    public static TheoryData<string> Cases() => new(File["cases"]!.AsArray().Select(c => (string)c!["id"]!));

    [Fact]
    public void TheFileIsTheOneTheAndroidAppHas() =>
        Assert.Equal(SharedFile, Convert.ToHexStringLower(SHA256.HashData(System.IO.File.ReadAllBytes(FilePath))));

    [Theory]
    [MemberData(nameof(Cases))]
    public async Task TheHubKeepsWhatTheCaseSays(string id)
    {
        var test = File["cases"]!.AsArray().Single(c => (string)c!["id"]! == id)!.AsObject();
        var phone = Read(test["phone"]!);
        var other = Read(test["other"]!);
        var cursor = 0L;
        BackupMessage? met = null;
        if (test["base"] is { } together)
        {
            met = Read(together);
            cursor = (await _engine.Merge("phone", "Phone", met, 0, true, [])).Cursor;
            await UnlinkOnPc(met, other);
        }
        await _engine.Merge("other", "Other", other, cursor, met == null, Deleted(met, other));
        Assert.Equal(Text(other), Text(Stored()));

        var clockSetBack = (bool?)test["phoneClockSetBack"] == true;
        var full = met == null || clockSetBack;
        await _engine.Merge("phone", "Phone", full ? phone : Changed(phone, met!), cursor, full, Deleted(met, phone), chapterDelta: true, changedSince: clockSetBack ? 0 : null);

        var result = Stored();
        var actual = Text(result);
        var difference = test["knownDifferences"]?["pc"]?["gives"];
        Assert.True(Text(Read(difference ?? test["expected"]!)) == actual, $"{id} gives pc {Write(result, stamps: false, names: false)}");
        if (difference != null) Assert.NotEqual(Text(Read(test["expected"]!)), actual);
        Assert.True(test["pc"] != null && Text(Read(test["pc"]!), stamps: true) == Text(result, stamps: true),
            $"{id} gives pcRaw {Write(result, stamps: true, names: false)}");
    }

    private BackupMessage Stored()
    {
        var (backup, wire, _, _) = _engine.Snapshot();
        return backup ?? BackupMessage.Parser.ParseFrom(wire);
    }

    private async Task UnlinkOnPc(BackupMessage met, BackupMessage other)
    {
        var tracking = new TrackService(_library.Db, _library.Store, []);
        foreach (var manga in met.BackupManga)
        {
            var kept = other.BackupManga.Single(m => Key(m) == Key(manga)).Tracking;
            foreach (var link in manga.Tracking.Where(t => !kept.Any(k => k.SyncId == t.SyncId && k.MediaId == t.MediaId)))
            {
                var id = await _library.Store.FindMangaIdAsync(manga.Source, manga.Url, TestContext.Current.CancellationToken);
                await tracking.UnbindAsync(id!.Value, link.SyncId, TestContext.Current.CancellationToken);
            }
        }
    }

    private static List<long> Deleted(BackupMessage? met, BackupMessage now) => met == null
        ? []
        : met.BackupCategories.Select(c => c.Uid).Except(now.BackupCategories.Select(c => c.Uid)).ToList();

    private static BackupMessage Changed(BackupMessage phone, BackupMessage met)
    {
        var upload = phone.Clone();
        upload.BackupManga.Clear();
        foreach (var manga in phone.BackupManga)
        {
            var before = met.BackupManga.SingleOrDefault(m => Key(m) == Key(manga));
            var since = manga.Chapters.Where(c => c.LastModifiedAt >= LastSync).ToList();
            var newest = before?.Chapters.Select(c => c.Version).DefaultIfEmpty().Max() ?? 0;
            if (before != null && manga.Version <= before.Version && !since.Any(c => c.Version > newest)
                && manga.Chapters.Count <= before.Chapters.Count) continue;
            var sent = manga.Clone();
            sent.Chapters.Clear();
            sent.Chapters.AddRange(since);
            upload.BackupManga.Add(sent);
        }
        return upload;
    }

    private static string Key(BackupManga manga) => manga.Source + "|" + manga.Url;

    private static BackupMessage Read(JsonNode copy)
    {
        var backup = new BackupMessage();
        foreach (var category in Items(copy, "categories")) backup.BackupCategories.Add(Parse<BackupCategory>(category));
        foreach (var node in Items(copy, "manga"))
        {
            var manga = Parse<BackupManga>(node, "chapters", "tracking");
            foreach (var chapter in Items(node, "chapters")) manga.Chapters.Add(Parse<BackupChapter>(chapter));
            foreach (var link in Items(node, "tracking")) manga.Tracking.Add(Parse<BackupTracking>(link));
            backup.BackupManga.Add(manga);
        }
        return WithUnknown(backup, copy);
    }

    private static IEnumerable<JsonNode> Items(JsonNode node, string name) => node[name]?.AsArray().Select(n => n!) ?? [];

    private static T Parse<T>(JsonNode node, params string[] apart) where T : IMessage<T>, new()
    {
        var known = node.DeepClone().AsObject();
        known.Remove("unknown");
        foreach (var name in apart) known.Remove(name);
        return WithUnknown(JsonParser.Default.Parse<T>(known.ToJsonString()), node);
    }

    private static T WithUnknown<T>(T message, JsonNode node) where T : IMessage<T>, new()
    {
        if (node["unknown"] is not { } unknown) return message;
        using var bytes = new MemoryStream();
        message.WriteTo(bytes);
        using (var output = new CodedOutputStream(bytes, leaveOpen: true))
        {
            output.WriteTag(UnknownField, WireFormat.WireType.LengthDelimited);
            output.WriteString((string)unknown!);
        }
        return new MessageParser<T>(() => new T()).ParseFrom(bytes.ToArray());
    }

    private static string? Unknown(IMessage message)
    {
        var input = new CodedInputStream(message.ToByteArray());
        while (input.ReadTag() is var tag && tag != 0)
        {
            if (WireFormat.GetTagFieldNumber(tag) == UnknownField) return input.ReadString();
            input.SkipLastField();
        }
        return null;
    }

    private static string Text(BackupMessage backup, bool stamps = false) => Write(backup, stamps, names: true);

    private static string Write(BackupMessage backup, bool stamps, bool names)
    {
        JsonArray Categories(BackupManga manga) => names
            ? new JsonArray(backup.BackupCategories.Where(c => manga.Categories.Contains(c.Order)).Select(c => c.Name)
                .Order(StringComparer.Ordinal).Select(n => (JsonNode)n!).ToArray())
            : new JsonArray(manga.Categories.Order().Select(o => (JsonNode)o).ToArray());

        return Node(
            ("categories", Nodes(backup.BackupCategories.OrderBy(c => c.Name, StringComparer.Ordinal), c => Node(
                ("name", c.Name), ("uid", stamps ? c.Uid : 0), ("order", c.Order), ("unknown", Unknown(c)),
                ("version", stamps ? c.Version : 0), ("lastModifiedAt", stamps ? c.LastModifiedAt : 0)))),
            ("manga", Nodes(backup.BackupManga.OrderBy(Key, StringComparer.Ordinal), m => Node(
                ("source", m.Source.ToString()), ("url", m.Url), ("title", m.Title),
                ("description", m.Description), ("notes", m.Notes), ("favorite", m.HasFavorite && !m.Favorite ? JsonValue.Create(false) : null), ("categories", Categories(m)),
                ("tracking", Nodes(m.Tracking.OrderBy(t => t.SyncId).ThenBy(t => t.MediaId), t => Node(
                    ("syncId", t.SyncId), ("mediaId", t.MediaId), ("title", t.Title), ("lastChapterRead", t.LastChapterRead), ("status", t.Status),
                    ("score", t.Score), ("unknown", Unknown(t))))),
                ("history", Nodes(m.History.OrderBy(h => h.Url, StringComparer.Ordinal), h => Node(
                    ("url", h.Url), ("lastRead", h.LastRead), ("readDuration", h.ReadDuration)))),
                ("mergedMangaReferences", Nodes(m.MergedMangaReferences.OrderBy(r => r.MangaSourceId + "|" + r.MangaUrl, StringComparer.Ordinal), r => Node(
                    ("isInfoManga", r.IsInfoManga), ("getChapterUpdates", r.GetChapterUpdates), ("chapterSortMode", r.ChapterSortMode),
                    ("chapterPriority", r.ChapterPriority), ("downloadChapters", r.DownloadChapters), ("mergeUrl", r.MergeUrl),
                    ("mangaUrl", r.MangaUrl), ("mangaSourceId", r.MangaSourceId.ToString())))),
                ("chapters", Nodes(m.Chapters.OrderBy(c => c.Url, StringComparer.Ordinal).ThenBy(c => c.Name, StringComparer.Ordinal), c => Node(
                    ("url", c.Url), ("name", c.Name), ("chapterNumber", c.ChapterNumber), ("sourceOrder", c.SourceOrder), ("read", c.Read),
                    ("bookmark", c.Bookmark), ("lastPageRead", c.LastPageRead), ("unknown", Unknown(c)),
                    ("version", stamps ? c.Version : 0), ("lastModifiedAt", stamps ? c.LastModifiedAt : 0)))),
                ("unknown", Unknown(m)), ("version", stamps ? m.Version : 0), ("lastModifiedAt", stamps ? m.LastModifiedAt : 0)))),
            ("unknown", Unknown(backup))).ToJsonString(new JsonSerializerOptions { Encoder = System.Text.Encodings.Web.JavaScriptEncoder.UnsafeRelaxedJsonEscaping });
    }

    private static JsonArray Nodes<T>(IEnumerable<T> items, Func<T, JsonNode> node) => new(items.Select(node).ToArray());

    private static JsonObject Node(params (string Name, JsonNode? Value)[] fields)
    {
        var node = new JsonObject();
        foreach (var (name, value) in fields)
        {
            if (value is not null and not JsonArray { Count: 0 } && value.ToJsonString() is not ("0" or "\"\"") && (name == "favorite" || value.ToJsonString() != "false")) node[name] = value;
        }
        return node;
    }
}
