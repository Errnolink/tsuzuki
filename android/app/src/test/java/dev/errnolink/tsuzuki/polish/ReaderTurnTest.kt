package dev.errnolink.tsuzuki.polish

import android.view.KeyEvent
import androidx.compose.ui.geometry.Offset
import coil3.SingletonImageLoader
import coil3.memory.MemoryCache
import dev.errnolink.tsuzuki.reader.engine.model.PageFacts
import dev.errnolink.tsuzuki.reader.engine.model.ReaderUiItem
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import eu.kanade.tachiyomi.ui.reader.viewer.pager.PagerConfig
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** Turning a tablet makes the reader again: it has to come back on its page, as close as it was, from memory. */
class ReaderTurnTest : RenderScenes() {
    private val preferences get() = Injekt.get<ReaderPreferences>()

    private val Window.model get() = (activity as ReaderActivity).viewModel
    private val Window.host
        get() = (activity as ReaderActivity).composeReaderHost!!
    private val Window.page get() = model.state.value.currentPage
    private fun Window.at(x: Float, y: Float) = Offset(activity.window.decorView.width * x, activity.window.decorView.height * y)

    /** Lists each page whose file is opened from now on. */
    private fun Window.countReads(): List<Int> {
        val reads = CopyOnWriteArrayList<Int>()
        model.state.value.viewerChapters!!.currChapter.pages!!.forEach { page ->
            page.stream?.let { open -> page.stream = { reads += page.index; open() } }
        }
        return reads
    }

    /** The pages whose file the reader has opened. A page that has only been fetched is not among them. */
    private fun Window.opened(): Set<Int> {
        val items = host.javaClass.getDeclaredField("itemsFlow").apply { isAccessible = true }.get(host) as StateFlow<*>
        return (items.value as List<*>).filterIsInstance<ReaderUiItem.Page>().filter { PageFacts.of(it.page) != null }.map { it.page.index }.toSet()
    }

    /** Fetches a page and leaves it unopened. */
    private fun Window.fetchOnly(index: Int) = runBlocking {
        val page = model.state.value.viewerChapters!!.currChapter.pages!![index]
        val fetching = launch(Dispatchers.IO) { page.chapter.pageLoader!!.loadPage(page) }
        withTimeout(10_000) { page.statusFlow.first { it == Page.State.Ready } }
        fetching.cancel()
    }

    @After
    fun reset() {
        preferences.defaultReadingMode().delete()
        preferences.pageLayout().delete()
        Window.configure(Look.Light)
    }

    private fun open(mode: ReadingMode, room: Room): Window {
        Window.configure(Look.Light, room)
        preferences.defaultReadingMode().set(mode.flagValue)
        return reader(2, 98, menus = false).apply { settleImages() }
    }

    @Test
    fun `returning to singles then stepping back leaves the chapter unread at the previous page`() {
        preferences.pageLayout().set(PagerConfig.PageLayout.AUTOMATIC)
        preferences.alwaysShowChapterTransition().set(true)
        val window = open(ReadingMode.LEFT_TO_RIGHT, Room.Phone)
        try {
            with(window) {
                val chapter = model.state.value.currentChapter!!.chapter
                val middle = model.state.value.totalPages / 2
                host.stage.onJump(middle, 0f)
                settleImages()
                val single = shot()
                host.toggleDoublePages()
                settleImages()
                host.toggleDoublePages()
                settleImages()
                val returned = shot()
                host.stage.onNeighbour(-1)
                settleImages()
                val saved = runBlocking { Injekt.get<GetChaptersByMangaId>().await(2).single { it.id == chapter.id } }
                assertFalse(saved.read)
                assertEquals(middle - 1, saved.lastPageRead.toInt())
                assertEquals(middle, page)
                assertTrue("The same page should be visible before stepping back", single.sameAs(returned))
            }
        } finally {
            window.close()
            preferences.alwaysShowChapterTransition().delete()
        }
    }

    @Test
    fun `the last page shown beside the one before it counts as read`() {
        preferences.pageLayout().set(PagerConfig.PageLayout.AUTOMATIC)
        val window = open(ReadingMode.LEFT_TO_RIGHT, Room.Phone)
        try {
            with(window) {
                val chapter = model.state.value.currentChapter!!.chapter
                val total = model.state.value.totalPages
                fun saved() = runBlocking { Injekt.get<GetChaptersByMangaId>().await(2).single { it.id == chapter.id } }
                host.stage.onJump(total - 2, 0f)
                settleImages()
                assertFalse("still on the page before the last", saved().read)
                host.toggleDoublePages()
                settleImages()
                // With an odd count the last page stands alone until the pairs move by one.
                if (total % 2 == 1) {
                    host.shiftDoublePages()
                    settleImages()
                }
                assertTrue("both last pages are on screen", saved().read)
            }
        } finally {
            window.close()
        }
    }

    @Test
    fun `a page that is on screen and fetched ahead at once is read once`() {
        preferences.pageLayout().set(PagerConfig.PageLayout.SINGLE_PAGE)
        open(ReadingMode.RIGHT_TO_LEFT, Room.Tablet).apply {
            // As on a slow phone: a page takes longer to read than the reader takes to ask for the pages around it.
            val reads = CopyOnWriteArrayList<Int>()
            model.state.value.viewerChapters!!.currChapter.pages!!.forEach { page ->
                page.stream?.let { open -> page.stream = { reads += page.index; Thread.sleep(700); open() } }
            }
            SingletonImageLoader.get(app).memoryCache!!.clear()
            turn(Look.Light, Room.TabletLandscape)
            assertTrue("$page in $reads", page in reads)
            assertEquals(reads.distinct(), reads.toList())
            close()
        }
    }

