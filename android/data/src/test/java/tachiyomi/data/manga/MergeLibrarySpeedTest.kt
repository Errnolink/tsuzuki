package tachiyomi.data.manga

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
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

/**
 * Finding 13e benchmark & correctness test on 2,300 titles, 93 converted merged titles, 90,000 chapters.
 */
class MergeLibrarySpeedTest {

    @Test
    fun `merge_library queries on 2300 titles 93 merged 90000 chapters`() = runBlocking {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            driver.execute(null, "PRAGMA synchronous = OFF", 0)
            driver.execute(null, "PRAGMA journal_mode = MEMORY", 0)
            Database::class.schema.create(driver)
            val db = Database::class.newInstance(
                driver,
                Chapters.Adapter(MemoColumnAdapter),
                History.Adapter(DateColumnAdapter),
                Mangas.Adapter(StringListColumnAdapter, UpdateStrategyColumnAdapter, MemoColumnAdapter),
            )
            seed(driver)
            assertEquals(2300L, scalar(driver, "SELECT count(*) FROM mangas"))
            assertEquals(93L, scalar(driver, "SELECT count(*) FROM merge_journal"))
            assertEquals(90000L, scalar(driver, "SELECT count(*) FROM chapters"))

            val libMs = median { timed { db.merge_libraryQueries.libraryConverted().executeAsList() } }
            val updMs = median {
                timed {
                    db.merge_libraryQueries.getRecentUpdatesWithFiltersConverted(
                        after = 0L,
                        read = null,
                        started = null,
                        bookmarked = null,
                        hideExcludedScanlators = 1L,
                        limit = 500L,
                    ).executeAsList()
                }
            }
            val histMs = median {
                timed {
                    db.merge_libraryQueries.historyConverted(
                        bookmarkUnmask = 0L,
                        bookmarkMask = 0L,
                        unfinishedManga = null,
                        unfinishedChapter = null,
                        nonLibraryEntries = null,
                        query = "",
                    ).executeAsList()
                }
            }
            val libRows = db.merge_libraryQueries.libraryConverted().executeAsList()
            val updRows = db.merge_libraryQueries.getRecentUpdatesWithFiltersConverted(0L, null, null, null, 1L, 500L).executeAsList()
            val histRows = db.merge_libraryQueries.historyConverted(0L, 0L, null, null, null, "").executeAsList()

            println(
                "MERGE_LIBRARY_SPEED titles=${libRows.size} updates=${updRows.size} history=${histRows.size} " +
                    "libraryMs=${ms(libMs)} updatesMs=${ms(updMs)} historyMs=${ms(histMs)}",
            )

            // Verify converted title #1 excludes detached origin, parked removed chapter, recovery row, and excluded scanlator
            val merged1 = libRows.first { it._id == 1L }
            // Title 1 has 3 active origins * 15 chapters = 45, minus 1 removed, minus 3 excluded scanlator = 41
            // Plus 1 detached origin (5 chapters) and 1 recovery row (origin_id IS NULL) that MUST be excluded.
            assertEquals(41L, merged1.totalCount)
            assertEquals(1L, merged1.unavailableCount)
            assertEquals(2300, libRows.size)
        } finally {
            driver.close()
        }
    }

    private fun seed(driver: SqlDriver) {
        driver.execute(null, "INSERT INTO categories(_id,name,sort,flags,manga_order,hidden) VALUES (1,'Default',0,0,'',0)", 0)
        // 2,300 favorite titles; 1..93 are converted merged titles, 94..2300 are plain titles.
        driver.execute(
            null,
            """
            WITH RECURSIVE t(id) AS (VALUES(1) UNION ALL SELECT id+1 FROM t WHERE id<2300)
            INSERT INTO mangas(_id,source,url,title,status,favorite,initialized,viewer,chapter_flags,cover_last_modified,date_added)
            SELECT id, 1, '/m/'||id, 'Title '||id, 1, 1, 1, 0, 0, 0, 1000 FROM t
            """.trimIndent(),
            0,
        )
        driver.execute(
            null,
            """
            WITH RECURSIVE m(id) AS (VALUES(1) UNION ALL SELECT id+1 FROM m WHERE id<93)
            INSERT INTO merge_journal(manga_id,state,stage,generation,plan_version,legacy,title,created_at)
            SELECT id,'converted',8,1,1,'{}','{"sortMode":1}',1000 FROM m
            """.trimIndent(),
            0,
        )
        // 3 active origins + 1 detached origin per converted title
        driver.execute(
            null,
            """
            WITH RECURSIVE m(id) AS (VALUES(1) UNION ALL SELECT id+1 FROM m WHERE id<93)
            INSERT INTO merge_origin(_id,manga_id,source,url,role,title,priority,`update`,download)
            SELECT id*10+1, id, 1, '/m/'||id, 'primary', 'T'||id, 0, 1, 1 FROM m
            UNION ALL
            SELECT id*10+2, id, 2, '/b/'||id, 'attached', 'B'||id, 1, 1, 1 FROM m
            UNION ALL
            SELECT id*10+3, id, 3, '/c/'||id, 'attached', 'C'||id, 2, 1, 1 FROM m
            UNION ALL
            SELECT id*10+4, id, 4, '/d/'||id, 'detached', 'D'||id, 3, 0, 0 FROM m
            """.trimIndent(),
            0,
        )
        driver.execute(null, "INSERT INTO excluded_scanlators(manga_id,scanlator) SELECT _id, 'Blocked' FROM mangas WHERE _id <= 120", 0)

        // Merged active origins: 93 * 3 * 15 = 4,185 chapters
        driver.execute(
            null,
            """
            WITH RECURSIVE c(n) AS (VALUES(1) UNION ALL SELECT n+1 FROM c WHERE n<15)
            INSERT INTO chapters(manga_id,origin_id,url,name,scanlator,read,bookmark,last_page_read,chapter_number,source_order,date_fetch,date_upload,memo)
            SELECT MO.manga_id, MO._id, '/o/'||MO._id||'/'||c.n, 'Ch '||c.n,
                CASE WHEN c.n = 15 THEN 'Blocked' ELSE 'Good' END,
                CASE WHEN c.n <= 5 THEN 1 ELSE 0 END,
                CASE WHEN c.n = 1 THEN 1 ELSE 0 END,
                0, c.n, c.n, 2000 + c.n, 2000 + c.n,
                CASE
                    WHEN MO.priority = 0 AND c.n = 14 THEN CAST('{"nekoOriginRemoved":true}' AS BLOB)
                    WHEN MO.priority = 0 AND c.n = 13 THEN CAST('{"nekoUnavailable":true}' AS BLOB)
                    ELSE CAST('{}' AS BLOB)
                END
            FROM merge_origin MO CROSS JOIN c
            WHERE MO.role != 'detached'
            """.trimIndent(),
            0,
        )
        // Detached origins: 93 * 5 = 465 chapters
        driver.execute(
            null,
            """
            WITH RECURSIVE c(n) AS (VALUES(1) UNION ALL SELECT n+1 FROM c WHERE n<5)
            INSERT INTO chapters(manga_id,origin_id,url,name,scanlator,read,bookmark,last_page_read,chapter_number,source_order,date_fetch,date_upload,memo)
            SELECT MO.manga_id, MO._id, '/det/'||MO._id||'/'||c.n, 'Det '||c.n, 'Good', 0, 1, 0, c.n, c.n, 2000+c.n, 2000+c.n, CAST('{}' AS BLOB)
            FROM merge_origin MO CROSS JOIN c
            WHERE MO.role = 'detached'
            """.trimIndent(),
            0,
        )
        // Recovery rows on converted titles (origin_id IS NULL): 93 chapters
        driver.execute(
            null,
            """
            WITH RECURSIVE m(id) AS (VALUES(1) UNION ALL SELECT id+1 FROM m WHERE id<93)
            INSERT INTO chapters(manga_id,origin_id,url,name,scanlator,read,bookmark,last_page_read,chapter_number,source_order,date_fetch,date_upload,memo)
            SELECT id, NULL, '/rec/'||id, 'Rec', 'Good', 0, 0, 0, 99.0, 99, 2099, 2099, CAST('{}' AS BLOB) FROM m
            """.trimIndent(),
            0,
        )
        // Remaining chapters on plain titles (94..2300) to reach exactly 90,000 chapters total:
        // 90,000 - (4185 + 465 + 93) = 85,257 plain chapters
        driver.execute(
            null,
            """
            WITH RECURSIVE c(n) AS (VALUES(1) UNION ALL SELECT n+1 FROM c WHERE n<85257)
            INSERT INTO chapters(manga_id,origin_id,url,name,scanlator,read,bookmark,last_page_read,chapter_number,source_order,date_fetch,date_upload,memo)
            SELECT 94 + ((n - 1) % 2207), NULL, '/p/'||n, 'Ch '||n, 'Good',
                CASE WHEN n % 3 = 0 THEN 1 ELSE 0 END, 0, 0, (n % 50) + 1, n, 2000 + n, 2000 + n, CAST('{}' AS BLOB)
            FROM c
            """.trimIndent(),
            0,
        )
        // Seed history for 500 titles (including all 93 merged titles)
        driver.execute(
            null,
            """
            INSERT INTO history(chapter_id, last_read, time_read)
            SELECT MIN(_id), 5000000 + manga_id, 60000
            FROM chapters
            WHERE manga_id <= 500 AND (origin_id IS NOT NULL OR manga_id > 93)
            GROUP BY manga_id
            """.trimIndent(),
            0,
        )
    }

    private fun scalar(driver: SqlDriver, sql: String): Long =
        driver.executeQuery(null, sql, { cursor -> cursor.next(); QueryResult.Value(cursor.getLong(0)!!) }, 0).value

    private inline fun median(block: () -> Long): Long {
        block()
        return List(5) { block() }.sorted()[2]
    }

    private inline fun timed(block: () -> Unit): Long {
        val start = System.nanoTime()
        block()
        return System.nanoTime() - start
    }

    private fun ms(nanos: Long): String = "${"%.1f".format(nanos / 1_000_000.0)}"
}
