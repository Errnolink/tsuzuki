using System.Buffers.Binary;
using System.Text;
using System.Text.Unicode;

namespace Tsuzuki.Core.Merging.Graph;

public enum FieldKind { Whole64, Whole32, Flag, Decimal, Text, Memo, Opaque, Message, TextList, Whole64List, OpaqueList, MessageList }

public sealed record FieldShape(int Number, string Name, FieldKind Kind, bool Optional = false, MessageShape? Inner = null, bool DefaultTrue = false);

public sealed class MessageShape
{
    private readonly Dictionary<int, FieldShape> byNumber;
    private readonly Dictionary<string, FieldShape> byName;

    private MessageShape(params FieldShape[] fields)
    {
        Fields = fields;
        byNumber = fields.ToDictionary(field => field.Number);
        byName = fields.ToDictionary(field => field.Name, StringComparer.Ordinal);
    }

    public IReadOnlyList<FieldShape> Fields { get; }
    public FieldShape? Find(int number) => byNumber.GetValueOrDefault(number);
    public FieldShape Field(string name) => byName[name];

    public static readonly MessageShape Chapter = new(
        new(1, "url", FieldKind.Text), new(2, "name", FieldKind.Text), new(3, "scanlator", FieldKind.Text, true),
        new(4, "read", FieldKind.Flag), new(5, "bookmark", FieldKind.Flag), new(6, "lastPageRead", FieldKind.Whole64),
        new(7, "dateFetch", FieldKind.Whole64), new(8, "dateUpload", FieldKind.Whole64), new(9, "chapterNumber", FieldKind.Decimal),
        new(10, "sourceOrder", FieldKind.Whole64), new(11, "lastModifiedAt", FieldKind.Whole64), new(12, "version", FieldKind.Whole64),
        new(13, "memo", FieldKind.Memo), new(905, "uploader", FieldKind.Text, true), new(906, "isUnavailable", FieldKind.Flag),
        new(907, "smartOrder", FieldKind.Whole32));

    public static readonly MessageShape History = new(
        new(1, "url", FieldKind.Text), new(2, "lastRead", FieldKind.Whole64), new(3, "readDuration", FieldKind.Whole64));

    public static readonly MessageShape Tracking = new(
        new(1, "syncId", FieldKind.Whole32), new(2, "libraryId", FieldKind.Whole64), new(3, "mediaIdInt", FieldKind.Whole32),
        new(4, "trackingUrl", FieldKind.Text), new(5, "title", FieldKind.Text), new(6, "lastChapterRead", FieldKind.Decimal),
        new(7, "totalChapters", FieldKind.Whole32), new(8, "score", FieldKind.Decimal), new(9, "status", FieldKind.Whole32),
        new(10, "startedReadingDate", FieldKind.Whole64), new(11, "finishedReadingDate", FieldKind.Whole64),
        new(12, "private", FieldKind.Flag), new(100, "mediaId", FieldKind.Whole64));

    public static readonly MessageShape Edge = new(
        new(1, "isInfoManga", FieldKind.Flag), new(2, "getChapterUpdates", FieldKind.Flag), new(3, "chapterSortMode", FieldKind.Whole32),
        new(4, "chapterPriority", FieldKind.Whole32), new(5, "downloadChapters", FieldKind.Flag), new(6, "mergeUrl", FieldKind.Text),
        new(7, "mangaUrl", FieldKind.Text), new(8, "mangaSourceId", FieldKind.Whole64));