    /** One method, because Compose keeps the main dispatcher of the first app a test process starts. */
    @Test
    fun `a turned reader keeps its page, its place in a strip and its zoom, and reads nothing again`() {
        val wrong = mutableListOf<String>()
        fun check(what: String, right: Boolean) {
            println("NOTE $what: $right")
            if (!right) wrong += what
        }

        // The simulated phone has room for one page in its image cache. A tablet has at least this.
        SingletonImageLoader.setUnsafe(
            SingletonImageLoader.get(app).newBuilder()
                .memoryCache { MemoryCache.Builder().maxSizeBytes(200L * 1024 * 1024).build() }
                .build(),
        )
        preferences.pageLayout().set(PagerConfig.PageLayout.AUTOMATIC)
        open(ReadingMode.RIGHT_TO_LEFT, Room.Tablet).apply {
            host.jumpToPageIndex(12)
            settleImages()
            val reads = countReads()
            val cache = SingletonImageLoader.get(app).memoryCache!!
            val held = cache.size
            val largest = cache.keys.maxOf { cache[it]!!.image.size }
            val shown = mutableListOf<Int>()
            val watch = CoroutineScope(Dispatchers.Unconfined).launch { model.state.collect { shown += it.currentPage } }
            turn(Look.Light, Room.TabletLandscape)
            check("page 13 beside its pair, was on ${shown.distinct()}", page in 12..13 && shown.all { it in 12..13 })
            check("both pages of the pair are drawn", pictures().size >= 2)
            val pages = cache.keys.toList()
            check(
                "${pages.size} pages in ${cache.size / 1024} KB, before the turn ${held / 1024} KB, each page once",
                pages.map { it.key }.distinct().size == pages.size && cache.size <= pages.size * largest,
            )
            val first = reads.toList()
            val there = cache.keys.map { it to cache[it]!!.image }
            turn(Look.Light, Room.Tablet)
            check("page 13 alone again, was on ${shown.distinct()}", page in 12..13 && shown.all { it in 12..13 })
            watch.cancel()
            if (reads.size != reads.distinct().size) println("NOTE turns read $first, then $reads; held before ${there.map { it.first.key.takeLast(40) + it.first.extras }}, after ${cache.keys.map { it.key.takeLast(40) + it.extras }}")
            check("files read ${reads.groupingBy { it }.eachCount()}", reads.none { it in 11..13 } && reads.size == reads.distinct().size)
            close()
        }

        preferences.pageLayout().set(PagerConfig.PageLayout.SINGLE_PAGE)
        open(ReadingMode.RIGHT_TO_LEFT, Room.Tablet).apply {
            val spot = at(0.4f, 0.4f)
            press(spot); press(spot); settle(60)
            val before = zoom()
            turn(Look.Light, Room.TabletLandscape)
            check("zoom $before became ${zoom()}", before > 1.2f && abs(zoom() - before) < 0.1f * before)
            close()
        }

        open(ReadingMode.WEBTOON, Room.Tablet).apply {
            host.jumpToWebtoonPosition(6, 0.2f)
            settleImages()
            host.jumpToWebtoonPosition(6, 0.6f)
            settleImages()
            val before = host.webtoonProgressFlow.value
            // The turned strip looks one page further back than this one did. That page may be here already and is then read for the first time.
            fetchOnly(3)
            val opened = opened()
            val reads = countReads()
            for (room in listOf(Room.TabletLandscape, Room.Tablet)) {
                turn(Look.Light, room)
                val after = host.webtoonProgressFlow.value
                check(
                    "strip at ${before.pageIndex}/${before.inPageFraction} became ${after.pageIndex}/${after.inPageFraction} in $room",
                    after.pageIndex == before.pageIndex && abs(after.inPageFraction - before.inPageFraction) < 0.03f,
                )
            }
            check("files read $reads, opened before $opened", opened.containsAll((5..12).toList()) && reads.none { it in opened } && reads.size == reads.distinct().size)
            // On its stage the strip is laid out beyond the screen. A step still moves by what the reader sees.
            host.jumpToWebtoonPosition(6, 0f)
            settleImages()
            val top = host.webtoonProgressFlow.value
            host.handleKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_PAGE_DOWN))
            host.handleKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_PAGE_DOWN))
            settle(60)
            val stepped = host.webtoonProgressFlow.value
            val sheet = activity.window.decorView
            // A page is as wide as the screen and 1300 high for every 900.
            val moved = (stepped.pageIndex + stepped.inPageFraction - top.pageIndex - top.inPageFraction) * sheet.width * 1300f / 900f
            check("a step moves $moved of ${sheet.height}", moved > sheet.height * 0.8f && moved < sheet.height * 0.95f)

            // Close to the top of a page, the one before lies beyond the screen and is not the place.
            host.jumpToWebtoonPosition(9, 0.03f)
            settleImages()
            turn(Look.Light, Room.TabletLandscape)
            val near = host.webtoonProgressFlow.value
            check("strip at 9/0.03 became ${near.pageIndex}/${near.inPageFraction}", near.pageIndex == 9 && abs(near.inPageFraction - 0.03f) < 0.02f)
            close()
        }
        assertEquals(emptyList<String>(), wrong)
    }

    /** How much of its fitted size the page in the middle is drawn at. */
    private fun Window.zoom(): Float {
        val drawn = host.stage!!.slot!!.drawn()
        val root = activity.window.decorView
        val fitted = minOf(root.width / 900f, root.height / 1300f)
        return drawn.width / (900f * fitted)
    }
}
