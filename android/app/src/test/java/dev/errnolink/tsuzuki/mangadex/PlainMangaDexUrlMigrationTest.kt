package dev.errnolink.tsuzuki.mangadex

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import eu.kanade.tachiyomi.source.model.UpdateStrategy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import mihon.core.migration.MigrationContext
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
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
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.InjektScope
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.registry.default.DefaultRegistrar

class PlainMangaDexUrlMigrationTest {

    private lateinit var db: Database

    @BeforeEach
    fun setUp() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        Database.Schema.create(driver)
        db = Database(
            driver = driver,
            historyAdapter = History.Adapter(last_readAdapter = DateColumnAdapter),
            mangasAdapter = Mangas.Adapter(
                genreAdapter = StringListColumnAdapter,
                update_strategyAdapter = UpdateStrategyColumnAdapter,
                memoAdapter = MemoColumnAdapter,
            ),
            chaptersAdapter = Chapters.Adapter(memoAdapter = MemoColumnAdapter),
        )
        Injekt = InjektScope(DefaultRegistrar())
        Injekt.addSingleton<DatabaseHandler>(AndroidDatabaseHandler(db, driver, Dispatchers.Default, Dispatchers.IO))
    }

    @AfterEach
    fun tearDown() {
        Injekt = InjektScope(DefaultRegistrar())
    }

    private suspend fun migrate() = PlainMangaDexUrlMigration().invoke(MigrationContext(dryrun = false))

    @Test
    fun `a restored title loses its slash and keeps its place in the library`() = runTest {
        val id = manga("/manga/a/", favorite = true)

        migrate()
        migrate()

        assertEquals(mapOf(id to "/manga/a"), urls())
        assertEquals(true, db.mangasQueries.getMangaById(id).executeAsOne().favorite)
    }

    @Test
    fun `a copy that was only looked at makes room, with its chapters`() = runTest {
        val restored = manga("/manga/a/", favorite = true)
        chapter(manga("/manga/a", favorite = false), read = false)

        migrate()

        assertEquals(mapOf(restored to "/manga/a"), urls())
    }

    @Test
    fun `a copy that was added or read stays, and so does the one with the slash`() = runTest {
        val first = manga("/manga/a/", favorite = true)
        val added = manga("/manga/a", favorite = true)
        val second = manga("/manga/b/", favorite = true)
        val read = manga("/manga/b", favorite = false).also { chapter(it, read = true) }

        migrate()

        assertEquals(
            mapOf(first to "/manga/a/", added to "/manga/a", second to "/manga/b/", read to "/manga/b"),
            urls(),
        )
    }

    @Test
    fun `titles of other sources keep their slash`() = runTest {
        val id = manga("/manga/a/", favorite = true, source = 5L)

        migrate()

        assertEquals(mapOf(id to "/manga/a/"), urls())
    }

    @Test
    fun `a merged title follows the address of its part`() = runTest {
        val part = manga("/manga/a/", favorite = false)
        val merged = manga("/merged", favorite = true, source = 6969L)
        db.mergedQueries.insert(
            infoManga = true,
            getChapterUpdates = true,
            chapterSortMode = 0,
            chapterPriority = 0,
            downloadChapters = true,
            mergeId = merged,
            mergeUrl = "/merged",
            mangaId = part,
            mangaUrl = "/manga/a/",
            mangaSource = MANGADEX,
        )

        migrate()

        assertEquals("/manga/a", db.mergedQueries.selectAll().executeAsList().single().manga_url)
    }

    private fun urls() = db.mangasQueries.getAllManga().executeAsList().associate { it._id to it.url }

    private fun manga(url: String, favorite: Boolean, source: Long = MANGADEX): Long {
        db.mangasQueries.insert(
            source = source,
            url = url,
            artist = null,
            author = null,
            description = null,
            genre = emptyList(),
            title = url,
            status = 1L,
            thumbnailUrl = null,
            favorite = favorite,
            lastUpdate = 0L,
            nextUpdate = 0L,
            initialized = true,
            viewerFlags = 0L,
            chapterFlags = 0L,
            coverLastModified = 0L,
            dateAdded = 0L,
            updateStrategy = UpdateStrategy.ALWAYS_UPDATE,
            calculateInterval = 0L,
            version = 0L,
            notes = "",
            memo = JsonObject(emptyMap()),
        )
        return db.mangasQueries.getMangaByUrlAndSource(url, source).executeAsOne()._id
    }

    private fun chapter(mangaId: Long, read: Boolean) = db.chaptersQueries.insert(
        mangaId = mangaId,
        url = "/chapter/$mangaId",
        name = "Chapter",
        scanlator = null,
        read = read,
        bookmark = false,
        lastPageRead = 0L,
        chapterNumber = 1.0,
        sourceOrder = 0L,
        dateFetch = 0L,
        dateUpload = 0L,
        version = 0L,
        memo = JsonObject(emptyMap()),
    )

    private companion object {
        const val MANGADEX = 2499283573021220255L
    }
}