    public static readonly MessageShape Manga = new(
        new(1, "source", FieldKind.Whole64), new(2, "url", FieldKind.Text), new(3, "title", FieldKind.Text),
        new(4, "artist", FieldKind.Text, true), new(5, "author", FieldKind.Text, true), new(6, "description", FieldKind.Text, true),
        new(7, "genre", FieldKind.TextList), new(8, "status", FieldKind.Whole32), new(9, "thumbnailUrl", FieldKind.Text, true),
        new(13, "dateAdded", FieldKind.Whole64), new(14, "viewer", FieldKind.Whole32),
        new(16, "chapters", FieldKind.MessageList, false, Chapter), new(17, "categories", FieldKind.Whole64List),
        new(18, "tracking", FieldKind.MessageList, false, Tracking), new(100, "favorite", FieldKind.Flag, DefaultTrue: true),
        new(101, "chapterFlags", FieldKind.Whole32), new(103, "viewer_flags", FieldKind.Whole32, true),
        new(104, "history", FieldKind.MessageList, false, History), new(105, "updateStrategy", FieldKind.Whole32),
        new(106, "lastModifiedAt", FieldKind.Whole64), new(107, "favoriteModifiedAt", FieldKind.Whole64, true),
        new(108, "excludedScanlators", FieldKind.TextList), new(109, "version", FieldKind.Whole64), new(110, "notes", FieldKind.Text),
        new(111, "initialized", FieldKind.Flag), new(112, "memo", FieldKind.Memo),
        new(600, "mergedMangaReferences", FieldKind.MessageList, false, Edge), new(601, "flatMetadata", FieldKind.Opaque, true),
        new(602, "customStatus", FieldKind.Whole32), new(603, "customThumbnailUrl", FieldKind.Text, true),
        new(800, "customTitle", FieldKind.Text, true), new(801, "customArtist", FieldKind.Text, true),
        new(802, "customAuthor", FieldKind.Text, true), new(804, "customDescription", FieldKind.Text, true),
        new(805, "customGenre", FieldKind.TextList), new(900, "mergedMangaUrl", FieldKind.Text, true),
        new(901, "scanlatorFilter", FieldKind.Text, true), new(902, "mergedMangaImageUrl", FieldKind.Text, true),
        new(903, "alternativeArtwork", FieldKind.Text, true), new(904, "mergeMangaList", FieldKind.OpaqueList));

    public static readonly MessageShape Backup = new(
        new(1, "backupManga", FieldKind.MessageList, false, Manga), new(2, "backupCategories", FieldKind.OpaqueList),
        new(101, "backupSources", FieldKind.OpaqueList), new(104, "backupPreferences", FieldKind.OpaqueList),
        new(105, "backupSourcePreferences", FieldKind.OpaqueList), new(106, "backupExtensionStores", FieldKind.OpaqueList),
        new(600, "backupSavedSearches", FieldKind.OpaqueList), new(610, "backupFeeds", FieldKind.OpaqueList),
        new(700, "wantedExtensions", FieldKind.Opaque, true));
}

public sealed record UnknownField(int Number, int WireType, byte[] Value);

public sealed class LegacyMessage(MessageShape shape)
{
    private static readonly UTF8Encoding StrictUtf8 = new(false, true);
    private const string EncodedMemo = "base64:";

    private readonly Dictionary<string, object> values = new(StringComparer.Ordinal);
    private readonly List<UnknownField> unknown = [];

    public MessageShape Shape { get; } = shape;
    public IReadOnlyList<UnknownField> Unknown => unknown;

    public bool Has(string name) => values.ContainsKey(name);
    public long Whole(string name) => values.TryGetValue(name, out var value) ? value is int small ? small : (long)value : 0;
    public float Decimal(string name) => values.TryGetValue(name, out var value) ? (float)value : 0;
    public string Text(string name) => values.TryGetValue(name, out var value) ? (string)value : "";
    public bool Flag(string name) => values.TryGetValue(name, out var value) ? (bool)value : Shape.Field(name).DefaultTrue;
    public byte[] Bytes(string name) => values.TryGetValue(name, out var value) ? (byte[])value : [];
    public IReadOnlyList<T> Items<T>(string name) => values.TryGetValue(name, out var value) ? (IReadOnlyList<T>)value : [];
    public IReadOnlyList<LegacyMessage> Messages(string name) => Items<LegacyMessage>(name);

    public bool IsAbsent(string name) => !values.TryGetValue(name, out var value) || value is 0 or 0L or "";

