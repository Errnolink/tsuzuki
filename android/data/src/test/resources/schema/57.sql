CREATE TABLE categories(
    _id INTEGER NOT NULL PRIMARY KEY,
    name TEXT NOT NULL,
    sort INTEGER NOT NULL,
    flags INTEGER NOT NULL,
    manga_order TEXT NOT NULL,
    hidden INTEGER NOT NULL DEFAULT 0,
    uid INTEGER NOT NULL DEFAULT 0,
    version INTEGER NOT NULL DEFAULT 0,
    last_modified_at INTEGER NOT NULL DEFAULT 0,
    is_syncing INTEGER NOT NULL DEFAULT 0
)
;;
CREATE TABLE chapters(
    _id INTEGER NOT NULL PRIMARY KEY,
    manga_id INTEGER NOT NULL,
    url TEXT NOT NULL,
    name TEXT NOT NULL,
    scanlator TEXT,
    read INTEGER NOT NULL,
    bookmark INTEGER NOT NULL,
    last_page_read INTEGER NOT NULL,
    chapter_number REAL NOT NULL,
    source_order INTEGER NOT NULL,
    date_fetch INTEGER NOT NULL,
    date_upload INTEGER NOT NULL,
    last_modified_at INTEGER NOT NULL DEFAULT 0,
    version INTEGER NOT NULL DEFAULT 0,
    is_syncing INTEGER NOT NULL DEFAULT 0,
    memo BLOB NOT NULL DEFAULT (CAST('{}' AS BLOB)),
    FOREIGN KEY(manga_id) REFERENCES mangas (_id)
    ON DELETE CASCADE
)
;;
CREATE TABLE eh_favorites (
    gid TEXT NOT NULL,
    token TEXT NOT NULL,
    title TEXT NOT NULL,
    category INTEGER NOT NULL,
    PRIMARY KEY (gid, token)
)
;;
CREATE TABLE eh_favorites_alternatives (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    gid TEXT NOT NULL,
    token TEXT NOT NULL,
    otherGid TEXT NOT NULL,
    otherToken TEXT NOT NULL,
    UNIQUE (gid, token, otherGid, otherToken)
)
;;
CREATE TABLE excluded_scanlators(
    manga_id INTEGER NOT NULL,
    scanlator TEXT NOT NULL,
    FOREIGN KEY(manga_id) REFERENCES mangas (_id)
    ON DELETE CASCADE
)
;;
CREATE TABLE extension_store(
    index_url TEXT NOT NULL PRIMARY KEY,
    name TEXT NOT NULL,
    badge_label TEXT NOT NULL,
    signing_key TEXT NOT NULL,
    contact_website TEXT NOT NULL,
    contact_discord TEXT,
    is_legacy INTEGER NOT NULL,
    extension_list_url TEXT
)
;;
CREATE TABLE feed_saved_search (
    _id INTEGER NOT NULL PRIMARY KEY,
    source INTEGER NOT NULL,
    saved_search INTEGER,
    global INTEGER NOT NULL,
    feed_order INTEGER NOT NULL DEFAULT 0,
    FOREIGN KEY(saved_search) REFERENCES saved_search (_id)
    ON DELETE CASCADE
)
;;
CREATE TABLE history(
    _id INTEGER NOT NULL PRIMARY KEY,
    chapter_id INTEGER NOT NULL UNIQUE,
    last_read INTEGER,
    time_read INTEGER NOT NULL,
    FOREIGN KEY(chapter_id) REFERENCES chapters (_id)
    ON DELETE CASCADE
)
;;
CREATE TABLE libraryUpdateError (
    _id INTEGER NOT NULL PRIMARY KEY AUTOINCREMENT,
    manga_id INTEGER NOT NULL UNIQUE,
    message_id INTEGER NOT NULL,
    last_update INTEGER NOT NULL DEFAULT 0
)
;;
CREATE TABLE libraryUpdateErrorMessage (
    _id INTEGER NOT NULL PRIMARY KEY AUTOINCREMENT,
    message TEXT NOT NULL UNIQUE
)
;;
CREATE TABLE manga_sync(
    _id INTEGER NOT NULL PRIMARY KEY,
    manga_id INTEGER NOT NULL,
    sync_id INTEGER NOT NULL,
    remote_id INTEGER NOT NULL,
    library_id INTEGER,
    title TEXT NOT NULL,
    last_chapter_read REAL NOT NULL,
    total_chapters INTEGER NOT NULL,
    status INTEGER NOT NULL,
    score REAL NOT NULL,
    remote_url TEXT NOT NULL,
    start_date INTEGER NOT NULL,
    finish_date INTEGER NOT NULL,
    private INTEGER DEFAULT 0 NOT NULL,
    UNIQUE (manga_id, sync_id) ON CONFLICT REPLACE,
    FOREIGN KEY(manga_id) REFERENCES mangas (_id)
    ON DELETE CASCADE
)
;;
CREATE TABLE mangas(
    _id INTEGER NOT NULL PRIMARY KEY,
    source INTEGER NOT NULL,
    url TEXT NOT NULL,
    artist TEXT,
    author TEXT,
    description TEXT,
    genre TEXT,
    title TEXT NOT NULL,
    status INTEGER NOT NULL,
    thumbnail_url TEXT,
    favorite INTEGER NOT NULL,
    last_update INTEGER,
    next_update INTEGER,
    initialized INTEGER NOT NULL,
    viewer INTEGER NOT NULL,
    chapter_flags INTEGER NOT NULL,
    cover_last_modified INTEGER NOT NULL,
    date_added INTEGER NOT NULL,
    filtered_scanlators TEXT,
    update_strategy INTEGER NOT NULL DEFAULT 0,
    calculate_interval INTEGER DEFAULT 0 NOT NULL,
    last_modified_at INTEGER NOT NULL DEFAULT 0,
    favorite_modified_at INTEGER,
    version INTEGER NOT NULL DEFAULT 0,
    is_syncing INTEGER NOT NULL DEFAULT 0,
    notes TEXT NOT NULL DEFAULT "",
    memo BLOB NOT NULL DEFAULT (CAST('{}' AS BLOB))
)
;;
CREATE TABLE mangas_categories(
    _id INTEGER NOT NULL PRIMARY KEY,
    manga_id INTEGER NOT NULL,
    category_id INTEGER NOT NULL,
    FOREIGN KEY(category_id) REFERENCES categories (_id)
    ON DELETE CASCADE,
    FOREIGN KEY(manga_id) REFERENCES mangas (_id)
    ON DELETE CASCADE
)
;;
CREATE TABLE merged(
    _id INTEGER NOT NULL PRIMARY KEY,
    info_manga INTEGER NOT NULL,
    get_chapter_updates INTEGER NOT NULL,
    chapter_sort_mode INTEGER NOT NULL,
    chapter_priority INTEGER NOT NULL,
    download_chapters INTEGER NOT NULL,
    merge_id INTEGER NOT NULL,
    merge_url TEXT NOT NULL,
    manga_id INTEGER,
    manga_url TEXT NOT NULL,
    manga_source INTEGER NOT NULL,
    FOREIGN KEY(manga_id) REFERENCES mangas (_id)
    ON DELETE SET NULL,
    FOREIGN KEY(merge_id) REFERENCES mangas (_id)
    ON DELETE CASCADE
)
;;
CREATE TABLE saved_search(
    _id INTEGER NOT NULL PRIMARY KEY,
    source INTEGER NOT NULL,
    name TEXT NOT NULL,
    query TEXT,
    filters_json TEXT
)
;;
CREATE TABLE search_metadata (
    manga_id INTEGER NOT NULL PRIMARY KEY,
    uploader TEXT,
    extra TEXT NOT NULL,
    indexed_extra TEXT,
    extra_version INTEGER NOT NULL,
    FOREIGN KEY(manga_id) REFERENCES mangas (_id)
    ON DELETE CASCADE
)
;;
CREATE TABLE search_tags (
    _id INTEGER NOT NULL PRIMARY KEY,
    manga_id INTEGER NOT NULL,
    namespace TEXT,
    name TEXT NOT NULL,
    type INTEGER NOT NULL,
    FOREIGN KEY(manga_id) REFERENCES mangas (_id)
    ON DELETE CASCADE
)
;;
CREATE TABLE search_titles (
    _id INTEGER NOT NULL PRIMARY KEY,
    manga_id INTEGER NOT NULL,
    title TEXT NOT NULL,
    type INTEGER NOT NULL,
    FOREIGN KEY(manga_id) REFERENCES mangas (_id)
    ON DELETE CASCADE
)
;;
CREATE TABLE sources(
    _id INTEGER NOT NULL PRIMARY KEY,
    lang TEXT NOT NULL,
    name TEXT NOT NULL
)
;;
CREATE TABLE tsuzuki_chapter_filter (
    _id INTEGER NOT NULL PRIMARY KEY CHECK (_id = 1),
    match_all INTEGER NOT NULL DEFAULT 0
)
;;
CREATE TABLE tsuzuki_page_totals(
    chapter_id INTEGER NOT NULL PRIMARY KEY,
    total_pages INTEGER NOT NULL,
    FOREIGN KEY(chapter_id) REFERENCES chapters (_id)
    ON DELETE CASCADE
)
;;
INSERT OR IGNORE INTO categories(_id, name, sort, flags, manga_order, hidden) VALUES (0, "", -1, 0, "", 0)
;;
INSERT INTO tsuzuki_chapter_filter (_id, match_all) VALUES (1, 0)
;;
CREATE INDEX chapters_manga_id_index ON chapters(manga_id)
;;
CREATE INDEX chapters_unread_by_manga_index ON chapters(manga_id, read) WHERE read = 0
;;
CREATE INDEX idx_chapters_url ON chapters(url)
;;
CREATE INDEX idx_chapters_last_modified_at ON chapters(last_modified_at)
;;
CREATE INDEX IF NOT EXISTS idx_chapters_is_syncing ON chapters(is_syncing) WHERE is_syncing = 1
;;
CREATE INDEX chapters_date_fetch_index ON chapters(date_fetch)
;;
CREATE INDEX chapters_manga_date_fetch_index ON chapters(manga_id, date_fetch)
;;
CREATE INDEX eh_favorites_alternatives_gid_token_index ON eh_favorites_alternatives(gid, token)
;;
CREATE INDEX eh_favorites_alternatives_other_gid_token_index ON eh_favorites_alternatives(otherGid, otherToken)
;;
CREATE INDEX idx_excluded_scanlators_manga_id_scanlator ON excluded_scanlators(manga_id, scanlator)
;;
CREATE INDEX feed_saved_search_saved_search_index ON feed_saved_search(saved_search)
;;
CREATE INDEX history_history_chapter_id_index ON history(chapter_id)
;;
CREATE INDEX idx_history_last_read ON history(last_read) WHERE last_read > 0
;;
CREATE INDEX idx_manga_sync_sync_id_remote_id ON manga_sync(sync_id, remote_id, manga_id)
;;
CREATE INDEX library_favorite_index ON mangas(favorite) WHERE favorite = 1
;;
CREATE INDEX mangas_url_index ON mangas(url)
;;
CREATE INDEX idx_mangas_source ON mangas(source)
;;
CREATE INDEX idx_mangas_categories_manga_id ON mangas_categories(manga_id)
;;
CREATE INDEX idx_mangas_categories_category_id ON mangas_categories(category_id)
;;
CREATE INDEX merged_merge_id_index ON merged(merge_id)
;;
CREATE INDEX search_metadata_uploader_index ON search_metadata(uploader)
;;
CREATE INDEX search_metadata_indexed_extra_index ON search_metadata(indexed_extra)
;;
CREATE INDEX search_tags_manga_id_index ON search_tags(manga_id)
;;
CREATE INDEX search_tags_namespace_name_index ON search_tags(namespace, name)
;;
CREATE INDEX search_titles_manga_id_index ON search_titles(manga_id)
;;
CREATE INDEX search_titles_title_index ON search_titles(title)
;;
CREATE VIEW excludedScanlatorsView AS
WITH RECURSIVE
combinations AS (
    SELECT DISTINCT C.manga_id, C.scanlator
    FROM excluded_scanlators ES
    JOIN chapters C ON C.manga_id = ES.manga_id
    WHERE C.scanlator IS NOT NULL AND C.scanlator != ''
    UNION
    SELECT DISTINCT M.merge_id AS manga_id, C.scanlator
    FROM excluded_scanlators ES
    JOIN merged M ON M.merge_id = ES.manga_id
    JOIN chapters C ON C.manga_id = M.manga_id
    WHERE C.scanlator IS NOT NULL AND C.scanlator != ''
),
credits(manga_id, scanlator, credit, remaining) AS (
    SELECT manga_id, scanlator, '', scanlator || ' & ' FROM combinations
    UNION ALL
    SELECT manga_id, scanlator,
        trim(substr(remaining, 1, instr(remaining, ' & ') - 1)),
        substr(remaining, instr(remaining, ' & ') + 3)
    FROM credits
    WHERE remaining != ''
)
SELECT C.manga_id, C.scanlator
FROM credits C
LEFT JOIN excluded_scanlators ES ON ES.manga_id = C.manga_id
    AND instr(' & ' || ES.scanlator || ' & ', ' & ' || C.credit || ' & ') > 0
