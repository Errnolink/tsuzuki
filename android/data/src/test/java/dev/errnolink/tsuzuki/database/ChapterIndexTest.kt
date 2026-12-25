package dev.errnolink.tsuzuki.database

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.data.Chapters
import tachiyomi.data.Database
import tachiyomi.data.DateColumnAdapter
import tachiyomi.data.History
import tachiyomi.data.Mangas
import tachiyomi.data.MemoColumnAdapter
import tachiyomi.data.StringListColumnAdapter
import tachiyomi.data.UpdateStrategyColumnAdapter
import tachiyomi.data.data.newInstance
import tachiyomi.data.data.schema

/** The app's own chapter queries on 100,000 chapters, before and after migration 58. */
class ChapterIndexTest {

    private val driver = RecordingDriver(JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY))
    private val db = Database::class.newInstance(
        driver,
        Chapters.Adapter(MemoColumnAdapter),
        History.Adapter(DateColumnAdapter),
        Mangas.Adapter(StringListColumnAdapter, UpdateStrategyColumnAdapter, MemoColumnAdapter),
    )

    private val lookups = mapOf<String, () -> Any?>(
        "changed since last sync" to { db.chaptersQueries.mangaIdsWithChapterStampSince(NEWEST - 10).executeAsList().toSet() },
        "one chapter by address" to { db.chaptersQueries.getChapterByUrlAndMangaId(URL, TITLE).executeAsList() },
        "50 chapters by address" to { db.chaptersQueries.getChapterIdsByMangaIdAndUrls(TITLE, urls(50)).executeAsList().toSet() },
        "history of one chapter" to { db.historyQueries.getHistoryByChapterUrl(TITLE, URL).executeAsList() },
        "sync writes 1,000 chapters" to {
            db.transaction { urls(CHAPTERS).forEach { db.chaptersQueries.adoptSyncState(5, 6, TITLE, it) } }
        },
    )
    private val unchanged = mapOf<String, () -> Any?>(
        "chapters of a title" to { db.chaptersQueries.getChaptersByMangaId(TITLE, 0, 0, 0).executeAsList() },
        "chapters of a merged title" to { db.chaptersQueries.getMergedChaptersByMangaId(TITLE, 0, 0, 0).executeAsList() },
        "chapter by address alone" to { db.chaptersQueries.getChapterByUrl(URL).executeAsList() },
        "anything changed" to { db.chaptersQueries.hasSyncStampSince(NEWEST - 10).executeAsList() },
    )

    @Test
    fun `the address and sync lookups use the new indexes and every other plan stays`() {
        Database::class.schema.create(driver)
        // Back to the indexes of version 58, in the order that version made them.
        listOf(URL_INDEX, STAMP_INDEX).forEach { driver.execute(null, "DROP INDEX $it", 0) }
        fill()
        lookups.getValue("sync writes 1,000 chapters")() // the only one that writes, so both sides read the same

        val before = (lookups + unchanged).mapValues { (_, query) -> measure(query) }
        val started = System.nanoTime()
        Database::class.schema.migrate(driver, 58, 59)
        val upgradeMillis = (System.nanoTime() - started) / 1e6
        val after = (lookups + unchanged).mapValues { (_, query) -> measure(query) }

        before.forEach { (name, old) ->
            val new = after.getValue(name)
            println("%-28s %9.3f ms -> %9.3f ms | %s -> %s".format(name, old.millis, new.millis, old.plan, new.plan))
            assertEquals(old.result, new.result, name)
        }
        println("Migration 58 on ${TITLES * CHAPTERS} chapters: %.0f ms".format(upgradeMillis))

        assertTrue(after.getValue("changed since last sync").plan.contains("COVERING INDEX $STAMP_INDEX"))
        (lookups.keys - "changed since last sync").forEach { name ->
            assertTrue(after.getValue(name).plan.contains("$URL_INDEX (manga_id=? AND url=?)"), name)
        }
        unchanged.keys.forEach { assertEquals(before.getValue(it).plan, after.getValue(it).plan, it) }
    }

    private class Measured(val result: Any?, val millis: Double, val plan: String)

    private fun measure(query: () -> Any?): Measured {
        driver.last = null
        val result = query()
        val (sql, parameters) = driver.last!!
        val times = List(9) {
            val started = System.nanoTime()
            query()
            System.nanoTime() - started
        }
        return Measured(result, times.sorted()[times.size / 2] / 1e6, plan(sql, parameters))
    }

    private fun plan(sql: String, parameters: Int): String = driver.executeQuery(
        identifier = null,
        sql = "EXPLAIN QUERY PLAN $sql",
        mapper = { cursor ->
            val steps = mutableListOf<String>()
            while (cursor.next().value) steps += cursor.getString(3)!!
            QueryResult.Value(steps.joinToString("; "))
        },
        parameters = parameters,
        binders = { repeat(parameters) { bindLong(it, 1) } },
    ).value

    private fun fill() {
        driver.execute(
            null,
            """
            WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM n WHERE i < $TITLES)
            INSERT INTO mangas(_id, source, url, title, status, favorite, initialized, viewer, chapter_flags, cover_last_modified, date_added)
            SELECT i, 1, '/title/' || i, 'Title ' || i, 1, 1, 1, 0, 0, 0, 0 FROM n
            """,
            0,
        )
        // Round robin, the way library updates add chapters: one title's rows lie apart from each other.
        driver.execute(
            null,
            """
            WITH RECURSIVE n(i) AS (SELECT 0 UNION ALL SELECT i + 1 FROM n WHERE i < ${TITLES * CHAPTERS - 1})
            INSERT INTO chapters(manga_id, url, name, scanlator, read, bookmark, last_page_read, chapter_number, source_order,
                date_fetch, date_upload, last_modified_at)
            SELECT i % $TITLES + 1, '/chapter/' || (i % $TITLES + 1) || '-' || (i / $TITLES), 'Chapter ' || i, 'Group', i % 2, 0, 0,
                i / $TITLES, i / $TITLES, i, i, i FROM n
            """,
            0,
        )
        driver.execute(null, "INSERT INTO history(chapter_id, last_read, time_read) SELECT _id, _id, 1 FROM chapters WHERE read = 1", 0)
    }

    private fun urls(count: Int) = List(count) { "/chapter/$TITLE-$it" }

    private class RecordingDriver(private val driver: SqlDriver) : SqlDriver by driver {
        var last: Pair<String, Int>? = null

        override fun execute(identifier: Int?, sql: String, parameters: Int, binders: (SqlPreparedStatement.() -> Unit)?): QueryResult<Long> {
            if (identifier != null) last = sql to parameters
            return driver.execute(identifier, sql, parameters, binders)
        }

        override fun <R> executeQuery(
            identifier: Int?,
            sql: String,
            mapper: (SqlCursor) -> QueryResult<R>,
            parameters: Int,
            binders: (SqlPreparedStatement.() -> Unit)?,
        ): QueryResult<R> {
            if (!sql.startsWith("EXPLAIN")) last = sql to parameters
            return driver.executeQuery(identifier, sql, mapper, parameters, binders)
        }
    }

    private companion object {
        const val TITLES = 100
        const val CHAPTERS = 1_000
        const val NEWEST = TITLES * CHAPTERS - 1L
        const val TITLE = 50L
        const val URL = "/chapter/50-500"
        const val URL_INDEX = "chapters_manga_id_url_index"
        const val STAMP_INDEX = "chapters_manga_id_last_modified_at_index"
    }
}
