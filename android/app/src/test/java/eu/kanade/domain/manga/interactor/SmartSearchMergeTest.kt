package eu.kanade.domain.manga.interactor

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import eu.kanade.tachiyomi.source.model.UpdateStrategy
import exh.source.MERGED_SOURCE_ID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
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
import tachiyomi.data.manga.MangaMergeRepositoryImpl
import tachiyomi.data.manga.MangaRepositoryImpl
import tachiyomi.data.manga.MergedMangaMapper
import tachiyomi.domain.chapter.interactor.GetMergedChaptersByMangaId
import tachiyomi.domain.chapter.service.getChapterSort
import tachiyomi.domain.chapter.service.resolveMergedChapter
import tachiyomi.domain.manga.interactor.GetMergedReferencesById
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.manga.model.MergedMangaReference

class SmartSearchMergeTest {
    private val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
    private lateinit var db: Database
    private lateinit var merge: SmartSearchMerge

    @BeforeEach
    fun setUp() {
        Database.Schema.create(driver)
        db = Database(
            driver = driver,
            historyAdapter = History.Adapter(DateColumnAdapter),
            mangasAdapter = Mangas.Adapter(StringListColumnAdapter, UpdateStrategyColumnAdapter, MemoColumnAdapter),
            chaptersAdapter = Chapters.Adapter(MemoColumnAdapter),
        )
        merge = SmartSearchMerge(AndroidDatabaseHandler(db, driver, Dispatchers.Default, Dispatchers.Default))
        for (id in 1L..3L) {
            db.mangasQueries.insert(
                id, "/title/$id", null, null, null, emptyList(), "Title $id", 1, null,
                id != 3L, 0, 0, true, 0, 0, 0, 1000, UpdateStrategy.ALWAYS_UPDATE, 0, 0, "", JsonObject(emptyMap()),
            )
        }
        db.categoriesQueries.insert("Reading", 1, 0, 0)
        db.mangas_categoriesQueries.insert(1, 1)
    }

    @AfterEach
    fun close() = driver.close()

    private fun favorites() = db.mangasQueries.getFavorites().executeAsList().map { it._id }
    private fun children(id: Long) = db.mergedQueries.selectByMergeId(id, MergedMangaMapper::map)
        .executeAsList().filter { it.mangaSourceId != MERGED_SOURCE_ID }.sortedBy { it.chapterPriority }

    @Test
    fun `only one favorite survives detach and reattach reuses the sync archive`() = runBlocking {
        val parent = merge.attach(1, listOf(2))
        assertEquals(listOf(parent), favorites())
        assertEquals(parent, db.mergedQueries.activeParent(1).executeAsOneOrNull())
        val repository = MangaRepositoryImpl(AndroidDatabaseHandler(db, driver, Dispatchers.Default, Dispatchers.Default))
        check(repository.update(MangaUpdate(id = 1, favorite = true, dateAdded = 8000)))
        assertEquals(listOf(parent), favorites())
        assertEquals(1000L, db.mangasQueries.getMangaById(1).executeAsOne().date_added)
        assertEquals(listOf(1L), db.categoriesQueries.getCategoriesByMangaId(parent).executeAsList().map { it.id })
        val secondary = children(parent).last()
        assertEquals(1L, merge.detach(secondary))
        assertNull(merge.detach(secondary))
        assertEquals(listOf(1L), favorites())
        assertEquals(listOf(1L), db.categoriesQueries.getCategoriesByMangaId(1).executeAsList().map { it.id })
        assertEquals(emptyList<Long>(), children(parent).map { it.id })
        assertEquals(parent, merge.attach(1, listOf(2)))
        assertEquals(listOf(parent), favorites())
        assertEquals(listOf(1L, 2L), children(parent).map { it.mangaId })
    }

    @Test
    fun `a stale original or re-favorited child cannot fork or duplicate the group`() = runBlocking {
        val parent = merge.attach(1, listOf(2))
        driver.execute(null, "UPDATE mangas SET favorite = 1 WHERE _id IN (1, 2)", 0)
        assertEquals(parent, merge.attach(1, listOf(2, 3, 3)))
        assertEquals(listOf(parent), favorites())
        assertEquals(listOf(1L, 2L, 3L), children(parent).map { it.mangaId })
        assertNull(merge.detach(children(parent).first()))
        assertEquals(listOf(2L, 3L), children(parent).map { it.mangaId })
        assertEquals(2L, children(parent).single { it.isInfoManga }.mangaId)
        assertEquals(2L, merge.detach(children(parent).last()))
        assertEquals(listOf(2L), favorites())
    }

    @Test
    fun `next chapter uses a readable alternate and a saved unavailable id opens that copy`() = runBlocking {
        val parent = merge.attach(1, listOf(2))
        val handler = AndroidDatabaseHandler(db, driver, Dispatchers.Default, Dispatchers.Default)
        val resolver = GetMergedChaptersByMangaId(
            ChapterRepositoryImpl(handler), GetMergedReferencesById(MangaMergeRepositoryImpl(handler)),
        )
        fun chapter(source: Long, number: Double, suffix: String = "", restored: Boolean = false): Long {
            val memo = if (restored) mapOf("nekoUnavailable" to JsonPrimitive(true)) else emptyMap()
            db.chaptersQueries.insert(
                source, "/$source/$number", "Chapter $number$suffix", null, false, false, 0,
                number, 10 - number.toLong(), 0, 0, 0, JsonObject(memo),
            )
            return db.chaptersQueries.selectLastInsertedRowId().executeAsOne()
        }
        val first = chapter(1, 1.0)
        val blocked = chapter(1, 2.0, " · Unavailable")
        chapter(1, 2.5, restored = true)
        val last = chapter(1, 3.0, " · Unavailable")
        val second = chapter(2, 2.0)
        val extra = chapter(2, 2.5)
        val raw = resolver.await(parent, dedupe = false)
        assertEquals(6, raw.size)
        val manga = Manga.create().copy(source = MERGED_SOURCE_ID)
        val self = db.mergedQueries.selectByMergeId(parent, MergedMangaMapper::map).executeAsList()
            .single { it.mangaSourceId == MERGED_SOURCE_ID }
        for (mode in MergedMangaReference.CHAPTER_SORT_NONE..MergedMangaReference.CHAPTER_SORT_HIGHEST_CHAPTER_NUMBER) {
            db.mergedQueries.updateSettingsById(
                id = self.id, chapterSortMode = mode.toLong(), infoManga = null,
                getChapterUpdates = null, downloadChapters = null, chapterPriority = null,
            )
            val chapters = resolver.await(parent, applyFilter = true).sortedWith(getChapterSort(manga, sortDescending = false))
            assertEquals(listOf(first, second, extra, last), chapters.map { it.id }, "mode $mode")
            assertEquals(second, resolveMergedChapter(blocked, chapters, raw)?.id)
            assertNull(resolveMergedChapter(-100, chapters, raw))
        }
    }

    @Test
    fun `a failed reference write rolls back the entire selection`() = runBlocking {
        driver.execute(null, "CREATE TRIGGER fail_insert BEFORE INSERT ON merged WHEN new.manga_id = 3 BEGIN SELECT RAISE(ABORT, 'failure'); END", 0)
        val result = runCatching { merge.attach(1, listOf(2, 3)) }
        check(result.isFailure)
        assertEquals(listOf(1L, 2L), favorites())
        assertEquals(0, db.mergedQueries.selectAll().executeAsList().size)
        assertEquals(3, db.mangasQueries.getAll().executeAsList().size)
    }
}