WHERE C.credit != ''
GROUP BY C.manga_id, C.scanlator
HAVING CASE WHEN (SELECT match_all FROM tsuzuki_chapter_filter WHERE _id = 1) = 1
    THEN min(CASE WHEN ES.scanlator IS NULL THEN 0 ELSE 1 END)
    ELSE max(CASE WHEN ES.scanlator IS NULL THEN 0 ELSE 1 END)
END = 1
;;
CREATE VIEW historyView AS
SELECT
    history._id AS id,
    mangas._id AS mangaId,
    chapters._id AS chapterId,
    mangas.title,
    mangas.thumbnail_url AS thumbnailUrl,
    mangas.source,
    mangas.favorite,
    mangas.cover_last_modified,
    chapters.chapter_number AS chapterNumber,
    mangas.chapter_flags AS chapterFlags,
    chapters.read AS read,
    chapters.last_page_read AS lastPageRead,
    coalesce(C.total, 0) AS totalCount,
    coalesce(C.readCount, 0) AS readCount,
    coalesce(C.bookmarkCount, 0) AS bookmarkCount,
    coalesce(C.bookmarkReadCount, 0) AS bookmarkReadCount,
    history.last_read AS readAt,
    history.time_read AS readDuration,
    max_last_read.last_read AS maxReadAt,
    max_last_read.chapter_id AS maxReadAtChapterId
