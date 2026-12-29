package dev.errnolink.tsuzuki.data

import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import dev.errnolink.tsuzuki.data.backup.WholeApplication
import dev.errnolink.tsuzuki.preference.TsuzukiPreferences
import eu.kanade.tachiyomi.BuildConfig
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import tachiyomi.data.AndroidDatabaseHandler
import tachiyomi.data.Chapters
import tachiyomi.data.Database
import tachiyomi.data.DatabaseReady
import tachiyomi.data.DateColumnAdapter
import tachiyomi.data.History
import tachiyomi.data.Mangas
import tachiyomi.data.MemoColumnAdapter
import tachiyomi.data.StringListColumnAdapter
import tachiyomi.data.UpdateStrategyColumnAdapter
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = WholeApplication::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class DbNullRepairTest {

    @Test
    fun `incomplete rows of an older version are repaired before the first reader sees them`() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val driver = AndroidSqliteDriver(Database.Schema, app, null, FrameworkSQLiteOpenHelperFactory())
        try {
            fun execute(sql: String) = driver.execute(null, sql, 0)
            execute(
                "INSERT INTO mangas(_id,source,url,title,status,favorite,initialized,viewer,chapter_flags,cover_last_modified,date_added) " +
                    "VALUES (1,1,'/m/1','One',1,1,1,0,0,0,0)",
            )
            // Keep the current column order but simulate a legacy table without NOT NULL constraints.
            execute("CREATE TABLE legacy AS SELECT * FROM chapters WHERE 0")
            execute("DROP TABLE chapters")
            execute("CREATE TABLE chapters AS SELECT * FROM legacy")
            execute("INSERT INTO chapters(_id,manga_id,url,name,read) VALUES (1,1,'/c/1',NULL,NULL)")
            val db = Database(
                driver,
                Chapters.Adapter(MemoColumnAdapter),
                History.Adapter(DateColumnAdapter),
                Mangas.Adapter(StringListColumnAdapter, UpdateStrategyColumnAdapter, MemoColumnAdapter),
            )
            val ready = DatabaseReady()
            val repaired = ready.repairPending()
            val gated = AndroidDatabaseHandler(db, driver, Dispatchers.Unconfined, repaired = ready)
            val reader = async(start = CoroutineStart.UNDISPATCHED) {
                gated.awaitList { chaptersQueries.getChaptersByMangaId(1L, 0L, 0L, 0L) }.single()
            }
            assertFalse("the reader ran before the repair", reader.isCompleted)
            DbNullRepair(AndroidDatabaseHandler(db, driver), Injekt.get()).run()
            repaired.complete(Unit)
            val chapter = withTimeout(10_000) { reader.await() }
            assertEquals("", chapter.name)
            assertFalse(chapter.read)
            assertEquals(BuildConfig.VERSION_CODE, Injekt.get<TsuzukiPreferences>().nullRepairLastVersionCode().get())
        } finally {
            driver.close()
        }
    }
}