    public LegacyMessage Set(string name, object? value)
    {
        var field = Shape.Field(name);
        if (value is null || IsDefault(field, value)) values.Remove(name);
        else values[name] = value;
        return this;
    }

    public LegacyMessage CopyField(string name, LegacyMessage from) => Set(name, from.values.GetValueOrDefault(name));

    public LegacyMessage Copy()
    {
        var copy = new LegacyMessage(Shape);
        foreach (var (name, value) in values) copy.values[name] = value;
        copy.unknown.AddRange(unknown);
        return copy;
    }

    public LegacyMessage Without(params IEnumerable<string> names)
    {
        var copy = Copy();
        foreach (var name in names) copy.values.Remove(name);
        return copy;
    }

    public LegacyMessage WithoutUnknown()
    {
        var copy = Copy();
        copy.unknown.Clear();
        return copy;
    }

    public bool SameAs(LegacyMessage other)
    {
        if (ReferenceEquals(this, other)) return true;
        if (Shape != other.Shape || values.Count != other.values.Count || unknown.Count != other.unknown.Count) return false;
        foreach (var (name, value) in values)
            if (!other.values.TryGetValue(name, out var theirs) || !SameValue(value, theirs)) return false;
        return unknown.Zip(other.unknown).All(pair => pair.First.Number == pair.Second.Number && pair.First.WireType == pair.Second.WireType && pair.First.Value.AsSpan().SequenceEqual(pair.Second.Value));
    }

    public bool SameField(string name, LegacyMessage other) => values.TryGetValue(name, out var mine)
        ? other.values.TryGetValue(name, out var theirs) && SameValue(mine, theirs)
        : !other.values.ContainsKey(name);

    private static bool SameValue(object left, object right) => (left, right) switch
    {
        (byte[] first, byte[] second) => first.AsSpan().SequenceEqual(second),
        (IReadOnlyList<string> first, IReadOnlyList<string> second) => first.SequenceEqual(second),
        (IReadOnlyList<long> first, IReadOnlyList<long> second) => first.SequenceEqual(second),
        (IReadOnlyList<byte[]> first, IReadOnlyList<byte[]> second) => first.Count == second.Count && first.Zip(second).All(pair => pair.First.AsSpan().SequenceEqual(pair.Second)),
        (IReadOnlyList<LegacyMessage> first, IReadOnlyList<LegacyMessage> second) => first.Count == second.Count && first.Zip(second).All(pair => pair.First.SameAs(pair.Second)),
        _ => left.Equals(right),
    };

    private static bool IsDefault(FieldShape field, object value) => field.Kind switch
    {
        FieldKind.TextList => ((IReadOnlyList<string>)value).Count == 0,
        FieldKind.Whole64List => ((IReadOnlyList<long>)value).Count == 0,
        FieldKind.OpaqueList => ((IReadOnlyList<byte[]>)value).Count == 0,
        FieldKind.MessageList => ((IReadOnlyList<LegacyMessage>)value).Count == 0,
        FieldKind.Memo => value is byte[] bytes && (bytes.Length == 0 || bytes.AsSpan().SequenceEqual("{}"u8)),
        _ when field.Optional => false,
        FieldKind.Flag => (bool)value == field.DefaultTrue,
        FieldKind.Decimal => (float)value == 0,
        FieldKind.Text => ((string)value).Length == 0,
        FieldKind.Whole32 => (int)value == 0,
        FieldKind.Whole64 => (long)value == 0,
        _ => false,
    };

    public static string MemoToText(byte[] memo)
    {
        var asText = Utf8.IsValid(memo) && !memo.AsSpan().StartsWith("base64:"u8);
        return asText ? StrictUtf8.GetString(memo) : EncodedMemo + Convert.ToBase64String(memo);
    }

    public static byte[] MemoFromText(string text) => text.StartsWith(EncodedMemo, StringComparison.Ordinal)
        ? Convert.FromBase64String(text[EncodedMemo.Length..])
        : StrictUtf8.GetBytes(text);