FROM mangas
JOIN chapters
ON mangas._id = chapters.manga_id
JOIN history
ON chapters._id = history.chapter_id
JOIN (
    SELECT chapters.manga_id,chapters._id AS chapter_id, MAX(history.last_read) AS last_read
    FROM history CROSS JOIN chapters
    ON chapters._id = history.chapter_id
    GROUP BY chapters.manga_id
) AS max_last_read
ON chapters.manga_id = max_last_read.manga_id
LEFT JOIN(
    SELECT
        chapters.manga_id,
        count(*) AS total,
        sum(read) AS readCount,
        sum(bookmark) AS bookmarkCount,
        sum(CASE WHEN bookmark = 1 AND read = 1 THEN 1 ELSE 0 END) AS bookmarkReadCount,
        excluded_scanlators.scanlator AS ex_scanlator
    FROM (
        SELECT DISTINCT history_chapters.manga_id
        FROM history
        JOIN chapters history_chapters
        ON history_chapters._id = history.chapter_id
    ) AS with_history
    CROSS JOIN chapters
    ON chapters.manga_id = with_history.manga_id
    LEFT JOIN excludedScanlatorsView AS excluded_scanlators
    ON chapters.manga_id = excluded_scanlators.manga_id
    AND chapters.scanlator = excluded_scanlators.scanlator
    WHERE ex_scanlator IS NULL
    GROUP BY chapters.manga_id
) AS C
ON mangas._id = C.manga_id
;;
CREATE VIEW libraryUpdateErrorView AS
SELECT
    mangas._id AS mangaId,
    mangas.title AS mangaTitle,
    mangas.source,
    mangas.favorite,
    mangas.thumbnail_url AS thumbnailUrl,
    mangas.cover_last_modified AS coverLastModified,
    libraryUpdateError._id AS errorId,
    libraryUpdateError.message_id AS messageId,
    libraryUpdateError.last_update AS lastUpdate
