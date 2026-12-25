using System.Reflection;

namespace Tsuzuki.Core.Tracking;

public sealed record TrackerApps(string? AniList, string? MyAnimeList)
{
    public static TrackerApps OfThisBuild { get; } = new(Built("TsuzukiAniListId"), Built("TsuzukiMyAnimeListId"));

    private static string? Built(string key) => typeof(TrackerApps).Assembly
        .GetCustomAttributes<AssemblyMetadataAttribute>()
        .FirstOrDefault(a => a.Key == key)?.Value is { Length: > 0 } id ? id : null;
}
