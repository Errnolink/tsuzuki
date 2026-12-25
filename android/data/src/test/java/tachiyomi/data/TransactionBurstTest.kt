package tachiyomi.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import tachiyomi.data.data.newInstance
import tachiyomi.data.data.schema
import java.io.File
import java.util.Properties

class TransactionBurstTest {

    // A file, because the driver gives all threads one connection to a database in memory, and they would start
    // transactions inside each other's
    private val file = File.createTempFile("burst", ".db")
    private val driver = JdbcSqliteDriver("jdbc:sqlite:$file", Properties().apply { setProperty("busy_timeout", "20000") })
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

    @Test
    fun `hundreds of transactions asked for at once from the IO threads all finish`() {
        // Its own scope, so a hang fails the test instead of holding it
        val scope = CoroutineScope(Job() + Dispatchers.IO)
        val done = runBlocking {
            withTimeout(20_000) {
                List(TRANSACTIONS) { id ->
                    scope.async { handler.await(inTransaction = true) { sourcesQueries.upsert(id.toLong(), "en", "Source $id") } }
                }.awaitAll()
            }
        }
        assertEquals(TRANSACTIONS, done.size)
        assertEquals(TRANSACTIONS, db.sourcesQueries.findAll().executeAsList().size)
    }

    private companion object {
        const val TRANSACTIONS = 300
    }
}
