package dev.errnolink.tsuzuki.ui.feed

import android.content.Context
import android.widget.Toast
import eu.kanade.presentation.manga.components.ChapterDownloadAction
import eu.kanade.tachiyomi.data.download.DownloadJob
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.DownloaderFixture
import eu.kanade.tachiyomi.data.download.TestPreference
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.util.system.toast
import exh.source.MERGED_SOURCE_ID
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.verify
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.addSingleton

/** The downloads of the title that is open in the Feed. */
class FeedDownloadsTest : DownloaderFixture() {
    private val job = SupervisorJob()
    private var toasts = 0
    private val merged = manga(1).copy(id = 99, ogTitle = "Merged", source = MERGED_SOURCE_ID)

    @BeforeEach
    fun setUpFeed() {
        Injekt.addSingleton(cache)
        mockkStatic("eu.kanade.tachiyomi.util.system.ToastExtensionsKt")
        every { any<Context>().toast(any<String>(), any(), any()) } answers {
            toasts++
            mockk<Toast>()
        }
    }

    private fun item(chapterId: Long?, url: String) = FeedChapterItem(
        id = "$chapterId", mangaId = 99, chapterId = chapterId, mangaTitle = "Merged", chapterName = "", chapterNumber = 1.0,
        dateFetch = 0, coverUrl = null, isLibrary = true, isRead = false, sourceId = MERGED_SOURCE_ID, chapterUrl = url,
    )

    private fun DownloadManager.feed(manga: Manga, chapters: List<Chapter>) =
        FeedDownloads(manga, chapters, null, this, mockk(relaxed = true), CoroutineScope(job))

    /** Does [action] and waits for what it launched. */
    private fun FeedDownloads.finish(action: FeedDownloads.() -> Unit) {
        action()
        runBlocking { job.children.toList().joinAll() }
    }

    @Test
    fun `download on a failed chapter keeps the reader's pause`() {
        failing += "10"
        val manager = manager()
        runBlocking { manager.downloadChapters(manga(1), listOf(chapter(10)), autoStart = false) }
        manager.downloaderStart()
        wait("it failed") { !manager.isRunning && manager.queueState.value.single().status == Download.State.ERROR }
        manager.pauseDownloadsByReader()

        manager.feed(manga(1), listOf(chapter(10))).finish { act(chapter(10), ChapterDownloadAction.START) }

        assertTrue(pausedByReader.get())
        verify(exactly = 0) { DownloadJob.start(any(), any()) }
        assertEquals(Download.State.QUEUE, manager.queueState.value.single().status)
        assertEquals(1, toasts)
    }

    @Test
    fun `chapters of a merged title are found, also when two sources share an address`() {
        val twin = chapter(20).copy(url = "10")
        val repository = mockk<ChapterRepository> {
            coEvery { getChapterByMangaId(99, any()) } returns emptyList()
            coEvery { getMergedChapterByMangaId(99, any()) } returns listOf(chapter(10), chapter(11), twin, twin)
        }
        val items = listOf(item(11, "11"), item(20, "10"))
        val chapters = runBlocking { repository.feedChapters(merged, items) }
        assertEquals(listOf(11L, 20L), chapters.map { it.id })
        assertEquals(listOf(11L, 20L), items.map { manager().feed(merged, chapters).chapter(it)?.id })
    }

    @Test
    fun `chapters of a merged title download, show their state and are deleted under their own source`() {
        every { cache.changes } returns MutableStateFlow(Unit)
        every { cache.getDownloadedChapterIds(any(), "Manga 2", 2) } answers {
            firstArg<List<Chapter>>().map { it.id }.filter { it == 21L }.toSet()
        }
        val preferences = Injekt.getInstance<DownloadPreferences>(DownloadPreferences::class.java)
        every { preferences.removeBookmarkedChapters() } returns TestPreference(true)
        val manager = manager()
        val feed = manager.feed(merged, listOf(chapter(10), chapter(20), chapter(21)))

        feed.finish { act(chapter(20), ChapterDownloadAction.START) }
        assertEquals(listOf(20L to 2L), manager.queueState.value.map { it.chapter.id to it.source.id })

        feed.finish { act(chapter(10), ChapterDownloadAction.START) }
        val available = runBlocking { feed.availability.first() }
        assertTrue(available.queued.keys.containsAll(listOf(10L, 20L)))
        assertEquals(setOf(21L), available.saved)

        val sourceManager = Injekt.getInstance<SourceManager>(SourceManager::class.java)
        every { sourceManager.getOrStub(any()) } answers { sources.first { it.id == firstArg<Long>() } }
        every { sourceManager.getOrStub(MERGED_SOURCE_ID) } returns mockk(relaxed = true)
        every { provider.findChapterDirs(any(), any(), any()) } returns (null to emptyList())
        feed.finish { act(chapter(21), ChapterDownloadAction.DELETE) }
        coVerify(timeout = 5_000) { cache.removeChapters(listOf(chapter(21)), match { it.id == 2L }) }
        verify { provider.findChapterDirs(listOf(chapter(21)), match { it.id == 2L }, sources[1]) }
    }
}
