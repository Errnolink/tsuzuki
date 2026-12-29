using System.IO.Compression;
using System.Text.Json;
using Google.Protobuf;

namespace Tsuzuki.Core.Extensions;

public enum ContentWarning
{
    Unspecified = 0,
    Safe = 1,
    Mixed = 2,
    Nsfw = 3,
}

public sealed record StoreSource(long Id, string Name, string Language, string? HomeUrl);

public sealed record StoreExtension(
    string Name,
    string Package,
    string ApkUrl,
    string? IconUrl,
    string Lib,
    long VersionCode,
    string VersionName,
    ContentWarning Warning,
    IReadOnlyList<StoreSource> Sources)
{
    public string Language => Sources.Select(s => s.Language).Distinct().Count() > 1 ? "all" : Sources.FirstOrDefault()?.Language ?? "all";
}

public sealed record StoreIndex(string Name, string? BadgeLabel, string? SigningKey, IReadOnlyList<StoreExtension> Extensions)
{
    internal string? ListUrl { get; init; }
    internal string? StoreUrl { get; init; }
}

public static class ExtensionIndex
{
    public static StoreIndex Parse(byte[] data, Uri indexUrl, bool isList = false)
    {
        var bytes = data.Length > 2 && data[0] == 0x1f && data[1] == 0x8b ? Gunzip(data) : data;
        var first = bytes.SkipWhile(b => b is (byte)' ' or (byte)'\n' or (byte)'\r' or (byte)'\t' or 0xEF or 0xBB or 0xBF).FirstOrDefault();
        return first is (byte)'[' or (byte)'{' ? ParseJson(bytes, indexUrl, isList) : isList ? ParseProtoList(bytes) : ParseProto(bytes);
    }

    private static byte[] Gunzip(byte[] data)
    {
        using var input = new GZipStream(new MemoryStream(data), CompressionMode.Decompress);
        using var output = new MemoryStream();
        input.CopyTo(output);
        return output.ToArray();
    }

    private static StoreIndex ParseProto(byte[] bytes)
    {
        string name = string.Empty, badge = string.Empty, key = string.Empty;
        var extensions = new List<StoreExtension>();
        var input = new CodedInputStream(bytes);
        uint tag;
        while ((tag = input.ReadTag()) != 0)
        {
            switch (WireFormat.GetTagFieldNumber(tag))
            {
                case 1: name = input.ReadString(); break;
                case 2: badge = input.ReadString(); break;
                case 3: key = input.ReadString(); break;
                case 101:
                    var list = new CodedInputStream(input.ReadBytes().ToByteArray());
                    uint inner;
                    while ((inner = list.ReadTag()) != 0)
                    {
                        if (WireFormat.GetTagFieldNumber(inner) == 1)
                        {
                            extensions.Add(ReadExtension(list.ReadBytes().ToByteArray()));
                        }
                        else
                        {
                            list.SkipLastField();
                        }
                    }
                    break;
                case 102: return new StoreIndex(name, badge.Length > 0 ? badge : null, key.Length > 0 ? key : null, extensions) { ListUrl = input.ReadString() };
                default: input.SkipLastField(); break;
            }
        }
        return new StoreIndex(name, badge.Length > 0 ? badge : null, key.Length > 0 ? key : null, extensions);
    }

    private static StoreIndex ParseProtoList(byte[] bytes)
    {
        var extensions = new List<StoreExtension>();
        var input = new CodedInputStream(bytes);
        uint tag;
        while ((tag = input.ReadTag()) != 0)
        {
            if (WireFormat.GetTagFieldNumber(tag) == 1)
            {
                extensions.Add(ReadExtension(input.ReadBytes().ToByteArray()));
            }
            else
            {
                input.SkipLastField();
            }
        }
        return new StoreIndex(string.Empty, null, null, extensions);
    }

    private static StoreExtension ReadExtension(byte[] bytes)
    {
        string name = string.Empty, package = string.Empty, apk = string.Empty, lib = string.Empty, versionName = string.Empty;
        string? icon = null;
        long versionCode = 0;
        var warning = ContentWarning.Unspecified;
        var sources = new List<StoreSource>();
        var input = new CodedInputStream(bytes);
        uint tag;
        while ((tag = input.ReadTag()) != 0)
        {
            switch (WireFormat.GetTagFieldNumber(tag))
            {
                case 1: name = input.ReadString(); break;
                case 2: package = input.ReadString(); break;
                case 3:
                    var resources = new CodedInputStream(input.ReadBytes().ToByteArray());
                    uint r;
                    while ((r = resources.ReadTag()) != 0)
                    {
                        switch (WireFormat.GetTagFieldNumber(r))
                        {
                            case 1: apk = resources.ReadString(); break;
                            case 2: icon = resources.ReadString(); break;
                            default: resources.SkipLastField(); break;
                        }
                    }
                    break;
                case 4: lib = input.ReadString(); break;
                case 5: versionCode = input.ReadInt64(); break;
                case 6: versionName = input.ReadString(); break;
                case 7: warning = (ContentWarning)input.ReadEnum(); break;
                case 8: sources.Add(ReadSource(input.ReadBytes().ToByteArray())); break;
                default: input.SkipLastField(); break;
            }
        }
        return new StoreExtension(name, package, apk, icon, lib, versionCode, versionName, warning, sources);
    }

