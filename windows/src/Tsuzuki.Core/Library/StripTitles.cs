namespace Tsuzuki.Core.Library;

/// <summary>Tells vertical strips from paged manga by the same tags and source names the Android app uses.</summary>
public static class StripTitles
{
    private static readonly string[] PagedTags = ["manga", "манга"];
    private static readonly string[] StripTags = ["long strip", "webtoon", "web comic", "manhwa", "манхва", "manhua", "маньхуа"];
    private static readonly string[] StripSources =
    [
        "mangatoon", "manmanga", "toomics", "webcomics", "webtoon", "hiperdex", "manhwa", "manytoon", "manwha",
        "skymanga", "toonily", "manhua",
    ];

    public static bool Matches(IReadOnlyList<string> genres, string sourceName)
    {
        if (genres.Any(g => g.Contains("long strip", StringComparison.OrdinalIgnoreCase)))
        {
            return true;
        }
        if (Any(genres, PagedTags))
        {
            return false;
        }
        return Any(genres, StripTags) || StripSources.Any(s => sourceName.Contains(s, StringComparison.OrdinalIgnoreCase));
    }

    private static bool Any(IReadOnlyList<string> genres, string[] words) =>
        genres.Any(g => words.Any(w => g.Contains(w, StringComparison.OrdinalIgnoreCase)));
}
