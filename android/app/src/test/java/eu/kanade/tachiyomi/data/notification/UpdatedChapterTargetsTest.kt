package eu.kanade.tachiyomi.data.notification

import dev.errnolink.tsuzuki.data.library.UpdatedChapterTargets
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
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
import tachiyomi.data.chapter.ChapterRepositoryImpl
import tachiyomi.domain.chapter.interactor.GetChapter
import tachiyomi.domain.chapter.model.Chapter

class UpdatedChapterTargetsTest {
    @Test
    fun `merged notification resolves each child even when both sources use the same URL`() = runTest {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            Database.Schema.create(driver)
            val db = Database(
                driver = driver,
                historyAdapter = History.Adapter(last_readAdapter = DateColumnAdapter),
                mangasAdapter = Mangas.Adapter(
                    genreAdapter = StringListColumnAdapter,
                    update_strategyAdapter = UpdateStrategyColumnAdapter,
                    memoAdapter = MemoColumnAdapter,
                ),
                chaptersAdapter = Chapters.Adapter(memoAdapter = MemoColumnAdapter),
            )
            driver.execute(
                null,
                """
                INSERT INTO mangas (_id, source, url, title, status, favorite, initialized, viewer, chapter_flags, cover_last_modified, date_added)
                VALUES (10, 6969, '/parent', 'Merge', 1, 1, 1, 0, 0, 0, 0),
                       (11, 101, '/a', 'A', 1, 0, 1, 0, 0, 0, 0),
                       (12, 102, '/b', 'B', 1, 0, 1, 0, 0, 0, 0)
                """.trimIndent(),
                0,
            )
            val repository = ChapterRepositoryImpl(AndroidDatabaseHandler(db, driver, Dispatchers.Default, Dispatchers.Default))
            val getChapter = GetChapter(repository)
            val a = Chapter.create().copy(mangaId = 11, url = "/chapter/1")
            val inserted = repository.addAll(listOf(a, a.copy(mangaId = 12)))
            val targets = UpdatedChapterTargets(inserted.toTypedArray())

            assertNull(getChapter.await(a.url, 10))
            assertEquals(listOf(11L, 12L), targets.resolve(getChapter).map(Chapter::mangaId))
            repository.removeChaptersWithIds(listOf(inserted.first().id))
            assertEquals(listOf(12L), targets.resolve(getChapter).map(Chapter::mangaId))
        } finally {
            driver.close()
        }
    }
}
