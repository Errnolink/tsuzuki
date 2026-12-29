package dev.errnolink.tsuzuki.database

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.data.Database
import tachiyomi.data.data.schema

/**
 * Upgrades a filled database of version 57, the last one before extension stores had an approval.
 * `schema/57.sql` is that version's schema, frozen from the commit before migration 57.
 */
class DatabaseUpgradeTest {

    private val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)

    @AfterEach
    fun tearDown() = driver.close()

    @Test
    fun `everything in a filled database survives the upgrade`() {
        createVersion57()
        val tables = driver.names("table")
        val before = tables.associateWith { driver.rows("SELECT * FROM $it") }
        before.forEach { (table, rows) -> assertTrue(rows.isNotEmpty(), "$table is empty, so nothing is proven") }
        assertEquals(TITLES * CHAPTERS, before.getValue("chapters").size)

        upgrade()

        assertEquals((tables + MERGE_TABLES).sorted(), driver.names("table").sorted())
        (tables - "extension_store" - "categories" - "chapters").forEach { table ->
            assertEquals(before.getValue(table), driver.rows("SELECT * FROM $table"), table)
        }
        assertEquals(before.getValue("categories"), driver.rows("SELECT $CATEGORY_COLUMNS FROM categories"))
        assertEquals(before.getValue("chapters").map { it + null }, driver.rows("SELECT * FROM chapters"))
        assertEquals(
            before.getValue("extension_store"),
            driver.rows("SELECT $STORE_COLUMNS FROM extension_store"),
        )
        assertEquals(
            listOf(listOf("https://a.invalid", "1"), listOf("https://blank.invalid", "0"), listOf("https://keyless.invalid", "0")),
            driver.rows("SELECT index_url, approved FROM extension_store ORDER BY index_url"),
        )
        assertEquals(listOf(listOf("ok")), driver.rows("PRAGMA integrity_check"))
        assertEquals(emptyList<List<String?>>(), driver.rows("PRAGMA foreign_key_check"))
    }

    @Test
    fun `from every version since 56 the categories come through with the tag as their icon`() {
        for (version in 56..59) {
            JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).use { old ->
                createVersion57(old)
                if (version == 56) {
                    old.execute(null, "DROP TABLE eh_favorites", 0)
                    old.execute(null, "DROP TABLE eh_favorites_alternatives", 0)
                } else {
                    Database::class.schema.migrate(old, 57, version.toLong())
                }
                val categories = old.rows("SELECT * FROM categories")
                val filed = old.rows("SELECT * FROM mangas_categories")
                assertEquals(listOf("", "Reading", "後で"), categories.map { it[1] })
                assertTrue(filed.size > TITLES / 2)
                val columns = "SELECT name FROM pragma_table_info('categories') WHERE name = 'icon'"
                assertEquals(emptyList<List<String?>>(), old.rows(columns), "version $version already had icons")

                Database::class.schema.migrate(old, version.toLong(), Database::class.schema.version)

                assertEquals(categories, old.rows("SELECT $CATEGORY_COLUMNS FROM categories"), "from $version")
                assertEquals(filed, old.rows("SELECT * FROM mangas_categories"), "from $version")
                assertEquals(categories.map { listOf(null) }, old.rows("SELECT icon FROM categories"), "from $version")
                assertEquals(listOf(listOf("ok")), old.rows("PRAGMA integrity_check"))

                // The upgraded trigger counts an icon as a change, and nothing else moves with it.
                old.execute(null, "UPDATE categories SET icon = 'crown' WHERE name = 'Reading'", 0)
                old.execute(null, "UPDATE categories SET icon = 'crown' WHERE name = 'Reading'", 0)
                val versions = "SELECT name, icon, version FROM categories WHERE _id > 0 ORDER BY _id"
                assertEquals(listOf(listOf("Reading", "crown", "3"), listOf("後で", null, "1")), old.rows(versions), "from $version")
            }
        }
    }

    @Test
    fun `upgrading a 0_4_2 library keeps every row and installs the fresh schema`() {
        createVersion57()
        Database::class.schema.migrate(driver, 57, 61)
        driver.execute(null, "INSERT INTO merge_origin(_id, manga_id, source, url, role) VALUES (1, 1, 7, '/x', 'primary')", 0)
        driver.execute(null, "UPDATE chapters SET origin_id = 1 WHERE manga_id = 1", 0)
        val before = driver.names("table").associateWith { driver.rows("SELECT * FROM $it") }

        Database::class.schema.migrate(driver, 61, Database::class.schema.version)

        before.forEach { (table, rows) -> assertEquals(rows, driver.rows("SELECT * FROM $table"), table) }
        assertEquals(listOf(listOf("ok")), driver.rows("PRAGMA integrity_check"))
        assertEquals(emptyList<List<String?>>(), driver.rows("PRAGMA foreign_key_check"))
        JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).use { fresh ->
            Database::class.schema.create(fresh)
            listOf("index", "trigger", "view").forEach { type ->
                assertEquals(fresh.definitions(type), driver.definitions(type), type)
            }
        }
    }

    @Test
    fun `an upgraded database has the schema of a new one`() {
        createVersion57()
        upgrade()

        JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).use { fresh ->
            Database::class.schema.create(fresh)
            assertEquals(fresh.names("table"), driver.names("table"))
            fresh.names("table").forEach { table ->
                assertEquals(
                    fresh.rows("SELECT name, type, \"notnull\", pk FROM pragma_table_info('$table')"),
                    driver.rows("SELECT name, type, \"notnull\", pk FROM pragma_table_info('$table')"),
                    table,
                )
            }
            listOf("index", "trigger", "view").forEach { type ->
                assertEquals(fresh.definitions(type), driver.definitions(type), type)
            }
            // SQLite settles ties for the newest index, so both must end on the same one (58.sqm).
            val newest = "SELECT name FROM sqlite_master WHERE type = 'index' AND tbl_name = 'chapters' ORDER BY rowid DESC LIMIT 1"
            assertEquals(listOf(listOf("merge_release_order")), fresh.rows(newest))
            assertEquals(fresh.rows(newest), driver.rows(newest))
        }
    }

    @Test
    fun `an upgrade that is cut off changes nothing and works the next time`() {
        createVersion57()
        val before = snapshot()

        // Android runs an upgrade in one transaction, so a crash or a full disk rolls it back.
        driver.execute(null, "BEGIN", 0)
        val statements = countStatements { Database::class.schema.migrate(it, 57, Database::class.schema.version) }
        driver.execute(null, "ROLLBACK", 0)
        assertEquals(before, snapshot())

        for (failAt in 1..statements) {
            driver.execute(null, "BEGIN", 0)
            assertThrows(IllegalStateException::class.java) {
                Database::class.schema.migrate(FailingDriver(driver, failAt), 57, Database::class.schema.version)
            }
            driver.execute(null, "ROLLBACK", 0)
            assertEquals(before, snapshot(), "cut off at statement $failAt")
        }

        upgrade()
        assertEquals(TITLES * CHAPTERS, driver.rows("SELECT * FROM chapters").size)
    }

    /** Migration 60, the storage of the Neko-style merges: it only adds, on the present schema with its tables filled. */
    @Test
    fun `migration 60 keeps every row of a filled version 60 and adds empty tables`() {
        createVersion57()
        Database::class.schema.migrate(driver, 57, 60)
        val tables = driver.names("table")
        val before = tables.associateWith { driver.rows("SELECT * FROM $it") }
        before.forEach { (table, rows) -> assertTrue(rows.isNotEmpty(), "$table is empty, so nothing is proven") }

        Database::class.schema.migrate(driver, 60, Database::class.schema.version)

        assertEquals((tables + MERGE_TABLES).sorted(), driver.names("table").sorted())
        (tables - "chapters").forEach { table ->
            assertEquals(before.getValue(table), driver.rows("SELECT * FROM $table"), table)
        }
        val columns = driver.rows("SELECT name FROM pragma_table_info('chapters')").map { it[0]!! }
        assertEquals("origin_id", columns.last())
        assertEquals(before.getValue("chapters"), driver.rows("SELECT ${columns.dropLast(1).joinToString(",")} FROM chapters"))
        assertEquals(before.getValue("chapters").size, driver.rows("SELECT * FROM chapters WHERE origin_id IS NULL").size)
        MERGE_TABLES.forEach { table -> assertTrue(driver.rows("SELECT * FROM $table").isEmpty(), "$table is not empty") }
        assertEquals(listOf(listOf("ok")), driver.rows("PRAGMA integrity_check"))
        assertEquals(emptyList<List<String?>>(), driver.rows("PRAGMA foreign_key_check"))
    }

    @Test
    fun `migration 60 that is cut off changes nothing`() {
        createVersion57()
        Database::class.schema.migrate(driver, 57, 60)
        val before = snapshot()

        driver.execute(null, "BEGIN", 0)
        val statements = countStatements { Database::class.schema.migrate(it, 60, Database::class.schema.version) }
        driver.execute(null, "ROLLBACK", 0)
        assertEquals(before, snapshot())

        for (failAt in 1..statements) {
            driver.execute(null, "BEGIN", 0)
            assertThrows(IllegalStateException::class.java) {
                Database::class.schema.migrate(FailingDriver(driver, failAt), 60, Database::class.schema.version)
            }
            driver.execute(null, "ROLLBACK", 0)
            assertEquals(before, snapshot(), "cut off at statement $failAt")
        }
        Database::class.schema.migrate(driver, 60, Database::class.schema.version)
        assertTrue(MERGE_TABLES.all { it in driver.names("table") })
    }

    @Test
    fun `a chapter with an origin sits on the origin's owner, once by address`() {
        Database::class.schema.create(driver)
        fun title(url: String, favorite: Int) = driver.execute(
            null,
            "INSERT INTO mangas(source, url, title, status, favorite, initialized, viewer, chapter_flags, cover_last_modified, date_added, update_strategy) VALUES (1, '$url', 'T', 0, $favorite, 1, 1, 0, 0, 0, 0)",
            0,
        )
        title("/a", 1)
        title("/b", 0)
        val (owner, other) = driver.rows("SELECT _id FROM mangas ORDER BY _id").map { it.single()!!.toLong() }
        driver.execute(null, "INSERT INTO merge_origin(_id, manga_id, source, url, role) VALUES (1, $owner, 7, '/x', 'primary')", 0)
        // One primary per owner, one live row for a key.
        assertThrows(Exception::class.java) {
            driver.execute(null, "INSERT INTO merge_origin(_id, manga_id, source, url, role) VALUES (2, $owner, 8, '/y', 'primary')", 0)
        }
        assertThrows(Exception::class.java) {
            driver.execute(null, "INSERT INTO merge_origin(_id, manga_id, source, url, role) VALUES (3, $other, 7, '/x', 'attached')", 0)
        }
        val insert = "INSERT INTO chapters(manga_id, url, name, read, bookmark, last_page_read, chapter_number, source_order, date_fetch, date_upload, memo) VALUES (?, '/1', 'One', 0, 0, 0, 1, 1, 1, 1, '{}')"
        // The ownership the plan asks for: a chapter with an origin is on that origin's owner.
        driver.execute(null, insert, 1) { bindLong(0, other) }
        assertThrows(Exception::class.java) { driver.execute(null, "UPDATE chapters SET origin_id = 1", 0) }
        driver.execute(null, "UPDATE chapters SET manga_id = $owner", 0)
        driver.execute(null, "UPDATE chapters SET origin_id = 1", 0)
        // One release by origin and exact address; the same address under another origin is another release.
        driver.execute(null, insert, 1) { bindLong(0, owner) }
        assertThrows(Exception::class.java) { driver.execute(null, "UPDATE chapters SET origin_id = 1 WHERE origin_id IS NULL", 0) }
        driver.execute(null, "INSERT INTO merge_origin(_id, manga_id, source, url, role) VALUES (2, $owner, 9, '/y', 'attached')", 0)
        driver.execute(null, "UPDATE chapters SET origin_id = 2 WHERE origin_id IS NULL", 0)
        assertEquals(
            listOf(listOf("1", "7", "/x", "/1"), listOf("2", "9", "/y", "/1")),
            driver.rows("SELECT origin_id, listing_source, listing_url, url FROM mergeReleaseKey ORDER BY origin_id"),
        )
        assertEquals(listOf(listOf("ok")), driver.rows("PRAGMA integrity_check"))
    }

    private fun upgrade() {
        Database::class.schema.migrate(driver, 57, Database::class.schema.version)
    }

    private fun snapshot() = driver.names("table").associateWith { driver.rows("SELECT * FROM $it") } to
        listOf("table", "index", "trigger", "view").map { driver.definitions(it) }

    private fun countStatements(block: (SqlDriver) -> Unit): Int {
        val counting = FailingDriver(driver, failAt = Int.MAX_VALUE)
        block(counting)
        return counting.count
    }

    private class FailingDriver(
        private val driver: SqlDriver,
        private val failAt: Int,
    ) : SqlDriver by driver {
        var count = 0

        override fun execute(
            identifier: Int?,
            sql: String,
            parameters: Int,
            binders: (app.cash.sqldelight.db.SqlPreparedStatement.() -> Unit)?,
        ): QueryResult<Long> {
            check(++count != failAt) { "disk full" }
            return driver.execute(identifier, sql, parameters, binders)
        }
    }

    private fun createVersion57(driver: SqlDriver = this.driver) {
        val schema = checkNotNull(javaClass.getResource("/schema/57.sql")).readText().replace("\r\n", "\n")
        schema.split("\n;;\n").forEach { driver.execute(null, it, 0) }
        fill(driver)
    }

    private fun fill(driver: SqlDriver) {
        fun run(sql: String) = driver.execute(null, sql, 0)
        val titles = "WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM n WHERE i < $TITLES)"
        val chapters = "WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM n WHERE i < ${TITLES * CHAPTERS})"
        run(
            """
            $titles INSERT INTO mangas(_id, source, url, artist, genre, title, status, thumbnail_url, favorite, last_update,
                next_update, initialized, viewer, chapter_flags, cover_last_modified, date_added, last_modified_at,
                favorite_modified_at, version, notes)
            SELECT i, i % 7, '/title/' || i, 'Artist', 'Action, 日本語', 'Title ' || i, 1, 'https://c.invalid/' || i, i % 5 > 0,
                1000 + i, 2000 + i, 1, 0, i % 4, 3000 + i, 4000 + i, 5000 + i, 6000 + i, i % 9, 'note ' || i FROM n
            """,
        )
        run(
            """
            $chapters INSERT INTO chapters(_id, manga_id, url, name, scanlator, read, bookmark, last_page_read, chapter_number,
                source_order, date_fetch, date_upload, last_modified_at, version)
            SELECT i, (i - 1) / $CHAPTERS + 1, '/chapter/' || i, 'Chapter ' || i, CASE WHEN i % 3 = 0 THEN NULL ELSE 'Group' END,
                i % 2, i % 11 = 0, i % 20, (i - 1) % $CHAPTERS + 0.5, (i - 1) % $CHAPTERS, 7000 + i, 8000 + i, 9000 + i, i % 6 FROM n
            """,
        )
        run("INSERT INTO history(chapter_id, last_read, time_read) SELECT _id, 10000 + _id, _id % 600 FROM chapters WHERE read = 1")
        run("INSERT INTO categories(name, sort, flags, manga_order, uid, version) VALUES ('Reading', 1, 0, '', 11, 2), ('後で', 2, 64, '', 12, 1)")
        run("INSERT INTO mangas_categories(manga_id, category_id) SELECT _id, _id % 2 + 1 FROM mangas WHERE favorite = 1")
        run(
            """
            INSERT INTO manga_sync(manga_id, sync_id, remote_id, library_id, title, last_chapter_read, total_chapters, status,
                score, remote_url, start_date, finish_date, private)
            SELECT _id, 1 + _id % 3, 50000 + _id, NULL, title, 3.5, 20, 1, 8.5, 'https://t.invalid/' || _id, 1, 0, _id % 2 FROM mangas
            """,
        )
        run(
            """
            INSERT INTO extension_store($STORE_COLUMNS) VALUES
                ('https://a.invalid', 'Store', 'A', '${"a".repeat(64)}', 'https://a.invalid', NULL, 0, NULL),
                ('https://keyless.invalid', 'Keyless', 'K', 'NO_SIGNING_KEY', 'https://keyless.invalid', 'discord', 1, NULL),
                ('https://blank.invalid', 'Blank', 'B', '', 'https://blank.invalid', NULL, 0, 'https://blank.invalid/list')
            """,
        )
        // One row for each of the smaller tables, pointing at title 1 and chapter 1.
        driver.names("table").filter { driver.rows("SELECT * FROM $it LIMIT 1").isEmpty() }.forEach { table ->
            val columns = driver.rows("SELECT name, type FROM pragma_table_info('$table')")
            val values = columns.joinToString { (_, type) -> if (type == "INTEGER") "1" else if (type == "REAL") "1.5" else "'x'" }
            run("INSERT INTO $table(${columns.joinToString { "\"${it[0]}\"" }}) VALUES ($values)")
        }
    }

    private fun SqlDriver.names(type: String) = definitions(type).keys

    private fun SqlDriver.definitions(type: String): Map<String, String> =
        rows("SELECT name, sql FROM sqlite_master WHERE type = '$type' AND sql IS NOT NULL AND name NOT LIKE 'sqlite_%' ORDER BY name")
            .associate { (name, sql) ->
                name!! to sql!!.replace(Regex("--[^\n]*"), "").replace("IF NOT EXISTS ", "").replace(Regex("\\s+"), " ").trim()
            }

    private fun SqlDriver.rows(sql: String): List<List<String?>> = executeQuery(
        identifier = null,
        sql = sql,
        mapper = { cursor ->
            val columns = (cursor as app.cash.sqldelight.driver.jdbc.JdbcCursor).resultSet.metaData.columnCount
            val rows = mutableListOf<List<String?>>()
            while (cursor.next().value) rows += List(columns) { cursor.getString(it) }
            QueryResult.Value(rows)
        },
        parameters = 0,
    ).value

    private companion object {
        val MERGE_TABLES = listOf("merge_origin", "merge_tracker_parked", "merge_conflict", "merge_recovery", "merge_alias", "merge_journal", "merge_receipt", "merge_outbox")

        const val TITLES = 200
        const val CHAPTERS = 50
        const val CATEGORY_COLUMNS = "_id, name, sort, flags, manga_order, hidden, uid, version, last_modified_at, is_syncing"
        const val STORE_COLUMNS =
            "index_url, name, badge_label, signing_key, contact_website, contact_discord, is_legacy, extension_list_url"
    }
}
