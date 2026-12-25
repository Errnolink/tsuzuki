package dev.errnolink.tsuzuki.reader.engine.viewer

import android.content.Context
import android.view.KeyEvent
import dev.errnolink.tsuzuki.reader.TestPageFixtures
import dev.errnolink.tsuzuki.reader.engine.domain.BuildWebtoonItemsUseCase
import dev.errnolink.tsuzuki.reader.engine.domain.CheckTallPageUseCase
import dev.errnolink.tsuzuki.reader.engine.domain.CheckWidePageUseCase
import dev.errnolink.tsuzuki.reader.engine.loader.MemoryCacheWarmManager
import dev.errnolink.tsuzuki.reader.engine.loader.PageLoader
import dev.errnolink.tsuzuki.reader.engine.loader.ReaderPreloadControllerImpl
import dev.errnolink.tsuzuki.reader.engine.model.ReaderChapter
import dev.errnolink.tsuzuki.reader.engine.model.ReaderPage
import dev.errnolink.tsuzuki.reader.engine.model.ReaderPageSplit
import dev.errnolink.tsuzuki.reader.engine.model.ReaderUiItem
import dev.errnolink.tsuzuki.reader.engine.model.ViewerChapters
import dev.errnolink.tsuzuki.reader.engine.viewer.pager.ReaderPagerController
import dev.errnolink.tsuzuki.ui.reader.readerChromeState
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.ReaderViewModel
import io.mockk.every
import io.mockk.mockk
import java.io.ByteArrayInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter

@OptIn(ExperimentalCoroutinesApi::class)
class ReaderGroupARegressionTest {

    @Test
    fun `readerChromeState delivers initialLoadError while menu is hidden`() = runTest {
        val initial = ReaderViewModel.State(menuVisible = false, initialLoadError = null)
        val errored = initial.copy(initialLoadError = "Cloudflare challenge required")
        val cleared = errored.copy(initialLoadError = null)

        val emitted = listOf(initial, errored, cleared).asFlow().readerChromeState().toList()
        assertEquals(listOf(null, "Cloudflare challenge required", null), emitted.map { it.initialLoadError })
    }

    @Test
    fun `key interception yields when menu, dialog, MenuLayerOverlay, or error is open`() {
        assertTrue(
            ReaderKeyNavigation.shouldInterceptNavigationKey(
                menuVisible = false,
                dialogOpen = false,
                overlayOpen = false,
                ehUtilsVisible = false,
                initialErrorVisible = false,
            ),
        )
        assertFalse(
            ReaderKeyNavigation.shouldInterceptNavigationKey(
                menuVisible = true,
                dialogOpen = false,
                overlayOpen = false,
            ),
        )
        assertFalse(
            ReaderKeyNavigation.shouldInterceptNavigationKey(
                menuVisible = false,
                dialogOpen = true,
                overlayOpen = false,
            ),
        )
        assertFalse(
            ReaderKeyNavigation.shouldInterceptNavigationKey(
                menuVisible = false,
                dialogOpen = false,
                overlayOpen = true,
            ),
        )
        assertFalse(
            ReaderKeyNavigation.shouldInterceptNavigationKey(
                menuVisible = false,
                dialogOpen = false,
                overlayOpen = false,
                initialErrorVisible = true,
            ),
        )
    }

    @Test
    fun `key repeat fires on ACTION_DOWN repeats for page turns and once for chapter shortcuts`() {
        assertTrue(ReaderKeyNavigation.shouldTriggerAction(KeyEvent.ACTION_DOWN, repeatCount = 0, allowRepeat = true))
        assertTrue(ReaderKeyNavigation.shouldTriggerAction(KeyEvent.ACTION_DOWN, repeatCount = 3, allowRepeat = true))
        assertFalse(ReaderKeyNavigation.shouldTriggerAction(KeyEvent.ACTION_UP, repeatCount = 0, allowRepeat = true))

        assertTrue(ReaderKeyNavigation.shouldTriggerAction(KeyEvent.ACTION_DOWN, repeatCount = 0, allowRepeat = false))
        assertFalse(ReaderKeyNavigation.shouldTriggerAction(KeyEvent.ACTION_DOWN, repeatCount = 1, allowRepeat = false))
    }

    @Test
    fun `mouse wheel scroll down moves forward and positive webtoon delta`() {
        assertTrue(ReaderKeyNavigation.isMouseWheelForward(vscroll = -1f))
        assertFalse(ReaderKeyNavigation.isMouseWheelForward(vscroll = 1f))
        assertTrue(ReaderKeyNavigation.webtoonScrollDelta(vscroll = -1f, viewportHeightPx = 1200) > 0f)
        assertTrue(ReaderKeyNavigation.webtoonScrollDelta(vscroll = 1f, viewportHeightPx = 1200) < 0f)
    }

