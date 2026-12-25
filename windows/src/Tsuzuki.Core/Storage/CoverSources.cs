using Microsoft.Data.Sqlite;

namespace Tsuzuki.Core.Storage;

internal static class CoverSources
{
    public static Dictionary<long, long> Read(SqliteConnection db, long? mangaId = null)
    {
        var sources = new Dictionary<long, long>();
        foreach (var row in db.Query("""
            SELECT t.manga_id, t.info_source, m.thumbnail_url AS shown,
                   (SELECT o.source FROM merge_origin o JOIN manga l ON l.id = o.listing_id
                    WHERE o.manga_id = t.manga_id AND o.role = 'attached' AND l.thumbnail_url = m.thumbnail_url
                    ORDER BY o.source = t.info_source AND o.url = t.info_url DESC, o.priority, o.source, o.url LIMIT 1) AS attached,
                   (SELECT o.source FROM merge_origin o WHERE o.manga_id = t.manga_id AND o.role = 'primary') AS owner
            FROM merge_title t JOIN manga m ON m.id = t.manga_id WHERE $id IS NULL OR t.manga_id = $id
            """, ("$id", mangaId)))
        {
            var id = row.Long("manga_id");
            var info = row.Long("info_source");
            var owner = row.Long("owner");
            var attached = row.LongOrNull("attached");
            sources[id] = attached == info || (attached is null && owner == info) ? info
                : MergeTopology.Listing(db, id, owner: true).Text("thumbnailUrl") == row.TextOrNull("shown") ? owner
                : attached ?? info;
        }
        return sources;
    }
}
