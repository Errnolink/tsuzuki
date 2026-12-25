using Tsuzuki.Core.Library;

namespace Tsuzuki.Core.Storage;

public static class MergeStoreSwitch
{
    public const bool Enabled = true;

    internal const int PlanVersion = 1;

    internal static bool IsConverted(MangaDetails manga) => manga.Source != LibraryRefresher.MergedSourceId && manga.MergedRefs.Count > 0;

    public static bool HoldsSources(MangaDetails manga) => HoldsSources(manga, Enabled);

    internal static bool HoldsSources(MangaDetails manga, bool converted) =>
        (converted || manga.Source == LibraryRefresher.MergedSourceId) && manga.MergedRefs.Any(r => r.Source != LibraryRefresher.MergedSourceId);

    internal const string Schema = """
        CREATE TABLE IF NOT EXISTS merge_title(
            manga_id INTEGER PRIMARY KEY REFERENCES manga(id) ON DELETE CASCADE,
            parent_id INTEGER NOT NULL,
            parent_url TEXT NOT NULL UNIQUE,
            wrapper BLOB NOT NULL,
            baseline BLOB NOT NULL,
            info_source INTEGER NOT NULL,
            info_url TEXT NOT NULL,
            sort_mode INTEGER NOT NULL DEFAULT 0,
            generation INTEGER NOT NULL DEFAULT 1,
            version INTEGER NOT NULL DEFAULT 0,
            last_modified_at INTEGER NOT NULL DEFAULT 0,
            seq INTEGER NOT NULL DEFAULT 0,
            origin TEXT
        );
        CREATE INDEX IF NOT EXISTS idx_merge_title_seq ON merge_title(seq);
        CREATE TABLE IF NOT EXISTS merge_origin(
            id INTEGER PRIMARY KEY,
            manga_id INTEGER NOT NULL REFERENCES manga(id) ON DELETE CASCADE,
            source INTEGER NOT NULL,
            url TEXT NOT NULL,
            listing_id INTEGER UNIQUE REFERENCES manga(id) ON DELETE SET NULL,
            role TEXT NOT NULL,
            title TEXT,
            priority INTEGER NOT NULL DEFAULT 0,
            follow INTEGER NOT NULL DEFAULT 0,
            download INTEGER NOT NULL DEFAULT 0,
            edge BLOB NOT NULL,
            original BLOB,
            UNIQUE(source, url)
        );
        CREATE INDEX IF NOT EXISTS idx_merge_origin_title ON merge_origin(manga_id, priority);
        CREATE UNIQUE INDEX IF NOT EXISTS idx_merge_origin_primary ON merge_origin(manga_id) WHERE role = 'primary';
        CREATE TABLE IF NOT EXISTS merge_tracker_parked(
            id INTEGER PRIMARY KEY,
            manga_id INTEGER NOT NULL REFERENCES manga(id) ON DELETE CASCADE,
            source INTEGER NOT NULL,
            url TEXT NOT NULL,
            sync_id INTEGER NOT NULL,
            record BLOB NOT NULL
        );
        CREATE INDEX IF NOT EXISTS idx_merge_tracker_title ON merge_tracker_parked(manga_id, sync_id);
        CREATE TABLE IF NOT EXISTS merge_conflict(
            id INTEGER PRIMARY KEY,
            manga_id INTEGER NOT NULL REFERENCES manga(id) ON DELETE CASCADE,
            field TEXT NOT NULL,
            source INTEGER NOT NULL,
            url TEXT NOT NULL,
            kept TEXT,
            lost TEXT NOT NULL
        );
        CREATE INDEX IF NOT EXISTS idx_merge_conflict_title ON merge_conflict(manga_id, field);
        CREATE TABLE IF NOT EXISTS merge_recovery(
            manga_id INTEGER NOT NULL REFERENCES manga(id) ON DELETE CASCADE,
            url TEXT NOT NULL,
            payload BLOB NOT NULL,
            version INTEGER NOT NULL DEFAULT 0,
            last_modified_at INTEGER NOT NULL DEFAULT 0,
            seq INTEGER NOT NULL DEFAULT 0,
            origin TEXT,
            PRIMARY KEY(manga_id, url)
        );
        CREATE TABLE IF NOT EXISTS merge_alias(
            source INTEGER NOT NULL,
            url TEXT NOT NULL,
            manga_id INTEGER NOT NULL,
            old_id INTEGER,
            state TEXT NOT NULL,
            PRIMARY KEY(source, url)
        );
        CREATE UNIQUE INDEX IF NOT EXISTS idx_merge_alias_old ON merge_alias(old_id) WHERE old_id IS NOT NULL;
        CREATE TABLE IF NOT EXISTS merge_journal(
            id INTEGER PRIMARY KEY,
            parent_url TEXT NOT NULL,
            manga_id INTEGER NOT NULL,
            direction TEXT NOT NULL,
            stage INTEGER NOT NULL,
            plan_version INTEGER NOT NULL,
            backup TEXT NOT NULL,
            backup_digest TEXT NOT NULL,
            legacy TEXT NOT NULL,
            title TEXT NOT NULL,
            before TEXT NOT NULL,
            after TEXT NOT NULL,
            at INTEGER NOT NULL
        );
        CREATE INDEX IF NOT EXISTS idx_merge_journal_title ON merge_journal(parent_url, id);
        CREATE TABLE IF NOT EXISTS merge_outbox(
            id INTEGER PRIMARY KEY,
            kind TEXT NOT NULL,
            from_id INTEGER NOT NULL,
            to_id INTEGER NOT NULL,
            done INTEGER NOT NULL DEFAULT 0
        );
        CREATE INDEX IF NOT EXISTS idx_merge_outbox_open ON merge_outbox(id) WHERE done < 2;
        """;
}
