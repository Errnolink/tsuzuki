namespace Tsuzuki.Core.Merging.Graph;

internal static class MergeManifest
{
    public const string Entry = "tsuzukiMerge";

    public static byte[] Attach(byte[] memo, LibraryTitle title)
    {
        var manifest = JsonTree.Map().Put("v", JsonTree.Of(1)).Put("title", title.ToManifestTree());
        var text = LegacyMessage.MemoToText(memo);
        var own = memo.Length == 0 ? JsonTree.Map() : ObjectOrNull(text);
        if (own is null || (memo.Length > 0 && own.ToString() != text)) manifest.Put("memo", JsonTree.Of(text));
        return LegacyMessage.MemoFromText((own ?? JsonTree.Map()).Put(Entry, manifest).ToString());
    }

    public static (byte[] Memo, JsonTree? Manifest) Detach(byte[] memo)
    {
        if (memo.Length == 0 || ObjectOrNull(LegacyMessage.MemoToText(memo)) is not { } tree || tree[Entry] is not { } manifest) return (memo, null);
        return (LegacyMessage.MemoFromText(tree.Without(Entry).ToString()), manifest);
    }

    public static byte[] Restore(byte[] rest, JsonTree manifest)
    {
        if (manifest["memo"]?.AsText() is not { } stored) return rest;
        var tree = ObjectOrNull(stored);
        var present = rest.Length == 0 ? JsonTree.Map() : JsonTree.Parse(LegacyMessage.MemoToText(rest));
        return tree is not null && !tree.SameAs(present) ? rest : LegacyMessage.MemoFromText(stored);
    }

    /// <summary>What an old app added beside a stored memo that is no object, and so has no place in it.</summary>
    public static MergeConflict? Lost(byte[] rest, JsonTree manifest)
    {
        if (manifest["memo"]?.AsText() is not { } stored || ObjectOrNull(stored) is not null || rest.Length == 0) return null;
        var added = JsonTree.Parse(LegacyMessage.MemoToText(rest));
        return added.IsEmpty ? null : new("peer:memo", default!, JsonTree.Of(stored), added);
    }

    public static bool IsNewer(JsonTree manifest) =>
        manifest.Kind == JsonKind.Map && manifest["v"] is { Kind: JsonKind.Number } version && !version.Scalar.StartsWith('-') && Number(version) is null or > 1;

    public static LibraryTitle? Read(JsonTree manifest, OriginKey carrier)
    {
        if (manifest.Kind != JsonKind.Map || manifest["v"] is not { Kind: JsonKind.Number } version || Number(version) != 1) return null;
        try
        {
            _ = manifest["memo"] is { } memo ? LegacyMessage.MemoFromText(memo.AsText()) : null;
            var title = LibraryTitle.FromTree(manifest["title"] ?? throw new FormatException("The manifest has no title."));
            var keys = title.Origins.Select(origin => origin.Key).ToHashSet();
            var sound = title.Origins.Count > 0
                && title.Owner == carrier
                && title.Origins[0].Key == carrier
                && title.Origins[0].Role == OriginRole.Primary
                && title.Origins.Skip(1).All(origin => origin.Role != OriginRole.Primary)
                && keys.Count == title.Origins.Count
                && keys.All(key => key.Source != OriginKey.MergedSource)
                && keys.Contains(title.InfoOrigin)
                && title.Wrapper is null or { Key.Source: OriginKey.MergedSource };
            return sound ? title : null;
        }
        catch (FormatException)
        {
            return null;
        }
    }

    public static OriginKey? NamedOwner(JsonTree manifest)
    {
        try
        {
            return manifest.Kind == JsonKind.Map && manifest["title"] is { Kind: JsonKind.Map } title ? OriginKey.FromTree(title["owner"]) : null;
        }
        catch (FormatException)
        {
            return null;
        }
    }

    private static long? Number(JsonTree tree)
    {
        try
        {
            return tree.AsLong();
        }
        catch (FormatException)
        {
            return JsonTree.CanonicalNumber(tree.Scalar).Contains("e-", StringComparison.Ordinal) ? 0 : null;
        }
    }

    private static JsonTree? ObjectOrNull(string text) =>
        text.AsSpan().TrimStart(" \t\r\n").StartsWith('{') && JsonTree.TryParse(text) is { Kind: JsonKind.Map } tree ? tree : null;
}