FROM mangas JOIN libraryUpdateError
ON mangas._id = libraryUpdateError.manga_id
WHERE favorite = 1
ORDER BY lastUpdate DESC
;;
CREATE TRIGGER IF NOT EXISTS system_category_delete_trigger BEFORE DELETE
ON categories
BEGIN SELECT CASE
    WHEN old._id <= 0 THEN
        RAISE(ABORT, "System category can't be deleted")
    END;
END
;;
CREATE TRIGGER category_sync_identity AFTER INSERT ON categories
WHEN new._id > 0 AND new.uid = 0
BEGIN
    UPDATE categories SET uid = (random() & 9223372036854775807),
        version = 1, last_modified_at = strftime('%s', 'now') WHERE _id = new._id;
END
;;
CREATE TRIGGER category_sync_version AFTER UPDATE ON categories
WHEN new._id > 0 AND new.is_syncing = 0 AND (
    new.name != old.name OR new.sort != old.sort OR new.flags != old.flags OR new.hidden != old.hidden
)
BEGIN
    UPDATE categories SET version = old.version + 1,
        last_modified_at = strftime('%s', 'now') WHERE _id = new._id;
END
;;
CREATE TRIGGER update_last_modified_at_chapters
AFTER UPDATE ON chapters
FOR EACH ROW
WHEN new.is_syncing = 0 AND old.is_syncing = 0
BEGIN
  UPDATE chapters
  SET last_modified_at = strftime('%s', 'now')
  WHERE _id = new._id;
