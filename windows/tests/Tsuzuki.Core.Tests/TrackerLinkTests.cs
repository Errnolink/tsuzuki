using Tsuzuki.Core.Tracking;
using Xunit;

namespace Tsuzuki.Core.Tests;

public sealed class TrackerLinkTests
{
    [Theory]
    [InlineData("al", "30013", "30013", "https://anilist.co/manga/30013")]
    [InlineData("al", " https://anilist.co/manga/30013 ", "30013", "https://anilist.co/manga/30013")]
    [InlineData("mal", "2488", "2488", "https://myanimelist.net/manga/2488")]
    [InlineData("mal", "https://myanimelist.net/manga/2488", "2488", "https://myanimelist.net/manga/2488")]
    [InlineData("kt", "promise-cinderella", "promise-cinderella", "https://kitsu.app/manga/promise-cinderella")]
    [InlineData("kt", "12345", "12345", "https://kitsu.app/manga/12345")]
    [InlineData("kt", "https://kitsu.app/manga/promise-cinderella", "promise-cinderella", "https://kitsu.app/manga/promise-cinderella")]
    [InlineData("mu", "97103", "97103", "https://www.mangaupdates.com/series.html?id=97103")]
    [InlineData("mu", "8kzzzqx", "8kzzzqx", "https://www.mangaupdates.com/series/8kzzzqx")]
    [InlineData("mu", "8KZZZQX", "8kzzzqx", "https://www.mangaupdates.com/series/8kzzzqx")]
    [InlineData("mu", "https://www.mangaupdates.com/series.html?id=97103", "97103", "https://www.mangaupdates.com/series.html?id=97103")]
    [InlineData("mu", "https://www.mangaupdates.com/series/8kzzzqx", "8kzzzqx", "https://www.mangaupdates.com/series/8kzzzqx")]
    public void Stored_values_resolve_to_canonical_ids_and_urls(string service, string stored, string id, string url)
    {
        var resolved = TrackerLinks.Resolve(service, stored);
        Assert.NotNull(resolved);
        Assert.Equal(id, resolved.Id);
        Assert.Equal(url, resolved.Url);
    }

    [Theory]
    [InlineData("al", "")]
    [InlineData("al", "not-a-number")]
    [InlineData("mal", "abc")]
    [InlineData("mu", "series with spaces")]
    [InlineData("al", "https://myanimelist.net/manga/2488")]
    [InlineData("mu", "https://anilist.co/manga/30013")]
    [InlineData("zz", "30013")]
    public void Unusable_values_do_not_resolve(string service, string stored)
    {
        Assert.Null(TrackerLinks.Resolve(service, stored));
    }

    [Fact]
    public void A_trailing_slash_on_a_stored_url_still_resolves()
    {
        var resolved = TrackerLinks.Resolve("al", "https://anilist.co/manga/30013/");
        Assert.Equal("30013", resolved!.Id);
    }

    [Theory]
    [InlineData("10", 36)]
    [InlineData("zz", 1295)]
    [InlineData("8kzzzqx", 18_684_048_057)]
    public void Base_36_ids_decode_to_legacy_numbers(string value, long expected)
    {
        Assert.Equal(expected, TrackerLinks.FromBase36(value));
    }
}
