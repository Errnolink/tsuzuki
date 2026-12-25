package dev.errnolink.tsuzuki.ui.feed

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Assertions.assertEquals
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
import tachiyomi.data.updates.UpdatesRepositoryImpl
import tachiyomi.domain.manga.interactor.GetCustomMangaInfo
import tachiyomi.domain.manga.model.CustomMangaInfo
import tachiyomi.domain.manga.repository.CustomMangaRepository
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.api.get
import eu.kanade.tachiyomi.source.model.UpdateStrategy

class FeedCardLogicTest {

    private fun chapter(
        id: String,
        mangaId: Long,
        chapterId: Long?,
        number: Double,
        isLibrary: Boolean = true,
        isRead: Boolean = false,
        name: String = "Ch. ${number.toString().removeSuffix(".0")}",
        scanlator: String? = null,
    ) = FeedChapterItem(
        id = id,
        mangaId = mangaId,
        chapterId = chapterId,
        mangaTitle = "Title $mangaId",
        chapterName = name,
        chapterNumber = number,
        dateFetch = 1000L,
        coverUrl = null,
        isLibrary = isLibrary,
        isRead = isRead,
        scanlator = scanlator,
        mangaDexId = if (mangaId <= 0L) "md-$id" else null,
    )

    private fun group(
        mangaId: Long,
        chapters: List<FeedChapterItem>,
        isLibrary: Boolean = mangaId > 0L,
    ) = FeedTitleGroup(
        mangaId = mangaId,
        mangaTitle = "Title $mangaId",
        coverUrl = null,
        chapters = chapters,
        isLibrary = isLibrary,
        mangaDexId = if (mangaId <= 0L) "md-series" else null,
    )

    @Test
    fun `mark all respects the same library visibility as the selected Feed chip`() {
        val item = chapter("a", 1L, 7L, 1.0)
        for (chip in FeedChip.entries) for (login in listOf(false, true)) for (hide in listOf(false, true)) {
            val visible = FeedMerger.filter(listOf(item), chip, login, hide).isNotEmpty()
            assertEquals(visible, canMarkLibraryItems(chip, login, hide), "$chip login=$login hide=$hide")
        }
    }

    @Test
    fun `mark all marks nothing on the All chip while library items are hidden`() = runBlocking {
        if (runCatching { Injekt.get<GetCustomMangaInfo>() }.isFailure) {
            Injekt.addSingleton(GetCustomMangaInfo(object : CustomMangaRepository {
                override fun get(mangaId: Long): CustomMangaInfo? = null
                override fun set(mangaInfo: CustomMangaInfo) = Unit
            }))
        }
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            Database.Schema.create(driver)
            val db = Database(
                driver,
                Chapters.Adapter(MemoColumnAdapter),
                History.Adapter(DateColumnAdapter),
                Mangas.Adapter(StringListColumnAdapter, UpdateStrategyColumnAdapter, MemoColumnAdapter),
            )
            db.mangasQueries.insert(
                source = 1, url = "url-1", artist = null, author = null, description = null, genre = emptyList(),
                title = "Manga 1", status = 1, thumbnailUrl = null, favorite = true, lastUpdate = 0, nextUpdate = 0,
                initialized = true, viewerFlags = 0, chapterFlags = 0, coverLastModified = 0, dateAdded = 1000,
                updateStrategy = UpdateStrategy.ALWAYS_UPDATE, calculateInterval = 0, version = 0, notes = "",
                memo = JsonObject(emptyMap()),
            )
            db.chaptersQueries.insert(
                mangaId = 1, url = "ch-101", name = "Chapter 101", scanlator = null, read = false, bookmark = false,
                lastPageRead = 0, chapterNumber = 1.0, sourceOrder = 0, dateFetch = 5000, dateUpload = 6000,
                version = 0, memo = JsonObject(emptyMap()),
            )
            val libraryUnread = UpdatesRepositoryImpl(AndroidDatabaseHandler(db, driver)).awaitFeedChapterIds(0, "", false)

            assertEquals(listOf(1L), libraryUnread) // chapters.sq assigns the id: url ch-101 is the first row
            assertEquals(emptyList<Long>(), feedMarkAllIds(FeedChip.ALL, loggedIn = false, hideInLibrary = true, libraryUnread))
            assertEquals(emptyList<Long>(), feedMarkAllIds(FeedChip.MANGADEX, loggedIn = true, hideInLibrary = false, libraryUnread))
            assertEquals(listOf(1L), feedMarkAllIds(FeedChip.ALL, loggedIn = false, hideInLibrary = false, libraryUnread))
            assertEquals(listOf(1L), feedMarkAllIds(FeedChip.LIBRARY, loggedIn = false, hideInLibrary = true, libraryUnread))
            assertEquals(listOf(1L), feedMarkAllIds(FeedChip.UNREAD, loggedIn = false, hideInLibrary = true, libraryUnread))
        } finally {
            driver.close()
        }
    }

    @Test
    fun `markable chapter ids include more than five hundred rows and deduplicate merged cards`() {
        val chapters = (1L..501L).map { chapter(it.toString(), 1L, it, it.toDouble()) }
        val duplicate = chapter("duplicate", 2L, 501L, 501.0)
        val groups = listOf(
            group(1L, chapters),
            group(2L, listOf(duplicate)),
        )

        assertEquals((1L..501L).toList(), markableChapterIds(groups))
    }
}