    public JsonTree ToTree()
    {
        var tree = JsonTree.Map();
        foreach (var field in Shape.Fields)
            if (values.TryGetValue(field.Name, out var value)) tree.Put(field.Name, ValueTree(field, value));
        if (unknown.Count > 0)
            tree.Put("unknown", JsonTree.List(unknown.Select(field => JsonTree.Map()
                .Put("n", JsonTree.Of(field.Number)).Put("w", JsonTree.Of(field.WireType)).Put("b", JsonTree.Of(Convert.ToBase64String(field.Value))))));
        return tree;
    }

    public JsonTree FieldTree(string name)
    {
        var field = Shape.Field(name);
        if (values.TryGetValue(name, out var value)) return ValueTree(field, value);
        return field.Kind switch
        {
            FieldKind.Whole32 or FieldKind.Whole64 or FieldKind.Decimal => JsonTree.Of(0),
            FieldKind.Flag => JsonTree.Of(field.DefaultTrue),
            FieldKind.TextList or FieldKind.Whole64List or FieldKind.OpaqueList or FieldKind.MessageList => JsonTree.List([]),
            _ => JsonTree.Of(""),
        };
    }

    private static JsonTree ValueTree(FieldShape field, object value) => field.Kind switch
    {
        FieldKind.Whole64 => JsonTree.Of((long)value),
        FieldKind.Whole32 => JsonTree.Of((int)value),
        FieldKind.Flag => JsonTree.Of((bool)value),
        FieldKind.Decimal => JsonTree.Of((float)value),
        FieldKind.Text => JsonTree.Of((string)value),
        FieldKind.Memo => JsonTree.Of(MemoToText((byte[])value)),
        FieldKind.Opaque => JsonTree.Of(Convert.ToBase64String((byte[])value)),
        FieldKind.TextList => JsonTree.List(((IReadOnlyList<string>)value).Select(JsonTree.Of)),
        FieldKind.Whole64List => JsonTree.List(((IReadOnlyList<long>)value).Select(JsonTree.Of)),
        FieldKind.OpaqueList => JsonTree.List(((IReadOnlyList<byte[]>)value).Select(item => JsonTree.Of(Convert.ToBase64String(item)))),
        _ => JsonTree.List(((IReadOnlyList<LegacyMessage>)value).Select(item => item.ToTree())),
    };

    public static LegacyMessage FromTree(MessageShape shape, JsonTree tree)
    {
        tree.AsMap();
        var message = new LegacyMessage(shape);
        foreach (var field in shape.Fields)
        {
            if (tree[field.Name] is not { } value) continue;
            message.Set(field.Name, field.Kind switch
            {
                FieldKind.Whole64 => value.AsLong(),
                FieldKind.Whole32 => checked32(value.AsLong()),
                FieldKind.Flag => value.AsBool(),
                FieldKind.Decimal => value.AsFloat(),
                FieldKind.Text => value.AsText(),
                FieldKind.Memo => MemoFromText(value.AsText()),
                FieldKind.Opaque => Convert.FromBase64String(value.AsText()),
                FieldKind.TextList => value.AsList().Select(item => item.AsText()).ToList(),
                FieldKind.Whole64List => value.AsList().Select(item => item.AsLong()).ToList(),
                FieldKind.OpaqueList => value.AsList().Select(item => Convert.FromBase64String(item.AsText())).ToList(),
                _ => (object)value.AsList().Select(item => FromTree(field.Inner!, item)).ToList(),
            });
        }
        foreach (var item in tree["unknown"]?.AsList() ?? [])
        {
            var number = item.AsMap()["n"]?.AsLong() ?? 0;
            var wire = item["w"]?.AsLong() ?? 0;
            var bytes = Convert.FromBase64String(item["b"]?.AsText() ?? "");
            var fits = wire switch
            {
                0 => bytes.Length is > 0 and <= 10 && bytes[^1] < 0x80 && bytes.AsSpan(0, bytes.Length - 1).IndexOfAnyInRange((byte)0, (byte)0x7f) < 0,
                1 => bytes.Length == 8,
                2 => true,
                3 => IsGroup(bytes, number),
                5 => bytes.Length == 4,
                _ => false,
            };
            if (number is < 1 or > 0x1fffffff || !fits) throw new FormatException("An unknown field is damaged.");
            message.unknown.Add(new((int)number, (int)wire, bytes));
        }
        return message;

        static int checked32(long value) => value is >= int.MinValue and <= int.MaxValue ? (int)value : throw new FormatException("The number is not a whole 32-bit number.");
    }

