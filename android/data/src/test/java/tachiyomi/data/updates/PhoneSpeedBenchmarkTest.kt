package tachiyomi.data.updates

import app.cash.sqldelight.Query
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.data.AndroidDatabaseHandler
import tachiyomi.data.Chapters
import tachiyomi.data.Database
import tachiyomi.data.DatabaseHandler
import tachiyomi.data.DateColumnAdapter
import tachiyomi.data.History
import tachiyomi.data.Mangas
import tachiyomi.data.MemoColumnAdapter
import tachiyomi.data.StringListColumnAdapter
import tachiyomi.data.UpdateStrategyColumnAdapter
import tachiyomi.data.chapter.ChapterRepositoryImpl
import tachiyomi.data.data.newInstance
import tachiyomi.data.data.schema
import tachiyomi.domain.chapter.model.ChapterUpdate
import java.io.File

/** Host timings for the phone-speed work on the generated schema and the real query texts. Desktop ms do not predict the phone. */
class PhoneSpeedBenchmarkTest {

    @Test
    fun `marking beyond the visible page writes every series once and reloads the Feed once`() = runBlocking {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            Database::class.schema.create(driver)
            val db = open(driver)
            driver.execute(null, """
                WITH RECURSIVE titles(id) AS (VALUES(1) UNION ALL SELECT id+1 FROM titles WHERE id<60)
                INSERT INTO mangas(_id,source,url,title,status,favorite,initialized,viewer,chapter_flags,cover_last_modified,date_added)
                SELECT id,1,'url-'||id,'Title '||id,1,1,1,0,0,0,0 FROM titles
            """.trimIndent(), 0)
            driver.execute(null, """
                WITH RECURSIVE ch(id) AS (VALUES(1) UNION ALL SELECT id+1 FROM ch WHERE id<2500)
                INSERT INTO chapters(_id,manga_id,url,name,read,bookmark,last_page_read,chapter_number,source_order,date_fetch,date_upload)
                SELECT id,(id-1)%60+1,'chapter-'||id,'Chapter '||id,0,0,0,id,0,id,id FROM ch
            """.trimIndent(), 0)
            var transactions = 0
            val handler = AndroidDatabaseHandler(db, driver)
            val chapters = ChapterRepositoryImpl(object : DatabaseHandler by handler {
                override suspend fun <T> await(inTransaction: Boolean, block: suspend Database.() -> T): T {
                    if (inTransaction) transactions++
                    return handler.await(inTransaction, block)
                }
            })
            val repo = UpdatesRepositoryImpl(handler)
            val page = db.updatesViewQueries.getRecentUpdatesWithFilters(
                after = 0, limit = 500, read = null, started = null, bookmarked = null, hideExcludedScanlators = 0,
            )
            assertEquals(500, page.executeAsList().size)
            // Several thousand ids: more batches than SQLite's oldest variable limit of 999 allows in one IN list.
            val ids = repo.awaitFeedChapterIds(0, "", false)
            assertEquals(2500, ids.size)
            val targets = chapters.getChaptersByIds(ids)
            assertEquals(2500, targets.size)
            assertEquals(60, targets.map { it.mangaId }.toSet().size)
            var reloads = 0
            var readOnPage = 0
            val listener = Query.Listener {
                reloads++
                readOnPage = page.executeAsList().count { it.read }
            }
            page.addListener(listener)
            try {
                chapters.updateAll(targets.map { ChapterUpdate(id = it.id, read = true) })
            } finally {
                page.removeListener(listener)
            }
            assertEquals(1, transactions)
            assertEquals(1, reloads)
            assertEquals(500, readOnPage)
            assertTrue(repo.awaitFeedChapterIds(0, "", false).isEmpty())
            val updated = chapters.getChaptersByIds(ids)
            assertEquals(2500, updated.count { it.read && it.lastModifiedAt > 0 && it.version == 1L })
            println("Mark all: ${updated.size} chapter writes, $transactions transaction, $reloads Feed reload")
        } finally {
            driver.close()
        }
    }

    @Test
    fun `synthetic phone-sized library`() = runBlocking {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            driver.execute(null, "PRAGMA synchronous = OFF", 0)
            driver.execute(null, "PRAGMA journal_mode = MEMORY", 0)
            Database::class.schema.create(driver)
            val db = open(driver)
            seed(driver)
            assertEquals(1954L, scalar(driver, "SELECT count(*) FROM mangas"))
            assertEquals(85000L, scalar(driver, "SELECT count(*) FROM chapters"))

            val feedPage = db.updatesViewQueries.getRecentUpdatesWithFilters(
                after = 0, limit = 500, read = null, started = null, bookmarked = null, hideExcludedScanlators = 0,
            )
            println("PHONE_SPEED sqlite=${scalarText(driver, "SELECT sqlite_version()")} rows feed=${feedPage.executeAsList().size}")

            // 1. Query texts: the one in updatesView.sq against the same text with the other join keyword, alternating.
            val file = viewQueries()
            val arguments = mapOf("after" to "0", "limit" to "500", "read" to "0", "started" to "NULL", "bookmarked" to "NULL", "hideExcludedScanlators" to "0")
            for ((label, name) in listOf("feed" to "getRecentUpdatesWithFilters", "history" to "getRecentUpdates", "byRead" to "getUpdatesByReadStatus")) {
                val text = file.getValue(name)
                val cross = "CROSS JOIN" in text
                val a = bind(text, arguments)
                val b = bind(text.replace("CROSS JOIN ", "JOIN "), arguments)
                val (first, second) = alternating({ timed { rows(driver, a) } }, { timed { rows(driver, b) } })
                val (crossMs, joinMs) = if (cross) first to second else second to first
                assertEquals(rows(driver, a), rows(driver, b), name)
                val winner = if (joinMs < crossMs) "JOIN" else "CROSS JOIN"
                println("PHONE_SPEED query=$label crossJoinMs=${ms(crossMs)} joinMs=${ms(joinMs)} faster=$winner rows=${rows(driver, a).size}")
                if (label == "feed") {
                    println("PHONE_SPEED planCrossJoin=${plan(driver, a)}")
                    println("PHONE_SPEED planJoin=${plan(driver, b)}")
                }
            }
            repeat(3) { db.libraryViewQueries.library().executeAsList().hashCode() }
            val libraryTimes = median { timed { db.libraryViewQueries.library().executeAsList().hashCode() } }
            println("PHONE_SPEED query=library ms=${ms(libraryTimes)}")

            // 2. Library update: the whole manga row per title (old) against the favorite flag by id (new), alternating.
            suspend fun updateTitles(narrow: Boolean): Long {
                val start = System.nanoTime()
                handler(db, driver).await(inTransaction = true) {
                    for (id in 1L..877L) {
                        if (narrow) {
                            db.mangasQueries.favoriteById(id).executeAsOneOrNull()
                        } else {
                            db.mangasQueries.getMangaById(id).executeAsOne()
                        }
                        driver.execute(null, "UPDATE chapters SET date_fetch = date_fetch + 1 WHERE manga_id = $id", 0)
                    }
                }
                return System.nanoTime() - start
            }
            val (wide, narrow) = alternating({ updateTitles(narrow = false) }, { updateTitles(narrow = true) })
            println("PHONE_SPEED update877 wideMs=${ms(wide)} narrowMs=${ms(narrow)}")

            // 3. Mark all read: one lookup, one write and one Feed reload per title (old) against one for all (new).
            val chapters = ChapterRepositoryImpl(handler(db, driver))
            val updates = UpdatesRepositoryImpl(handler(db, driver))
            val all = runBlocking { updates.awaitFeedChapterIds(0, "", false) }
            val byTitle = db.updatesViewQueries.getFeedChapterIds(0, 0).executeAsList().groupBy { it.mangaId }.toSortedMap()
            assertEquals(all.size, byTitle.values.sumOf { rows -> rows.map { it.chapterId }.toSet().size })
            val sample = byTitle.keys.take(OldPathTitles).toList()
            var reloads = 0
            val listener = Query.Listener {
                reloads++
                feedPage.executeAsList()
            }
            val reloadsPerRun = mutableListOf<Pair<Int, Int>>()
            suspend fun mark(ids: List<Long>) {
                val targets = chapters.getChaptersByIds(ids).filterNot { it.read }
                if (targets.isNotEmpty()) chapters.updateAll(targets.map { ChapterUpdate(id = it.id, read = true) })
            }
            suspend fun oldPath() {
                for (title in sample) mark(byTitle.getValue(title).map { it.chapterId })
            }
            suspend fun newPath() = mark(all)
            val oldTimes = mutableListOf<Long>()
            val newTimes = mutableListOf<Long>()
            for (round in 0..MarkAllRuns) {
                feedPage.addListener(listener)
                try {
                    resetRead(driver)
                    reloads = 0
                    val start = System.nanoTime()
                    oldPath()
                    val oldReloads = reloads
                    oldTimes += System.nanoTime() - start
                    resetRead(driver)
                    reloads = 0
                    val start2 = System.nanoTime()
                    newPath()
                    newTimes += System.nanoTime() - start2
                    reloadsPerRun += oldReloads to reloads
                } finally {
                    feedPage.removeListener(listener)
                }
            }
            assertTrue(runBlocking { updates.awaitFeedChapterIds(0, "", false) }.isEmpty())
            val oldMedian = oldTimes.drop(1).sorted()[MarkAllRuns / 2]
            val newMedian = newTimes.drop(1).sorted()[MarkAllRuns / 2]
            println(
                "PHONE_SPEED markAll unread=${all.size} titles=${byTitle.size} oldPerTitleMs=${ms(oldMedian / sample.size)} " +
                    "oldSampleTitles=${sample.size} oldSampleMs=${ms(oldMedian)} newAllMs=${ms(newMedian)} reloads=$reloadsPerRun",
            )
        } finally {
            driver.close()
        }
    }

    private fun open(driver: SqlDriver) = Database::class.newInstance(
        driver,
        Chapters.Adapter(MemoColumnAdapter),
        History.Adapter(DateColumnAdapter),
        Mangas.Adapter(StringListColumnAdapter, UpdateStrategyColumnAdapter, MemoColumnAdapter),
    )

    private fun handler(db: Database, driver: SqlDriver) = AndroidDatabaseHandler(db, driver)

    private fun seed(driver: SqlDriver) {
        driver.execute(null, "INSERT INTO categories(_id,name,sort,flags,manga_order,hidden) VALUES (1,'A',0,0,'',0),(2,'B',1,0,'',0)", 0)
        // 1,954 titles; 93 merged parents from the merged source; their children are the titles outside the library.
        driver.execute(null, """
            WITH RECURSIVE t(id) AS (VALUES(1) UNION ALL SELECT id+1 FROM t WHERE id<1954)
            INSERT INTO mangas(_id,source,url,description,title,status,thumbnail_url,favorite,initialized,viewer,chapter_flags,cover_last_modified,date_added,calculate_interval,notes)
            SELECT id, CASE WHEN id<=93 THEN 6969 ELSE 1 END, 'url-'||id, 'description-'||id||replace(hex(zeroblob(4000)),'0','x'), 'Title '||id, 1,
                'https://example.invalid/'||id||'/'||replace(hex(zeroblob(1000)),'0','t'),
                CASE WHEN id>93 AND id BETWEEN 1000 AND 1092 THEN 0 ELSE 1 END, 1, 0, 0, 0, 0, 0, 'notes' FROM t
        """.trimIndent(), 0)
        driver.execute(null, """
            INSERT INTO mangas_categories(_id,manga_id,category_id)
            SELECT _id, _id, CASE WHEN _id<=877 THEN 1 WHEN _id<=1948 THEN 2 END FROM mangas WHERE _id<=1948
        """.trimIndent(), 0)
        driver.execute(null, """
            WITH RECURSIVE m(id) AS (VALUES(1) UNION ALL SELECT id+1 FROM m WHERE id<93)
            INSERT INTO merged(_id,info_manga,get_chapter_updates,chapter_sort_mode,chapter_priority,download_chapters,merge_id,merge_url,manga_id,manga_url,manga_source)
            SELECT id,0,1,0,0,1,id,'merge-'||id,999+id,'child-'||(999+id),1 FROM m
        """.trimIndent(), 0)
        driver.execute(null, "INSERT INTO excluded_scanlators(manga_id,scanlator) SELECT _id, 'Group B' FROM mangas WHERE _id<=120", 0)
        // 85,000 chapters round-robin over the titles; the first 4,000 are unread.
        driver.execute(null, """
            WITH RECURSIVE c(id) AS (VALUES(1) UNION ALL SELECT id+1 FROM c WHERE id<85000)
            INSERT INTO chapters(_id,manga_id,url,name,scanlator,read,bookmark,last_page_read,chapter_number,source_order,date_fetch,date_upload)
            SELECT id,(id-1)%1954+1,'chapter-'||id,'Chapter '||id, CASE WHEN id%5=0 THEN 'Group A & Group B' ELSE 'Group A' END,
                CASE WHEN id<=4000 THEN 0 ELSE 1 END, 0, 0, id, 0, 1000000+id, 1000000+id FROM c
        """.trimIndent(), 0)
    }

    private fun resetRead(driver: SqlDriver) {
        driver.execute(null, "UPDATE chapters SET read = CASE WHEN _id <= 4000 THEN 0 ELSE 1 END", 0)
    }

    /** Every labelled statement of the Feed's SQL file, as the compiler reads it. */
    private fun viewQueries(): Map<String, String> =
        Regex("(?m)^(\\w+):\\r?\\n((?s).*?);\\s*$").findAll(File("src/main/sqldelight/tachiyomi/view/updatesView.sq").readText())
            .associate { it.groupValues[1] to it.groupValues[2] }

    private fun bind(sql: String, arguments: Map<String, String>): String =
        Regex(":(\\w+)").replace(sql) { m -> arguments[m.groupValues[1]] ?: error("no value for ${m.value}") }

    private fun rows(driver: SqlDriver, sql: String): List<List<String?>> {
        val result = mutableListOf<List<String?>>()
        driver.executeQuery(
            null,
            sql,
            { cursor ->
                while (cursor.next().value) result.addAll(listOf((0 until 16).map { cursor.getString(it) }))
                QueryResult.Value(Unit)
            },
            0,
        )
        return result
    }

    private fun plan(driver: SqlDriver, sql: String): String {
        val lines = mutableListOf<String>()
        driver.executeQuery(
            null,
            "EXPLAIN QUERY PLAN $sql",
            { cursor ->
                while (cursor.next().value) lines += cursor.getString(3).orEmpty()
                QueryResult.Value(Unit)
            },
            0,
        )
        return lines.joinToString(" || ")
    }

    private fun scalar(driver: SqlDriver, sql: String): Long =
        driver.executeQuery(null, sql, { cursor -> cursor.next(); QueryResult.Value(cursor.getLong(0)!!) }, 0).value

    private fun scalarText(driver: SqlDriver, sql: String): String =
        driver.executeQuery(null, sql, { cursor -> cursor.next(); QueryResult.Value(cursor.getString(0)!!) }, 0).value

    /** Medians of two variants measured in the same run, one after the other in every round after a warm-up each. */
    private inline fun alternating(first: () -> Long, second: () -> Long): Pair<Long, Long> {
        first()
        second()
        val a = mutableListOf<Long>()
        val b = mutableListOf<Long>()
        repeat(Runs) { round ->
            // Alternate the order too: whichever ran second in one round runs first in the next.
            if (round % 2 == 0) {
                a += first()
                b += second()
            } else {
                b += second()
                a += first()
            }
        }
        return a.sorted()[Runs / 2] to b.sorted()[Runs / 2]
    }

    private inline fun median(block: () -> Long): Long {
        block()
        block()
        return List(7) { block() }.sorted()[3]
    }

    private inline fun timed(block: () -> Unit): Long {
        val start = System.nanoTime()
        block()
        return System.nanoTime() - start
    }

    /** Milliseconds with one decimal. */
    private fun ms(nanos: Long): String = "${"%.1f".format(nanos / 1_000_000.0)}"

    private companion object {
        /** Titles marked by the old per-title path in each round; it costs a Feed reload per title. */
        const val OldPathTitles = 25
        const val Runs = 5
        const val MarkAllRuns = 3
    }
}
