using System.Text.RegularExpressions;
using Tsuzuki.Core.Library;
using Tsuzuki.Core.Storage;
using Tsuzuki.Core.Tracking;

namespace Tsuzuki.Core.Sources.MangaDex;

public static class MangaDexLinkFeed
{
    private static Func<string, MangaAttributes, Task>? observer;

    public static void Register(Func<string, MangaAttributes, Task> observer) => MangaDexLinkFeed.observer = observer;

    public static void Clear() => observer = null;

    public static Task PublishAsync(string uuid, MangaAttributes attributes) =>
        observer?.Invoke(uuid, attributes) ?? Task.CompletedTask;
}

public sealed record MangaDexLink(string Service, string ExternalId, long FetchedAt);

public sealed record MangaDexTitleLinks(string Uuid, string? ContentRating, IReadOnlyList<MangaDexLink> Links, long FetchedAt);

public sealed partial class MangaDexLinkStore(LibraryDatabase db, ILibraryStore library)
{
    public const string SummaryKey = "autotrack_summary";
    public const string CursorKey = "autotrack_cursor";
    public const string CountsKey = "autotrack_counts";
    public const string RunKey = "autotrack_run";
    public const int MissDays = 30;

    private const string Schema = """
        CREATE TABLE IF NOT EXISTS mangadex_titles(
            manga_id TEXT PRIMARY KEY,
            content_rating TEXT,
            fetched_at INTEGER NOT NULL);
        CREATE TABLE IF NOT EXISTS mangadex_links(
            manga_id TEXT NOT NULL,
            service TEXT NOT NULL,
            external_id TEXT NOT NULL,
            fetched_at INTEGER NOT NULL,
            PRIMARY KEY(manga_id, service));
        CREATE TABLE IF NOT EXISTS mangadex_link_misses(
            manga_id TEXT NOT NULL,
            service TEXT NOT NULL,
            missed_at INTEGER NOT NULL,
            external_id TEXT,
            PRIMARY KEY(manga_id, service));
        """;

    private static readonly HashSet<long> MangaDexSources = [.. MangaDexIds.ExtensionLanguages.Select(MangaDexIds.For)];
    private static readonly string MangaDexSourceList = string.Join(",", MangaDexSources);

    internal static string CanonicalUrl(long source, string url)
    {
        if (!url.EndsWith('/') || !url.StartsWith("/manga/", StringComparison.Ordinal) || !MangaDexSources.Contains(source)) return url;
        var trimmed = url.TrimEnd('/');
        return trimmed.Length == 43 && Guid.TryParseExact(trimmed.AsSpan(7), "D", out _) ? trimmed : url;
    }

    private bool ready;

    public async Task StoreAsync(string uuid, string? contentRating, IEnumerable<KeyValuePair<string, string>>? links, DateTimeOffset at)
    {
        await EnsureAsync().ConfigureAwait(false);
        var fetched = at.ToUnixTimeSeconds();
        var rows = links?.ToList() ?? [];
        await db.WriteAsync(conn =>
        {
            conn.ExecuteNonQuery("INSERT INTO mangadex_titles(manga_id, content_rating, fetched_at) VALUES ($m, $r, $f) ON CONFLICT(manga_id) DO UPDATE SET content_rating = $r, fetched_at = $f",
                ("$m", uuid), ("$r", contentRating), ("$f", fetched));
            conn.ExecuteNonQuery("DELETE FROM mangadex_links WHERE manga_id = $m", ("$m", uuid));
            foreach (var (service, externalId) in rows)
            {
                conn.ExecuteNonQuery("INSERT OR REPLACE INTO mangadex_links(manga_id, service, external_id, fetched_at) VALUES ($m, $s, $e, $f)",
                    ("$m", uuid), ("$s", service), ("$e", externalId), ("$f", fetched));
            }
            return 0;
        }).ConfigureAwait(false);
    }

    public async Task<MangaDexTitleLinks?> GetAsync(string uuid)
    {
        await EnsureAsync().ConfigureAwait(false);
        return await db.ReadAsync(conn =>
        {
            string? rating = null;
            long fetched = 0;
            foreach (var row in conn.Query("SELECT content_rating, fetched_at FROM mangadex_titles WHERE manga_id = $m", ("$m", uuid)))
            {
                rating = row.TextOrNull("content_rating");
                fetched = row.Long("fetched_at");
            }
            if (rating is null && fetched == 0)
            {
                return null;
            }
            var links = conn.Query("SELECT service, external_id, fetched_at FROM mangadex_links WHERE manga_id = $m ORDER BY service", ("$m", uuid))
                .Select(r => new MangaDexLink(r.Text("service"), r.Text("external_id"), r.Long("fetched_at")))
                .ToList();
            return new MangaDexTitleLinks(uuid, rating, links, fetched);
        }).ConfigureAwait(false);
    }