    public static LegacyMessage Read(MessageShape shape, ReadOnlySpan<byte> data)
    {
        var message = new LegacyMessage(shape);
        var lists = new Dictionary<string, object>(StringComparer.Ordinal);
        var at = 0;
        while (at < data.Length)
        {
            var tag = Varint(data, ref at);
            var wire = (int)(tag & 7);
            if (tag >> 3 is 0 or > 0x1fffffff) throw new InvalidDataException("The backup holds a bad field number.");
            var number = (int)(tag >> 3);
            var start = at;
            ulong small = 0;
            ReadOnlySpan<byte> value;
            switch (wire)
            {
                case 0:
                    small = Varint(data, ref at);
                    value = data[start..at];
                    break;
                case 1:
                    value = Slice(data, ref at, 8);
                    break;
                case 2:
                    value = Slice(data, ref at, Varint(data, ref at));
                    break;
                case 5:
                    value = Slice(data, ref at, 4);
                    break;
                case 3:
                    SkipGroup(data, ref at, number, 0);
                    value = data[start..at];
                    break;
                default:
                    throw new InvalidDataException("The backup holds a field of an unsupported kind.");
            }
            var field = shape.Find(number);
            switch (field?.Kind, wire)
            {
                case (FieldKind.Whole64, 0): message.values[field!.Name] = (long)small; break;
                case (FieldKind.Whole32, 0): message.values[field!.Name] = (int)small; break;
                case (FieldKind.Flag, 0): message.values[field!.Name] = small != 0; break;
                case (FieldKind.Decimal, 5): message.values[field!.Name] = BinaryPrimitives.ReadSingleLittleEndian(value); break;
                case (FieldKind.Text, 2): message.values[field!.Name] = TextOf(value); break;
                case (FieldKind.Memo or FieldKind.Opaque, 2): message.values[field!.Name] = value.ToArray(); break;
                case (FieldKind.TextList, 2): Add(field!.Name, TextOf(value)); break;
                case (FieldKind.OpaqueList, 2): Add(field!.Name, value.ToArray()); break;
                case (FieldKind.MessageList, 2): Add(field!.Name, Read(field.Inner!, value)); break;
                case (FieldKind.Whole64List, 0): Add(field!.Name, (long)small); break;
                case (FieldKind.Whole64List, 2):
                    var inside = 0;
                    while (inside < value.Length) Add(field!.Name, (long)Varint(value, ref inside));
                    break;
                default: message.unknown.Add(new(number, wire, value.ToArray())); break;
            }
        }
        foreach (var (name, list) in lists) message.values[name] = list;
        foreach (var field in shape.Fields)
            if (message.values.TryGetValue(field.Name, out var value) && IsDefault(field, value)) message.values.Remove(field.Name);
        return message;

        void Add<T>(string name, T item)
        {
            if (!lists.TryGetValue(name, out var list)) lists[name] = list = new List<T>();
            ((List<T>)list).Add(item);
        }
    }

    private static string TextOf(ReadOnlySpan<byte> value)
    {
        try
        {
            return StrictUtf8.GetString(value);
        }
        catch (DecoderFallbackException)
        {
            throw new InvalidDataException("The backup holds text that is not valid UTF-8.");
        }
    }

    private static bool IsGroup(byte[] bytes, long number)
    {
        try
        {
            var at = 0;
            SkipGroup(bytes, ref at, number, 0);
            return at == bytes.Length;
        }
        catch (InvalidDataException)
        {
            return false;
        }
    }