    @Test
    fun `BuildWebtoonItemsUseCase uses precomputedSplits without reading streams when screenHeight is 0 and unsplits when disabled`() {
        val chapter = ReaderChapter(Chapter.create().copy(id = 10L, name = "Ch 10"))
        var streamOpened = false
        val page = ReaderPage(0, "p0", "img0").apply {
            this.chapter = chapter
            status = Page.State.Ready
            stream = {
                streamOpened = true
                ByteArrayInputStream(TestPageFixtures.generateTallStrip())
            }
            precomputedSplits = listOf(
                ReaderPageSplit(this, topOffset = 0, splitHeight = 4000),
                ReaderPageSplit(this, topOffset = 4000, splitHeight = 4000),
            )
        }
        chapter.state = ReaderChapter.State.Loaded(listOf(page))

        val useCase = BuildWebtoonItemsUseCase()
        val splitResult = useCase(
            chapters = ViewerChapters(currChapter = chapter, prevChapter = null, nextChapter = null),
            forceTransition = false,
            screenHeight = 0,
            allowSplits = true,
        )
        assertFalse(streamOpened, "Main-thread item build must not open page streams when screenHeight = 0")
        assertEquals(2, splitResult.items.count { it is ReaderUiItem.SplitPage })

        val unsplitResult = useCase(
            chapters = ViewerChapters(currChapter = chapter, prevChapter = null, nextChapter = null),
            forceTransition = false,
            screenHeight = 0,
            allowSplits = false,
        )
        assertEquals(0, unsplitResult.items.count { it is ReaderUiItem.SplitPage })
        assertEquals(1, unsplitResult.items.count { it is ReaderUiItem.Page })
    }

    @Test
    fun `online tall strip triggers off-main onPageSplit callback after download completes`() {
        val testDispatcher = StandardTestDispatcher()
        Dispatchers.setMain(testDispatcher)
        val testScope = TestScope(testDispatcher)
        try {
            val chapter = ReaderChapter(Chapter.create().copy(id = 11L, name = "Tall Online"))
            val stripBytes = TestPageFixtures.generateTallStrip()
            val page = ReaderPage(0, "p0", "https://example.invalid/tall.png").apply {
                this.chapter = chapter
                status = Page.State.Queue
            }
            chapter.pageLoader = object : PageLoader() {
                override suspend fun getPages(): List<ReaderPage> = listOf(page)
                override suspend fun loadPage(page: ReaderPage) {
                    page.stream = { ByteArrayInputStream(stripBytes) }
                    page.status = Page.State.Ready
                }
            }
            chapter.state = ReaderChapter.State.Loaded(listOf(page))

            val computedSplits = CheckTallPageUseCase().computeSplits(
                page = page,
                outWidth = TestPageFixtures.TALL_STRIP_WIDTH,
                outHeight = TestPageFixtures.TALL_STRIP_HEIGHT,
                screenHeight = 2400,
                maxTextureSize = 4096,
            )!!
            val checkTall = mockk<CheckTallPageUseCase>()
            every { checkTall.invoke(page, any(), any(), any()) } returns computedSplits

            val splitCallbacks = mutableListOf<List<ReaderPageSplit>>()
            val controller = ReaderPreloadControllerImpl(
                context = mockk<Context>(relaxed = true),
                scope = testScope,
                memoryCacheWarmManager = mockk<MemoryCacheWarmManager>(relaxed = true),
                checkTallPage = checkTall,
                onPageSplit = { _, splits -> splitCallbacks += splits },
                isSplitTallPagesEnabled = { true },
                getScreenHeight = { 2400 },
                ioDispatcher = testDispatcher,
            )

            controller.onPositionChanged(
                currentIndex = 0,
                items = listOf(ReaderUiItem.Page(page)),
                preloadAmount = 2,
                isRtl = false,
                isWebtoon = true,
            )
            testScope.advanceUntilIdle()
            controller.release()

            assertEquals(1, splitCallbacks.size)
            assertEquals(8, splitCallbacks.first().size)
            assertEquals(computedSplits, page.precomputedSplits)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `wide page detection drives single-page split and double-page spread isolation`() {
        val chapter = ReaderChapter(Chapter.create().copy(id = 12L, name = "Wide Spread"))
        val p0 = ReaderPage(0, "p0", "img0").apply { this.chapter = chapter; status = Page.State.Ready }
        val p1 = ReaderPage(1, "p1", "img1").apply { this.chapter = chapter; status = Page.State.Ready }
        val p2 = ReaderPage(2, "p2", "img2").apply { this.chapter = chapter; status = Page.State.Ready }
        chapter.state = ReaderChapter.State.Loaded(listOf(p0, p1, p2))

        val checker = CheckWidePageUseCase()
        assertTrue(checker(p1, TestPageFixtures.WIDE_SPREAD_WIDTH, TestPageFixtures.WIDE_SPREAD_HEIGHT))
        assertTrue(p1.fullPage == true)
        assertTrue(p1.longPage == true)

        val pagerController = ReaderPagerController()
        val chapters = ViewerChapters(currChapter = chapter, prevChapter = null, nextChapter = null)

        val splitItems = pagerController.buildItems(
            chapters = chapters,
            forceTransition = false,
            doublePages = false,
            splitPages = true,
            shiftDoublePage = false,
            isRtl = false,
        )
        val p1Items = splitItems.filterIsInstance<ReaderUiItem.Page>().filter { it.page.index == 1 }
        assertEquals(2, p1Items.size, "Wide page should split into two half-page items when splitPages = true")
        assertEquals(listOf(true, false), p1Items.map { it.page.firstHalf })

        val doubleItems = pagerController.buildItems(
            chapters = chapters,
            forceTransition = false,
            doublePages = true,
            splitPages = false,
            shiftDoublePage = false,
            isRtl = false,
        )
        val p1Double = doubleItems.filterIsInstance<ReaderUiItem.Page>().single { it.page.index == 1 }
        assertEquals(null, p1Double.extraPage, "Wide page must be isolated on its own spread in double-page mode")
    }
}