END
;;
CREATE TRIGGER update_chapter_and_manga_version AFTER UPDATE ON chapters
WHEN new.is_syncing = 0 AND (
    new.read != old.read OR
    new.bookmark != old.bookmark OR
    new.last_page_read != old.last_page_read
)
BEGIN
    UPDATE chapters SET version = version + 1
    WHERE _id = new._id;
    UPDATE mangas SET version = version + 1
    WHERE _id = new.manga_id AND (SELECT is_syncing FROM mangas WHERE _id = new.manga_id) = 0;
END
;;
CREATE TRIGGER update_last_favorited_at_mangas
AFTER UPDATE OF favorite ON mangas
WHEN new.is_syncing = 0 AND old.is_syncing = 0 AND new.favorite != old.favorite
BEGIN
  UPDATE mangas
  SET favorite_modified_at = strftime('%s', 'now')
  WHERE _id = new._id;
END
;;
CREATE TRIGGER update_last_modified_at_mangas
AFTER UPDATE ON mangas
FOR EACH ROW
WHEN new.is_syncing = 0 AND old.is_syncing = 0
BEGIN
  UPDATE mangas
  SET last_modified_at = strftime('%s', 'now')
  WHERE _id = new._id;
END
;;
CREATE TRIGGER update_manga_version AFTER UPDATE ON mangas
BEGIN
    UPDATE mangas SET version = version + 1
    WHERE _id = new._id AND new.is_syncing = 0 AND (
        new.url != old.url OR
        new.description != old.description OR
        new.favorite != old.favorite
    );
END
;;
CREATE TRIGGER insert_manga_category_update_version AFTER INSERT ON mangas_categories
BEGIN
    UPDATE mangas
    SET version = version + 1
    WHERE _id = new.manga_id AND (SELECT is_syncing FROM mangas WHERE _id = new.manga_id) = 0;
END
;;
CREATE TRIGGER merged_insert_version AFTER INSERT ON merged
BEGIN
    UPDATE mangas SET version = version + 1 WHERE _id = new.merge_id AND is_syncing = 0;
END
;;
CREATE TRIGGER merged_update_version AFTER UPDATE ON merged
WHEN new.info_manga != old.info_manga OR new.get_chapter_updates != old.get_chapter_updates
    OR new.chapter_sort_mode != old.chapter_sort_mode OR new.chapter_priority != old.chapter_priority
    OR new.download_chapters != old.download_chapters OR new.manga_url != old.manga_url
    OR new.manga_source != old.manga_source OR new.merge_url != old.merge_url
BEGIN
    UPDATE mangas SET version = version + 1 WHERE _id = new.merge_id AND is_syncing = 0;
END
;;
CREATE TRIGGER merged_delete_version AFTER DELETE ON merged
BEGIN
    UPDATE mangas SET version = version + 1 WHERE _id = old.merge_id AND is_syncing = 0;
END
