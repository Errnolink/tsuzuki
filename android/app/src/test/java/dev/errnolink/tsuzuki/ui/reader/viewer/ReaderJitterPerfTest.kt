package dev.errnolink.tsuzuki.ui.reader.viewer

import dev.errnolink.tsuzuki.reader.TestPageFixtures
import dev.errnolink.tsuzuki.reader.engine.domain.CheckTallPageUseCase
import dev.errnolink.tsuzuki.reader.engine.loader.MemoryCacheWarmManager
import dev.errnolink.tsuzuki.reader.engine.loader.PageLoader
import dev.errnolink.tsuzuki.reader.engine.loader.ReaderPreloadControllerImpl
import dev.errnolink.tsuzuki.reader.engine.model.ReaderChapter
import dev.errnolink.tsuzuki.reader.engine.model.ReaderPage
import dev.errnolink.tsuzuki.reader.engine.model.ReaderPageSplit
import dev.errnolink.tsuzuki.reader.engine.model.ReaderUiItem
import eu.kanade.tachiyomi.source.model.Page
import io.mockk.every
import io.mockk.mockk
import java.io.ByteArrayInputStream
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter

@OptIn(ExperimentalCoroutinesApi::class)
class ReaderJitterPerfTest {

    private fun makeChapter(id: Long): ReaderChapter =
        ReaderChapter(Chapter.create().copy(id = id, url = "/ch/$id", name = "Ch $id"))

    @Test
    fun `webtoon chapter range and item keys are ready before scrolling`() {
        val ch1 = makeChapter(10L)
        val ch2 = makeChapter(20L)
        val pages: List<ReaderUiItem> =
            (0 until 100).map { i ->
                val ch = if (i < 10) ch1 else ch2
                ReaderUiItem.Page(ReaderPage(i, "u$i", "i$i").apply { chapter = ch })
            }
        val entries = pages.toWebtoonListEntries()
        val range = computeActiveChapterRange(pages, 20L)
        assertEquals(10..99, range)
        assertEquals(100, entries.size)
        assertEquals(pages[42].key("webtoon"), entries[42].key)

        assertSame(entries[42].key, entries[42].key, "The key is made once, not for each scroll frame")
        assertEquals(null, computeActiveChapterRange(pages, 99L))
    }

    @Test
    fun `tall 1200x30000 strip caps initial split warm to 3 slices instead of all slices`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val ch = makeChapter(77L)
        val stripPage =
            ReaderPage(0, "u0", "i0").apply {
                chapter = ch
                status = Page.State.Ready
                stream = { ByteArrayInputStream(byteArrayOf(1, 2, 3)) }
            }
        ch.state = ReaderChapter.State.Loaded(listOf(stripPage))

        // Compute realistic 1,200 x 30,000 px splits for a 2,400 px tall phone screen (7 slices of ~4,285 px)
        val realSplits =
            CheckTallPageUseCase().computeSplits(
                page = stripPage,
                outWidth = TestPageFixtures.TALL_STRIP_WIDTH,
                outHeight = TestPageFixtures.TALL_STRIP_HEIGHT,
                screenHeight = 2_400,
                maxTextureSize = 8_192,
            )
        assertNotNull(realSplits)
        assertTrue(realSplits!!.size >= 6, "30,000px strip should produce >= 6 slices, got ${realSplits.size}")
        assertEquals(
            TestPageFixtures.TALL_STRIP_WIDTH.toFloat() / TestPageFixtures.TALL_STRIP_HEIGHT.toFloat(),
            stripPage.aspectRatio,
            0.0001f,
            "computeSplits must populate page.aspectRatio",
        )

        val checkTall = mockk<CheckTallPageUseCase>()
        every { checkTall.invoke(stripPage, 2_400) } returns realSplits

        val warmedKeys = CopyOnWriteArrayList<String>()
        val warmManager = mockk<MemoryCacheWarmManager>(relaxed = true)
        every {
            warmManager.warmMemoryCache(
                key = any(),
                data = any(),
                crossfade = any(),
                onSuccess = any(),
                onError = any(),
                transformations = any(),
            )
        } answers {
            warmedKeys.add(firstArg())
        }

        val controller =
            ReaderPreloadControllerImpl(
                context = mockk(relaxed = true),
                scope = scope,
                memoryCacheWarmManager = warmManager,
                checkTallPage = checkTall,
                getScreenHeight = { 2_400 },
                isSplitTallPagesEnabled = { true },
                ioDispatcher = dispatcher,
            )

        controller.onPositionChanged(
            currentIndex = 0,
            items = listOf(ReaderUiItem.Page(stripPage)),
            preloadAmount = 4,
            isWebtoon = true,
            isRtl = false,
        )
        scope.advanceUntilIdle()

        assertEquals(
            ReaderPreloadControllerImpl.INITIAL_SPLIT_WARM_COUNT,
            warmedKeys.size,
            "Initial split warm must be capped at ${ReaderPreloadControllerImpl.INITIAL_SPLIT_WARM_COUNT} slices instead of all ${realSplits.size}",
        )
        controller.release()
    }
}
