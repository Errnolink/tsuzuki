using Microsoft.Data.Sqlite;
using Tsuzuki.Core.Merging.Graph;
using Tsuzuki.Core.Storage;
using static Tsuzuki.Core.Storage.SyncRows;

namespace Tsuzuki.Core.Sync;

/// <summary>A merged title a new phone has claimed: the hub holds its topology natively.</summary>
internal sealed record HeldTitle(string OwnerKey, string ParentKey, long Generation, string Json, LibraryTitle Title, long? ConvertedId = null)
{
    public IEnumerable<string> Keys() => new[] { ParentKey }.Concat(Title.Origins.Where(o => o.Role != OriginRole.Detached).Select(o => MangaKey(o.Key.Source, o.Key.Url)));
}

internal sealed class HeldTitles
{
    private readonly Dictionary<string, HeldTitle> _byKey = new(StringComparer.Ordinal);

    public static readonly HeldTitles None = new([]);

    public IReadOnlyList<HeldTitle> All { get; }

    public HeldTitles(IEnumerable<HeldTitle> titles)
    {
        All = [.. titles];
        foreach (var title in All)
            foreach (var key in title.Keys())
                _byKey[key] = title;
    }

    /// <summary>The title that holds this key: its parent's or one of its origins'.</summary>
    public HeldTitle? ByKey(string key) => _byKey.GetValueOrDefault(key);
    public HeldTitle? ByOwner(string ownerKey) => _byKey.GetValueOrDefault(ownerKey);
}

/// <summary>
/// The hub's own tables for the exchange. They live in the library database, so a restart
/// of the hub loses no claim, no staged record and no kept answer.
/// </summary>
internal static class MergeState
{
    private const int AnswersKeptPerDevice = 2;

    public static void Ensure(SqliteConnection db) => db.ExecuteNonQuery("""
        CREATE TABLE IF NOT EXISTS sync_title(
            owner_key TEXT PRIMARY KEY,
            parent_key TEXT NOT NULL,
            generation INTEGER NOT NULL,
            title TEXT NOT NULL);
        CREATE TABLE IF NOT EXISTS sync_stage(
            id INTEGER PRIMARY KEY,
            device TEXT NOT NULL,
            owner_key TEXT NOT NULL,
            kind TEXT NOT NULL,
            key TEXT NOT NULL,
            payload BLOB NOT NULL,
            reason TEXT NOT NULL,
            at INTEGER NOT NULL,
            UNIQUE(device, kind, key, reason));
        CREATE TABLE IF NOT EXISTS sync_answer(
            request_id TEXT PRIMARY KEY,
            device TEXT NOT NULL,
            cursor INTEGER NOT NULL,
            changed INTEGER NOT NULL,
            full_requested INTEGER NOT NULL,
            categories INTEGER NOT NULL DEFAULT 0,
            body_hash TEXT NOT NULL DEFAULT '',
            body BLOB NOT NULL,
            at INTEGER NOT NULL);
        CREATE INDEX IF NOT EXISTS idx_sync_answer_device ON sync_answer(device, at);
        CREATE TABLE IF NOT EXISTS sync_partner(
            device TEXT PRIMARY KEY,
            native INTEGER NOT NULL);
        """);

    public static HeldTitles LoadHeld(SqliteConnection db, ItemStore store)
    {
        var titles = store.Database.MergeStore ? Converted(db) : [];
        var taken = titles.SelectMany(title => title.Keys()).ToHashSet(StringComparer.Ordinal);
        foreach (var row in MergeTitles.HasTable(db, "sync_title") ? db.Query("SELECT owner_key, parent_key, generation, title FROM sync_title") : [])
        {
            if (taken.Contains(row.Text("parent_key")) || taken.Contains(row.Text("owner_key"))) continue;
            try
            {
                var json = row.Text("title");
                titles.Add(new HeldTitle(row.Text("owner_key"), row.Text("parent_key"), row.Long("generation"), json,
                    LibraryTitle.FromTree(JsonTree.Parse(json))));
            }
            catch (FormatException)
            {
            }
        }
        return new HeldTitles(titles);
    }

    private static List<HeldTitle> Converted(SqliteConnection db)
    {
        var orders = Orders(db);
        return [.. MergeTitles.All(db).Select(row => Converted(db, row, orders))];
    }

    private static HeldTitle Converted(SqliteConnection db, MergedRow row, IReadOnlyDictionary<long, long> orders)
    {
        var title = MergeTopology.Read(db, row, orders);
        return new HeldTitle(MergeForms.Key(title.Owner), row.ParentText, row.Generation, title.ToTree().ToString(), title, row.MangaId);
    }

    private static Dictionary<long, long> Orders(SqliteConnection db) =>
        db.Query("SELECT uid, sort FROM category WHERE deleted = 0").ToDictionary(row => row.Long("uid"), row => row.Long("sort"));

    public static void HoldConverted(SqliteConnection db, MergedRow row)
    {
        Ensure(db);
        Hold(db, Converted(db, row, Orders(db)), HeldGroup(db, row.ParentText, ""));
    }

