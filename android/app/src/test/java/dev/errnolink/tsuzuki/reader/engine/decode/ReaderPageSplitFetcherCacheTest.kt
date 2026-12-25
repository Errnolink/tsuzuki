package dev.errnolink.tsuzuki.reader.engine.decode

import android.app.Application
import android.content.Context
import coil3.request.Options
import dev.errnolink.tsuzuki.reader.TestPageFixtures
import dev.errnolink.tsuzuki.reader.engine.model.ReaderChapter
import dev.errnolink.tsuzuki.reader.engine.model.ReaderPage
import dev.errnolink.tsuzuki.reader.engine.model.ReaderPageSplit
import eu.kanade.tachiyomi.source.model.Page
import java.io.ByteArrayInputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import tachiyomi.domain.chapter.model.Chapter

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class ReaderPageSplitFetcherCacheTest {

    @Test
    fun clearCacheEvictsRawBytesAndFallbackBitmapsToZero() = runBlocking {
        ReaderPageSplitFetcher.clearCache()
        assertEquals(0, ReaderPageSplitFetcher.rawBytesCacheSize())
        assertEquals(0, ReaderPageSplitFetcher.fallbackBitmapCacheSize())

        val context: Context = RuntimeEnvironment.getApplication()
        val pngBytes = TestPageFixtures.generatePng(width = 400, height = 1600)
        val chapter = ReaderChapter(Chapter.create().copy(id = 77L, url = "/ch/77", name = "Ch 77"))
        val page = ReaderPage(index = 0, url = "u0", imageUrl = "i0").apply {
            this.chapter = chapter
            status = Page.State.Ready
            stream = { ByteArrayInputStream(pngBytes) }
        }
        val split = ReaderPageSplit(
            page = page,
            topOffset = 0,
            splitHeight = 800,
        )

        val fetcher = ReaderPageSplitFetcher(split, Options(context))
        runCatching { fetcher.fetch() }

        assertTrue(
            "Fetching a split page must populate rawBytesCache before cleanup",
            ReaderPageSplitFetcher.rawBytesCacheSize() >= pngBytes.size,
        )

        ReaderPageSplitFetcher.clearCache()
        assertEquals(0, ReaderPageSplitFetcher.rawBytesCacheSize())
        assertEquals(0, ReaderPageSplitFetcher.fallbackBitmapCacheSize())
    }
}
