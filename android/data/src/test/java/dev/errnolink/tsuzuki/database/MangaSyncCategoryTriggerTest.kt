package dev.errnolink.tsuzuki.database

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.data.AndroidDatabaseHandler
import tachiyomi.data.Chapters
import tachiyomi.data.Database
import tachiyomi.data.DateColumnAdapter
import tachiyomi.data.History
import tachiyomi.data.Mangas
import tachiyomi.data.MemoColumnAdapter
import tachiyomi.data.StringListColumnAdapter
import tachiyomi.data.UpdateStrategyColumnAdapter
import tachiyomi.data.data.schema
import tachiyomi.data.track.TrackRepositoryImpl
import tachiyomi.domain.track.interactor.InsertTrack
import tachiyomi.domain.track.model.Track

class MangaSyncCategoryTriggerTest {

    private val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)

    @AfterEach
    fun tearDown() = driver.close()

    private fun tracks(target: SqlDriver): TrackRepositoryImpl {
        val db = Database(
            target,
            Chapters.Adapter(MemoColumnAdapter),
            History.Adapter(DateColumnAdapter),
            Mangas.Adapter(StringListColumnAdapter, UpdateStrategyColumnAdapter, MemoColumnAdapter),
        )
        return TrackRepositoryImpl(AndroidDatabaseHandler(db, target))
    }

    private val linked = Track(
        id = 0, mangaId = 1, trackerId = 1, remoteId = 42, libraryId = null, title = "Track",
        lastChapterRead = 1.0, totalChapters = 10, status = 1, score = 7.0,
        remoteUrl = "https://t.invalid/1", startDate = 0, finishDate = 0, private = false,
    )

    @Test
    fun `refreshes on the upgraded phone cannot overtake a newer edit on the other device`() = runBlocking {
        val schema = checkNotNull(javaClass.getResource("/schema/57.sql")).readText().replace("\r\n", "\n")
        schema.split("\n;;\n").forEach { driver.execute(null, it, 0) }
        Database.Schema.migrate(driver, 57, 61)
        seedMangaAndCategory(driver)
        val phone = tracks(driver)
        phone.insert(linked)
        Database.Schema.migrate(driver, 61, Database.Schema.version)
        JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).use { other ->
            Database.Schema.create(other)
            seedMangaAndCategory(other)
            tracks(other).insert(linked)
            listOf(driver, other).forEach { resetStamp(it, 7, 100) }
            other.execute(null, "INSERT INTO mangas_categories(manga_id, category_id) VALUES (1, 1)", 0)
            val original = phone.getTracksByMangaId(1).single()
            val refresh = InsertTrack(phone)
            refresh.await(original)
            refresh.await(original.copy(score = 9.0, lastChapterRead = 3.0, status = 2, totalChapters = 12))
            assertEquals(9.0, phone.getTracksByMangaId(1).single().score)
            assertTrue(readStamp(other).first > readStamp(driver).first, "peer=${readStamp(other)}, phone=${readStamp(driver)}")
            assertEquals(7L to 100L, readStamp(driver))
        }
    }

    @Test
    fun `receiving the deletion of an entire shelf does not count as an edit to each book`() {
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        Database.Schema.create(driver)
        seedMangaAndCategory(driver)
        driver.execute(null, "INSERT INTO mangas_categories(manga_id, category_id) VALUES (1, 1)", 0)
        resetStamp(driver, version = 5, lastModifiedAt = 100)
        driver.execute(null, "DELETE FROM categories WHERE _id = 1", 0)
        assertEquals(5L to 100L, readStamp(driver))
    }

    @Test
    fun `removing a manga from a category bumps manga version and last_modified_at`() {
        Database::class.schema.create(driver)
        seedMangaAndCategory(driver)
        driver.execute(null, "INSERT INTO mangas_categories(manga_id, category_id) VALUES (1, 1)", 0)
        resetStamp(driver, version = 1, lastModifiedAt = 100)

        driver.execute(null, "DELETE FROM mangas_categories WHERE manga_id = 1 AND category_id = 1", 0)

        val (version, modified) = readStamp(driver)
        assertEquals(2L, version)
        assertTrue(modified > 100L, "Expected last_modified_at > 100, was $modified")
    }

    @Test
    fun `linking editing and unlinking count but saving the same reader choice twice does not`() = runBlocking {
        Database::class.schema.create(driver)
        seedMangaAndCategory(driver)
        resetStamp(driver, version = 1, lastModifiedAt = 100)
        val repo = tracks(driver)
        val edits = InsertTrack(repo)
        edits.await(linked, userEdit = true)
        val afterInsert = readStamp(driver)
        assertEquals(2L, afterInsert.first)
        assertTrue(afterInsert.second > 100L, "Expected insert last_modified_at > 100, was ${afterInsert.second}")

        resetStamp(driver, version = 2, lastModifiedAt = 100)
        edits.await(linked.copy(title = "New site title"), userEdit = true)
        assertEquals(2L to 100L, readStamp(driver))
        edits.await(linked.copy(lastChapterRead = 5.0), userEdit = true)
        val afterUpdate = readStamp(driver)
        assertEquals(3L, afterUpdate.first)
        assertTrue(afterUpdate.second > 100L, "Expected update last_modified_at > 100, was ${afterUpdate.second}")

        resetStamp(driver, version = 3, lastModifiedAt = 100)
        repo.delete(1, 1)
        val afterDelete = readStamp(driver)
        assertEquals(4L, afterDelete.first)
        assertTrue(afterDelete.second > 100L, "Expected delete last_modified_at > 100, was ${afterDelete.second}")
    }

    @Test
    fun `syncing manga does not bump version on tracker or category changes`() {
        Database::class.schema.create(driver)
        seedMangaAndCategory(driver)
        driver.execute(null, "INSERT INTO mangas_categories(manga_id, category_id) VALUES (1, 1)", 0)
        resetStamp(driver, version = 5, lastModifiedAt = 100)
        driver.execute(null, "UPDATE mangas SET is_syncing = 1 WHERE _id = 1", 0)

        driver.execute(null, "DELETE FROM mangas_categories WHERE manga_id = 1 AND category_id = 1", 0)
        driver.execute(
            null,
            """
            INSERT INTO manga_sync(
                manga_id, sync_id, remote_id, library_id, title, last_chapter_read,
                total_chapters, status, score, remote_url, start_date, finish_date, private
            ) VALUES (1, 1, 42, NULL, 'Track', 1.0, 10, 1, 7.0, 'https://t.invalid/1', 0, 0, 0)
            """.trimIndent(),
            0,
        )
        driver.execute(null, "UPDATE manga_sync SET last_chapter_read = 5.0 WHERE manga_id = 1 AND sync_id = 1", 0)
        driver.execute(null, "DELETE FROM manga_sync WHERE manga_id = 1 AND sync_id = 1", 0)

        val (version, modified) = readStamp(driver)
        assertEquals(5L, version)
        assertEquals(100L, modified)
    }

    @Test
    fun `upgrading from version 57 counts category and tracker removals but not remote updates`() {
        val schema = checkNotNull(javaClass.getResource("/schema/57.sql")).readText().replace("\r\n", "\n")
        schema.split("\n;;\n").forEach { driver.execute(null, it, 0) }
        seedMangaAndCategory(driver)
        driver.execute(null, "INSERT INTO mangas_categories(manga_id, category_id) VALUES (1, 1)", 0)
        driver.execute(
            null,
            """
            INSERT INTO manga_sync(
                manga_id, sync_id, remote_id, library_id, title, last_chapter_read,
                total_chapters, status, score, remote_url, start_date, finish_date, private
            ) VALUES (1, 1, 42, NULL, 'Track', 1.0, 10, 1, 7.0, 'https://t.invalid/1', 0, 0, 0)
            """.trimIndent(),
            0,
        )

        Database::class.schema.migrate(driver, 57, Database::class.schema.version)
        resetStamp(driver, version = 1, lastModifiedAt = 100)

        driver.execute(null, "DELETE FROM mangas_categories WHERE manga_id = 1 AND category_id = 1", 0)
        assertEquals(2L, readStamp(driver).first)

        driver.execute(null, "UPDATE manga_sync SET last_chapter_read = 3.0 WHERE manga_id = 1 AND sync_id = 1", 0)
        assertEquals(2L, readStamp(driver).first)
        driver.execute(null, "DELETE FROM manga_sync WHERE manga_id = 1 AND sync_id = 1", 0)
        assertEquals(3L, readStamp(driver).first)
    }

    private fun seedMangaAndCategory(target: SqlDriver) {
        target.execute(
            null,
            """
            INSERT INTO mangas(
                _id, source, url, title, status, favorite, initialized, viewer,
                chapter_flags, cover_last_modified, date_added, last_modified_at, version, is_syncing
            ) VALUES (1, 1, '/title/1', 'Title', 1, 1, 1, 0, 0, 0, 0, 100, 1, 0)
            """.trimIndent(),
            0,
        )
        target.execute(
            null,
            "INSERT INTO categories(_id, name, sort, flags, manga_order, uid, version) VALUES (1, 'Reading', 1, 0, '', 11, 1)",
            0,
        )
    }

    private fun resetStamp(target: SqlDriver, version: Long, lastModifiedAt: Long) {
        target.execute(null, "UPDATE mangas SET is_syncing = 1 WHERE _id = 1", 0)
        target.execute(
            null,
            "UPDATE mangas SET version = $version, last_modified_at = $lastModifiedAt WHERE _id = 1",
            0,
        )
        target.execute(null, "UPDATE mangas SET is_syncing = 0 WHERE _id = 1", 0)
    }

    private fun readStamp(target: SqlDriver): Pair<Long, Long> = target.executeQuery(
        identifier = null,
        sql = "SELECT version, last_modified_at FROM mangas WHERE _id = 1",
        mapper = { cursor ->
            check(cursor.next().value)
            QueryResult.Value(cursor.getLong(0)!! to cursor.getLong(1)!!)
        },
        parameters = 0,
    ).value
}