    private static void SkipGroup(ReadOnlySpan<byte> data, scoped ref int at, long number, int depth)
    {
        if (depth > 64) throw new InvalidDataException("The backup holds groups that are nested too deep.");
        while (true)
        {
            var tag = Varint(data, ref at);
            var inner = (long)(tag >> 3);
            if (inner is < 1 or > 0x1fffffff) throw new InvalidDataException("The backup holds a bad field number.");
            switch (tag & 7)
            {
                case 0: Varint(data, ref at); break;
                case 1: Slice(data, ref at, 8); break;
                case 2: Slice(data, ref at, Varint(data, ref at)); break;
                case 3: SkipGroup(data, ref at, inner, depth + 1); break;
                case 4 when inner == number: return;
                case 5: Slice(data, ref at, 4); break;
                default: throw new InvalidDataException("The backup holds a field of an unsupported kind.");
            }
        }
    }

    private static ulong Varint(ReadOnlySpan<byte> data, scoped ref int at)
    {
        ulong value = 0;
        for (var shift = 0; shift < 70; shift += 7)
        {
            if (at >= data.Length) throw new InvalidDataException("The backup ends too early.");
            var part = data[at++];
            if (shift < 64) value |= (ulong)(part & 0x7f) << shift;
            if (part < 0x80) return value;
        }
        throw new InvalidDataException("The backup holds a number that is too long.");
    }

    private static ReadOnlySpan<byte> Slice(ReadOnlySpan<byte> data, scoped ref int at, ulong length)
    {
        if (length > (ulong)(data.Length - at)) throw new InvalidDataException("The backup ends too early.");
        var slice = data.Slice(at, (int)length);
        at += (int)length;
        return slice;
    }

    public byte[] Write()
    {
        using var output = new MemoryStream();
        Span<byte> four = stackalloc byte[4];
        foreach (var field in Shape.Fields)
        {
            if (!values.TryGetValue(field.Name, out var value)) continue;
            switch (field.Kind)
            {
                case FieldKind.Whole64: Number(field.Number, (ulong)(long)value); break;
                case FieldKind.Whole32: Number(field.Number, (ulong)(int)value); break;
                case FieldKind.Flag: Number(field.Number, (bool)value ? 1UL : 0); break;
                case FieldKind.Decimal:
                    BinaryPrimitives.WriteSingleLittleEndian(four, (float)value);
                    Tag(field.Number, 5);
                    output.Write(four);
                    break;
                case FieldKind.Text: Block(field.Number, StrictUtf8.GetBytes((string)value)); break;
                case FieldKind.Memo or FieldKind.Opaque: Block(field.Number, (byte[])value); break;
                case FieldKind.TextList: foreach (var item in (IReadOnlyList<string>)value) Block(field.Number, StrictUtf8.GetBytes(item)); break;
                case FieldKind.Whole64List: foreach (var item in (IReadOnlyList<long>)value) Number(field.Number, (ulong)item); break;
                case FieldKind.OpaqueList: foreach (var item in (IReadOnlyList<byte[]>)value) Block(field.Number, item); break;
                default: foreach (var item in (IReadOnlyList<LegacyMessage>)value) Block(field.Number, item.Write()); break;
            }
        }
        foreach (var field in unknown)
        {
            if (field.WireType == 2) Block(field.Number, field.Value);
            else
            {
                Tag(field.Number, field.WireType);
                output.Write(field.Value);
            }
        }
        return output.ToArray();

        void Tag(int number, int wire) => Raw((ulong)number << 3 | (uint)wire);
        void Number(int number, ulong value)
        {
            Tag(number, 0);
            Raw(value);
        }
        void Block(int number, byte[] value)
        {
            Tag(number, 2);
            Raw((ulong)value.Length);
            output.Write(value);
        }
        void Raw(ulong value)
        {
            for (; value >= 0x80; value >>= 7) output.WriteByte((byte)(value | 0x80));
            output.WriteByte((byte)value);
        }
    }
}
