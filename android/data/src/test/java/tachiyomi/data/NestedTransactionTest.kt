package tachiyomi.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.data.data.newInstance
import tachiyomi.data.data.schema
import java.io.File
import java.util.Properties

class NestedTransactionTest {

    // A file, because the driver gives all threads one connection to a database in memory, and they would start
    // transactions inside each other's
    private val file = File.createTempFile("nested", ".db")
    private val driver = JdbcSqliteDriver("jdbc:sqlite:$file", Properties().apply { setProperty("busy_timeout", "2000") })
        .also { Database::class.schema.create(it) }
    private val db = Database::class.newInstance(
        driver,
        Chapters.Adapter(MemoColumnAdapter),
        History.Adapter(DateColumnAdapter),
        Mangas.Adapter(StringListColumnAdapter, UpdateStrategyColumnAdapter, MemoColumnAdapter),
    )

    // Built as the app builds it
    private val handler = AndroidDatabaseHandler(db, driver)

    @AfterEach
    fun tearDown() {
        driver.close()
        file.delete()
    }

    /** In its own scope, so a hang fails the test instead of holding it. */
    private fun <T> run(block: suspend () -> T): Result<T> {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        return runBlocking { withTimeout(10_000) { scope.async { runCatching { block() } }.await() } }
    }

    private suspend fun nested(depth: Int, last: () -> Unit = {}) {
        handler.await(inTransaction = true) {
            sourcesQueries.upsert(depth.toLong(), "en", "Source $depth")
            if (depth > 1) nested(depth - 1, last) else last()
        }
    }

    @Test
    fun `a transaction inside a transaction inside a transaction finishes`() {
        run { nested(4) }.getOrThrow()
        assertEquals(4, db.sourcesQueries.findAll().executeAsList().size)
    }

    @Test
    fun `a failure in the innermost one undoes them all`() {
        assertTrue(run { nested(4) { error("stopped") } }.isFailure)
        assertEquals(0, db.sourcesQueries.findAll().executeAsList().size)
    }
}
