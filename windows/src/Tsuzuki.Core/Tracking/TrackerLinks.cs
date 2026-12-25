using System.Globalization;

namespace Tsuzuki.Core.Tracking;

public sealed record TrackerLinkTarget(string Id, string Url);

public static class TrackerLinks
{
    public static TrackerLinkTarget? Resolve(string service, string stored)
    {
        var value = stored.Trim();
        if (value.Length == 0)
        {
            return null;
        }
        return service switch
        {
            "al" => Numeric(Extract(value, "anilist.co"), id => $"https://anilist.co/manga/{id}"),
            "mal" => Numeric(Extract(value, "myanimelist.net"), id => $"https://myanimelist.net/manga/{id}"),
            "kt" => Segment(Extract(value, "kitsu.app", "kitsu.io"), id => $"https://kitsu.app/manga/{id}"),
            "mu" => MangaUpdates(Extract(value, "mangaupdates.com")),
            _ => null,
        };
    }

    private static string? Extract(string value, params string[] hosts)
    {
        if (!value.StartsWith("http://", StringComparison.OrdinalIgnoreCase) && !value.StartsWith("https://", StringComparison.OrdinalIgnoreCase))
        {
            return value;
        }
        if (!Uri.TryCreate(value, UriKind.Absolute, out var uri) || !hosts.Any(host => uri.Host.EndsWith(host, StringComparison.OrdinalIgnoreCase)))
        {
            return null;
        }
        foreach (var part in uri.Query.TrimStart('?').Split('&', StringSplitOptions.RemoveEmptyEntries))
        {
            var cut = part.IndexOf('=');
            if (cut > 0 && Uri.UnescapeDataString(part[..cut]) == "id")
            {
                var found = Uri.UnescapeDataString(part[(cut + 1)..]);
                if (found.Length > 0)
                {
                    return found;
                }
            }
        }
        var path = uri.AbsolutePath.TrimEnd('/');
        var last = path.LastIndexOf('/');
        return last >= 0 ? path[(last + 1)..] : path.Length > 0 ? path : null;
    }

    private static TrackerLinkTarget? Numeric(string? id, Func<string, string> url) =>
        id is { Length: > 0 } value && value.All(char.IsAsciiDigit) ? new TrackerLinkTarget(value, url(value)) : null;

    private static TrackerLinkTarget? Segment(string? id, Func<string, string> url) =>
        id is { Length: > 0 } value ? new TrackerLinkTarget(value, url(value)) : null;

    private static TrackerLinkTarget? MangaUpdates(string? id)
    {
        if (id is not { Length: > 0 } value)
        {
            return null;
        }
        var lower = value.ToLowerInvariant();
        return lower.All(char.IsAsciiLetterOrDigit)
            ? lower.All(char.IsAsciiDigit)
                ? new TrackerLinkTarget(lower, $"https://www.mangaupdates.com/series.html?id={lower}")
                : new TrackerLinkTarget(lower, $"https://www.mangaupdates.com/series/{lower}")
            : null;
    }

    public static long FromBase36(string value)
    {
        ulong result = 0;
        foreach (var raw in value.Trim())
        {
            var digit = raw switch
            {
                >= '0' and <= '9' => (uint)(raw - '0'),
                >= 'A' and <= 'Z' => (uint)(raw - 'A' + 10),
                >= 'a' and <= 'z' => (uint)(raw - 'a' + 10),
                _ => throw new FormatException("Not a base 36 id: " + value),
            };
            result = result * 36 + digit;
        }
        return unchecked((long)result);
    }
}