    /// <param name="externalId">The entry MangaDex named for the service, or null when it named none.</param>
    public Task MissAsync(string uuid, string service, string? externalId, DateTimeOffset at) =>
        RunAsync(conn => conn.ExecuteNonQuery(
            "INSERT OR REPLACE INTO mangadex_link_misses(manga_id, service, external_id, missed_at) VALUES ($m, $s, $e, $a)",
            ("$m", uuid), ("$s", service), ("$e", externalId), ("$a", at.ToUnixTimeSeconds())));

    /// <summary>True while the miss is less than thirty days old and MangaDex still names the same entry, or still none. A fresh answer with another entry ends it.</summary>
    public async Task<bool> MissedAsync(string uuid, string service, string? externalId, DateTimeOffset now)
    {
        await EnsureAsync().ConfigureAwait(false);
        var limit = now.AddDays(-MissDays).ToUnixTimeSeconds();
        return await db.ReadAsync(conn => conn.Scalar<long>(
            "SELECT EXISTS(SELECT 1 FROM mangadex_link_misses WHERE manga_id = $m AND service = $s AND missed_at > $l AND COALESCE(external_id, '') = $e)",
            ("$m", uuid), ("$s", service), ("$l", limit), ("$e", externalId ?? string.Empty)) > 0).ConfigureAwait(false);
    }

    public Task ClearMissAsync(string uuid, string service) =>
        RunAsync(conn => conn.ExecuteNonQuery("DELETE FROM mangadex_link_misses WHERE manga_id = $m AND service = $s", ("$m", uuid), ("$s", service)));

    public async Task<string?> ResolveUuidAsync(long mangaId)
    {
        var manga = await library.GetMangaAsync(mangaId).ConfigureAwait(false);
        if (manga is null)
        {
            return null;
        }
        if (manga.Source == LibraryRefresher.MergedSourceId || (db.MergeStore && manga.MergedRefs.Count > 0))
        {
            foreach (var child in manga.MergedRefs)
            {
                if (MangaDexSources.Contains(child.Source) && UuidFromUrl(child.Url) is { } uuid)
                {
                    return uuid;
                }
            }
            return null;
        }
        return MangaDexSources.Contains(manga.Source) ? UuidFromUrl(manga.Url) : null;
    }

    public async Task<IReadOnlyList<long>> ResolveMangaIdsAsync(string uuid)
    {
        await EnsureAsync().ConfigureAwait(false);
        var url = "/manga/" + uuid;
        return await db.ReadAsync(conn =>
        {
            var ids = new List<long>();
            foreach (var row in conn.Query($"SELECT id FROM manga WHERE favorite = 1 AND source IN ({MangaDexSourceList}) AND url = $u", ("$u", url)))
            {
                ids.Add(row.Long("id"));
            }
            foreach (var row in conn.Query(
                $"SELECT r.parent_id FROM merged_ref r JOIN manga p ON p.id = r.parent_id WHERE p.favorite = 1 AND r.child_source IN ({MangaDexSourceList}) AND r.child_url = $u", ("$u", url)))
            {
                if (!ids.Contains(row.Long("parent_id")))
                {
                    ids.Add(row.Long("parent_id"));
                }
            }
            return (IReadOnlyList<long>)ids;
        }).ConfigureAwait(false);
    }

    public async Task<string?> ReadMetaAsync(string key)
    {
        var value = await db.GetMetaAsync(key).ConfigureAwait(false);
        return value.Length > 0 ? value : null;
    }

    public Task WriteMetaAsync(string key, string value) => db.SetMetaAsync(key, value);

    public Task RemoveMetaAsync(string key) => db.WriteAsync(conn =>
    {
        conn.ExecuteNonQuery("DELETE FROM meta WHERE key = $k", ("$k", key));
        return 0;
    });

    private Task RunAsync(Func<Microsoft.Data.Sqlite.SqliteConnection, object> action) => db.WriteAsync(conn =>
    {
        action(conn);
        return 0;
    });

    private async Task EnsureAsync()
    {
        if (ready)
        {
            return;
        }
        await db.WriteAsync(conn =>
        {
            conn.ExecuteNonQuery(Schema);
            if (conn.Scalar<long>("SELECT COUNT(*) FROM pragma_table_info('mangadex_link_misses') WHERE name = 'external_id'") == 0)
            {
                // A database from before a miss remembered the entry it was about: such a miss was about no entry.
                conn.ExecuteNonQuery("ALTER TABLE mangadex_link_misses ADD COLUMN external_id TEXT");
            }
            return 0;
        }).ConfigureAwait(false);
        ready = true;
    }

    public static string? UuidFromUrl(string url) => UuidRegex().Match(url) is { Success: true } match ? match.Value : null;

    [GeneratedRegex("[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")]
    private static partial Regex UuidRegex();
}
