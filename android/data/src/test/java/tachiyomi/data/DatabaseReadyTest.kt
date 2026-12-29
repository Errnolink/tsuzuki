package tachiyomi.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

class DatabaseReadyTest {

    @Test
    fun `readers wait for an armed repair and never for an unarmed one`() = runBlocking {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            Database.Schema.create(driver)
            val db = Database(
                driver,
                Chapters.Adapter(MemoColumnAdapter),
                History.Adapter(DateColumnAdapter),
                Mangas.Adapter(StringListColumnAdapter, UpdateStrategyColumnAdapter, MemoColumnAdapter),
            )
            val ready = DatabaseReady()
            val gated = AndroidDatabaseHandler(db, driver, Dispatchers.Unconfined, repaired = ready)
            assertEquals(emptyList<Sources>(), gated.awaitList { sourcesQueries.findAll() })

            val repaired = ready.repairPending()
            val reader = async(start = CoroutineStart.UNDISPATCHED) { gated.awaitList { sourcesQueries.findAll() } }
            val subscriber = async(start = CoroutineStart.UNDISPATCHED) {
                gated.subscribeToList { sourcesQueries.findAll() }.first()
            }
            assertFalse(reader.isCompleted)
            assertFalse(subscriber.isCompleted)
            repaired.complete(Unit)
            withTimeout(10_000) {
                assertEquals(emptyList<Sources>(), reader.await())
                assertEquals(emptyList<Sources>(), subscriber.await())
            }
        } finally {
            driver.close()
        }
    }
}