    private static StoreSource ReadSource(byte[] bytes)
    {
        long id = 0;
        string name = string.Empty, language = string.Empty;
        string? home = null;
        var input = new CodedInputStream(bytes);
        uint tag;
        while ((tag = input.ReadTag()) != 0)
        {
            switch (WireFormat.GetTagFieldNumber(tag))
            {
                case 1: id = input.ReadInt64(); break;
                case 2: name = input.ReadString(); break;
                case 3: language = input.ReadString(); break;
                case 4: home = input.ReadString(); break;
                default: input.SkipLastField(); break;
            }
        }
        return new StoreSource(id, name, language, home);
    }

    private static StoreIndex ParseJson(byte[] bytes, Uri indexUrl, bool isList)
    {
        using var document = JsonDocument.Parse(bytes);
        var root = document.RootElement;
        var entries = root;
        var name = indexUrl.Host;
        string? key = null, badge = null;
        if (root.ValueKind == JsonValueKind.Object)
        {
            if (!isList && root.TryGetProperty("meta", out var meta) && meta.ValueKind == JsonValueKind.Object && Text(meta, "name") is { Length: > 0 } legacyName)
            {
                var legacy = new StoreIndex(legacyName, Optional(meta, "shortName"), Optional(meta, "signingKeyFingerprint"), []);
                return (Optional(root, "index_v2") ?? Optional(meta, "index_v2")) is { } store ? legacy with { StoreUrl = store } : legacy with { ListUrl = "index.min.json" };
            }
            if (isList)
            {
                if (!root.TryGetProperty("extensions", out entries)) throw new InvalidDataException("The store's index doesn't contain an extension list.");
            }
            else
            {
            name = Optional(root, "name") ?? name;
            key = Optional(root, "signingKey");
            badge = Optional(root, "badgeLabel");
            if (Optional(root, "extensionListUrl") is { } pointer)
            {
                return new StoreIndex(name, badge, key, []) { ListUrl = pointer };
            }
            var listRoot = root.TryGetProperty("extensionList", out var nested) ? nested : root;
            if (listRoot.ValueKind != JsonValueKind.Object || !listRoot.TryGetProperty("extensions", out entries))
            {
                throw new InvalidDataException("The store's index doesn't contain an extension list.");
            }
            }
        }
        if (entries.ValueKind != JsonValueKind.Array) throw new InvalidDataException("Invalid extension list.");
        var baseUrl = new Uri(indexUrl, ".");
        var extensions = new List<StoreExtension>();
        foreach (var entry in entries.EnumerateArray())
        {
            if (entry.ValueKind != JsonValueKind.Object) throw new InvalidDataException("Invalid extension entry.");
            var v2 = entry.TryGetProperty("resources", out var resources) && resources.ValueKind == JsonValueKind.Object;
            var package = Text(entry, v2 ? "packageName" : "pkg");
            var apk = v2 ? Text(resources, "apkUrl") : Text(entry, "apk");
            if (package.Length == 0 || apk.Length == 0)
            {
                continue;
            }
            var sources = new List<StoreSource>();
            if (entry.TryGetProperty("sources", out var list) && list.ValueKind == JsonValueKind.Array)
            {
                foreach (var source in list.EnumerateArray())
                {
                    var id = source.TryGetProperty("id", out var raw) ? raw.ValueKind == JsonValueKind.Number ? raw.GetInt64() : long.TryParse(raw.GetString(), out var parsed) ? parsed : 0 : 0;
                    sources.Add(new StoreSource(id, Text(source, "name"), Text(source, v2 ? "language" : "lang"), Text(source, v2 ? "homeUrl" : "baseUrl")));
                }
            }
            var nsfw = entry.TryGetProperty("nsfw", out var flag) && flag.ValueKind == JsonValueKind.Number && flag.GetInt32() == 1;
            var warning = nsfw ? ContentWarning.Nsfw : ContentWarning.Safe;
            if (v2 && entry.TryGetProperty("contentWarning", out var rawWarning))
            {
                warning = rawWarning.ValueKind == JsonValueKind.Number ? (ContentWarning)rawWarning.GetInt32() : rawWarning.GetString() switch
                {
                    "CONTENT_WARNING_NSFW" or "NSFW" => ContentWarning.Nsfw,
                    "CONTENT_WARNING_MIXED" or "MIXED" => ContentWarning.Mixed,
                    "CONTENT_WARNING_SAFE" or "SAFE" => ContentWarning.Safe,
                    _ => ContentWarning.Unspecified,
                };
            }
            var version = Text(entry, v2 ? "versionName" : "version");
            var icon = v2 ? Optional(resources, "iconUrl") : "icon/" + package + ".png";
            extensions.Add(new StoreExtension(
                Text(entry, "name").Replace("Tachiyomi: ", string.Empty),
                package,
                new Uri(baseUrl, v2 ? apk : "apk/" + apk).ToString(),
                icon is null ? null : new Uri(baseUrl, icon).ToString(),
                v2 ? Text(entry, "extensionLib") : string.Join('.', version.Split('.').Take(2)),
                entry.TryGetProperty(v2 ? "versionCode" : "code", out var code) && code.ValueKind == JsonValueKind.Number ? code.GetInt64() : 0,
                version,
                warning,
                sources));
        }
        if (entries.GetArrayLength() > 0 && extensions.Count == 0) throw new InvalidDataException("Invalid extension list.");
        return new StoreIndex(name, badge, key, extensions);
    }

    private static string? Optional(JsonElement element, string name) =>
        Text(element, name) is { Length: > 0 } value ? value : null;

    private static string Text(JsonElement element, string name) =>
        element.TryGetProperty(name, out var value) && value.ValueKind == JsonValueKind.String ? value.GetString() ?? string.Empty : string.Empty;
}