    public static HeldTitle? HeldGroup(SqliteConnection db, string parentKey, string ownerKey)
    {
        if (!MergeTitles.HasTable(db, "sync_title")) return null;
        var row = db.Query("SELECT * FROM sync_title WHERE parent_key = $p OR owner_key = $o ORDER BY generation DESC LIMIT 1", ("$p", parentKey), ("$o", ownerKey)).FirstOrDefault();
        return row is null ? null : new HeldTitle(row.Text("owner_key"), row.Text("parent_key"), row.Long("generation"), row.Text("title"),
            LibraryTitle.FromTree(JsonTree.Parse(row.Text("title"))));
    }

    public static void Release(SqliteConnection db, string ownerKey)
    {
        if (MergeTitles.HasTable(db, "sync_title")) db.ExecuteNonQuery("DELETE FROM sync_title WHERE owner_key = $o", ("$o", ownerKey));
    }

    public static void Meet(SqliteConnection db, string device, bool native) =>
        db.ExecuteNonQuery("INSERT INTO sync_partner(device, native) VALUES ($d, $n) ON CONFLICT(device) DO UPDATE SET native = $n", ("$d", device), ("$n", native));

    public static string? OldPartner(SqliteConnection db) => !MergeTitles.HasTable(db, "sync_partner") ? null :
        db.Scalar<string?>("SELECT d.name FROM device d JOIN sync_partner p ON p.device = d.id WHERE p.native = 0 ORDER BY d.last_seen DESC LIMIT 1");

    public static bool AllNew(SqliteConnection db) => db.Scalar<long>("SELECT COUNT(*) FROM device d"
        + (MergeTitles.HasTable(db, "sync_partner") ? " WHERE NOT EXISTS(SELECT 1 FROM sync_partner p WHERE p.device = d.id AND p.native = 1)" : "")) == 0;

    public static void Hold(SqliteConnection db, HeldTitle title, HeldTitle? before)
    {
        if (before is not null && before.OwnerKey != title.OwnerKey) db.ExecuteNonQuery("DELETE FROM sync_title WHERE owner_key = $o", ("$o", before.OwnerKey));
        db.ExecuteNonQuery("""
            INSERT INTO sync_title(owner_key, parent_key, generation, title) VALUES ($o, $p, $g, $t)
            ON CONFLICT(owner_key) DO UPDATE SET parent_key = $p, generation = $g, title = $t
            """, ("$o", title.OwnerKey), ("$p", title.ParentKey), ("$g", title.Generation), ("$t", title.Json));
    }

    public static void Stage(SqliteConnection db, string device, string ownerKey, string kind, string key, byte[] payload, string reason) =>
        db.ExecuteNonQuery("""
            INSERT INTO sync_stage(device, owner_key, kind, key, payload, reason, at)
            VALUES ($d, $o, $k, $key, $p, $r, $at)
            ON CONFLICT(device, kind, key, reason) DO UPDATE SET owner_key = $o, payload = $p, at = $at
            """, ("$d", device), ("$o", ownerKey), ("$k", kind), ("$key", key), ("$p", payload), ("$r", reason),
            ("$at", SqliteLibraryStore.NowMs()));

    public static void KeepAnswer(SqliteConnection db, string requestId, string device, long cursor, bool changed, bool fullRequested, bool categories, byte[] body, string bodyHash)
    {
        db.ExecuteNonQuery("""
            INSERT INTO sync_answer(request_id, device, cursor, changed, full_requested, categories, body_hash, body, at)
            VALUES ($id, $d, $c, $ch, $f, $categories, $hash, $b, $at)
            ON CONFLICT(request_id) DO UPDATE SET cursor = $c, changed = $ch, full_requested = $f, categories = $categories, body_hash = $hash, body = $b, at = $at
            """, ("$id", requestId), ("$d", device), ("$c", cursor), ("$ch", changed ? 1 : 0), ("$f", fullRequested ? 1 : 0),
            ("$categories", categories ? 1 : 0), ("$hash", bodyHash), ("$b", body), ("$at", SqliteLibraryStore.NowMs()));
        db.ExecuteNonQuery("""
            DELETE FROM sync_answer WHERE device = $d AND request_id NOT IN
            (SELECT request_id FROM sync_answer WHERE device = $d ORDER BY at DESC, rowid DESC LIMIT $n)
            """, ("$d", device), ("$n", AnswersKeptPerDevice));
    }

    public static (long Cursor, bool Changed, bool FullRequested, bool Categories, byte[] Body)? FindAnswer(SqliteConnection db, string requestId, string device, string bodyHash)
    {
        var row = db.Query("SELECT cursor, changed, full_requested, categories, body FROM sync_answer WHERE request_id = $id AND device = $d AND body_hash = $hash",
            ("$id", requestId), ("$d", device), ("$hash", bodyHash)).FirstOrDefault();
        return row == null ? null : (row.Long("cursor"), row.Bool("changed"), row.Bool("full_requested"), row.Bool("categories"), row.Blob("body"));
    }

    public static void ForgetDevice(SqliteConnection db, string device) =>
        db.ExecuteNonQuery("DELETE FROM sync_answer WHERE device = $d; DELETE FROM sync_stage WHERE device = $d; DELETE FROM sync_partner WHERE device = $d", ("$d", device));
}
