package dev.errnolink.tsuzuki.polish

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import dev.errnolink.tsuzuki.ui.reader.stage.card
import eu.kanade.tachiyomi.data.cache.ChapterCache
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.reader.ReaderViewModel
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import kotlin.math.abs

/** The reader whose page steps back, on the real reader screen and with real touches. */
class ReaderStageTest : RenderScenes() {
    private val preferences get() = Injekt.get<ReaderPreferences>()

    private val Window.model get() = (activity as ReaderActivity).viewModel
    private val Window.host
        get() = (activity as ReaderActivity).composeReaderHost!!
    private val Window.stage get() = host.stage!!
    private val Window.page get() = model.state.value.currentPage
    private val Window.chapter get() = model.state.value.currentChapter!!.chapter.chapter_number
    private fun Window.at(x: Float, y: Float) = Offset(activity.window.decorView.width * x, activity.window.decorView.height * y)

    private fun read(manga: Long) = runBlocking { Injekt.get<GetChaptersByMangaId>().await(manga).filter { it.read }.map { it.chapterNumber }.toSet() }

    private fun open(mode: ReadingMode): Window {
        preferences.defaultReadingMode().set(mode.flagValue)
        return reader(2, 98, menus = false).apply { settleImages() }
    }

    @Test
    fun hiddenCounterFollowsTwoTurns() {
        Window.configure(Look.Light)
        preferences.showPageNumber().set(true)
        val window = open(ReadingMode.RIGHT_TO_LEFT)
        try {
            with(window) {
                for (index in listOf(3, 5)) {
                    host.jumpToPageIndex(index)
                    settleImages()
                    assertFalse(model.state.value.menuVisible)
                    val expected = "${index + 1} / ${model.state.value.totalPages}"
                    assertTrue(expected, nodes().any { expected in it.label() })
                }
                val next = requireNotNull(model.state.value.viewerChapters?.nextChapter)
                val expectedStart = next.chapter.last_page_read
                (activity as ReaderActivity).lifecycleScope.launch { model.loadNextChapter() }
                settleImages()
                assertEquals(next.chapter.id, model.state.value.currentChapter?.chapter?.id)
                assertEquals(expectedStart, next.requestedPage)
            }
        } finally {
            window.close()
        }
    }

    /** One method, because Compose keeps the main dispatcher of the first app a test process starts. */
    @Test
    fun `the page steps back and returns to where it was`() {
        Window.configure(Look.Light)
        val readBefore = read(2)

        listOf(ReadingMode.RIGHT_TO_LEFT, ReadingMode.LEFT_TO_RIGHT).forEach { mode ->
            open(mode).apply {
                assertFalse("$mode opens on the page alone", stage.open)
                val before = page
                stepBack()
                assertTrue("$mode: a tap in the middle steps back", stage.open)
                assertFalse("$mode: nothing leads back from the place a chapter was opened at", leadsBack())
                val (previous, next) = bounds("Previous chapter").center.x to bounds("Next chapter").center.x
                assertEquals("$mode: next stands where the slider ends", mode == ReadingMode.RIGHT_TO_LEFT, next < previous)
                assertEquals(1f, stage.progress.value, 0.03f)
                assertEquals(before, page)
                press(at(0.5f, 0.4f)); settle(30)
                assertFalse("$mode: a tap on the page returns", stage.open)
                assertEquals(0f, stage.progress.value, 0f)
                assertEquals(before, page)

                stepBack()
                press(at(0.03f, 0.45f)); settle(40)
                val step = if (mode == ReadingMode.RIGHT_TO_LEFT) 1 else -1
                assertEquals("$mode: the card at the left", before + step, page)
                assertFalse(stage.open)

                stepBack()
                drag(at(0.3f, 0.45f), at(0.85f, 0.45f)); settle(40)
                assertEquals("$mode: the row still swipes", before + step * 2, page)
                assertTrue("a swipe keeps the stage", stage.open)
                activity.onBackPressedDispatcherCompat(); settle(30)
                assertFalse("back returns to the page first", stage.open)
                assertFalse(activity.isFinishing)

                // Past the end of the slider and back: only the page it was let go on counts.
                stepBack()
                val slider = bounds("Page")
                val rtl = mode == ReadingMode.RIGHT_TO_LEFT
                val y = slider.center.y
                val far = Offset(if (rtl) 20f else activity.window.decorView.width - 20f, y)
                val half = Offset(slider.center.x, y)
                drag(half, half + Offset(40f, 0f), lift = false, steps = 1)
                val under = shownPage()
                repeat(20) {
                    settle(1)
                    assertEquals("$mode: the page stays under the finger while the slider grows", under, shownPage())
                }
                assertTrue("a long slider: $slider to ${bounds("Page")}", bounds("Page").width > slider.width * 1.5f)
                assertTrue("the buttons make room", nodes().none { node -> node.label().any { it == "Settings" } && node.boundsInWindow.width > 1f })
                for (i in 1..8) touch(android.view.MotionEvent.ACTION_MOVE, listOf(half + (far - half) * (i / 8f)))
                assertEquals("$mode: the end is in reach", "Page 24 of 24", shownPage())
                assertEquals("nothing turns while the finger is down", before + step * 2, page)
                for (i in 1..8) touch(android.view.MotionEvent.ACTION_MOVE, listOf(far + (half - far) * (i / 8f)))
                touch(android.view.MotionEvent.ACTION_UP, listOf(half)); settle(40)
                assertTrue("landed in the middle, on $page", abs(page - 12.5f) <= 1f)
                assertEquals(98f, chapter, 0f)
                assertEquals("$mode: everything is back in its place", slider, bounds("Page"))

                // The first of several jumps is the place to come back to; a step of a page or two is none.
                val start = before + step * 2
                val place = if (abs(page - start) >= 3) start else page
                fun away() = bounds("Page").let { Offset(it.left + it.width * 0.2f, it.center.y) }
                press(away()); settle(40)
                assertTrue("$mode: the jump from $place to $page can be taken back", leadsBack())
                assertTrue("nothing but the mark on the slider says so", nodes().none { node -> node.label().any { "$place" == it } })
                // A finger beside the mark lands on it.
                val part = (place - 1) / 23f
                press(bounds("Page").let { Offset(it.left + it.width * (if (rtl) 1f - part else part) + 8f, it.center.y) }); settle(40)
                assertEquals("$mode: back where it was", place, page)
                assertFalse("and that is the end of it", leadsBack())
                press(away()); settle(40)
                assertTrue(leadsBack())
                repeat(2) { drag(at(0.3f, 0.45f), at(0.85f, 0.45f)); settle(40) }
                assertFalse("$mode: reading on needs no way back", leadsBack())
                val landed = page
                close()
                settleSaves()
                assertEquals("$mode: no chapter was marked read", readBefore, read(2))
                assertEquals("$mode: the place is saved", landed - 1L, saved(2, 98.0))
            }
        }

        open(ReadingMode.RIGHT_TO_LEFT).apply {
            stepBack()
            val density = activity.resources.displayMetrics.density
            val rest = bounds("Chapters")
            assertEquals(56f * density, rest.width, 1f)
            touch(android.view.MotionEvent.ACTION_DOWN, listOf(rest.center)); settle(12)
            assertEquals("a held button is wider", 76f * density, bounds("Chapters").width, 1.5f)
            touch(android.view.MotionEvent.ACTION_UP, listOf(rest.center)); settle(40)
            assertTrue(model.state.value.dialog is ReaderViewModel.Dialog.ChapterList)
            assertTrue("nothing under the sheet can be pressed", nodes().filter { node -> node.label().any { it == "Next chapter" } }.all { SemanticsProperties.Disabled in it.config })
            activity.onBackPressedDispatcherCompat(); settle(60)
            assertNull(model.state.value.dialog)
            assertTrue("only the sheet closes", stage.open)
            assertEquals("and the button is itself again", rest, bounds("Chapters"))
            close()
        }

        // A page that failed: Retry works on the card too, instead of closing the controls.
        preferences.defaultReadingMode().set(ReadingMode.RIGHT_TO_LEFT.flagValue)
        // Every sample chapter has the same page addresses, so what was read above would come from the cache.
        Injekt.get<ChapterCache>().clear()
        mode(SourceMode.BadPages)
        reader(6, 40).apply {
            settle(120)
            assertTrue(stage.open)
            val retry = nodes().first { node -> node.label().any { it == "Retry" } && node.boundsInWindow.width > 0f && node.boundsInWindow.center.x in 0f..activity.window.decorView.width.toFloat() }.boundsInWindow
            mode(SourceMode.Ready)
            press(retry.center); settle(60)
            assertTrue("the controls stay", stage.open)
            val middle = activity.window.decorView.width / 2f
            assertFalse("the page loads", nodes().any { node -> node.label().any { it == "Retry" } && node.boundsInWindow.let { it.left < middle && it.right > middle } })
            close()
        }

        open(ReadingMode.WEBTOON).apply {
            touchScroll()
            val before = host.webtoonProgressFlow.value
            assertNotEquals("in the middle of a page", 0f, before.inPageFraction)
            stepBack()
            assertTrue(stage.open)
            assertEquals("the strip keeps its place", before, host.webtoonProgressFlow.value)
            press(at(0.4f, 0.5f)); settle(30)
            assertFalse(stage.open)
            assertEquals("and comes back to it", before, host.webtoonProgressFlow.value)

            stepBack()
            val slider = bounds("Page")
            val card = stage.card(stage.pose())
            val laid = nodes().first { node -> node.label().any { it == "Page" } }
            assertTrue("a finger's width to take hold of: $slider, laid out ${laid.positionInWindow} ${laid.size}, progress ${stage.progress.value}, viewport ${stage.viewport}", slider.width >= 48f * density - 0.5f && slider.right <= activity.window.decorView.width)
            assertTrue("the line stands beside the strip: $card", card.right < activity.window.decorView.width - 24f)
            val end = Offset(slider.center.x, slider.bottom + 80f)
            drag(Offset(slider.center.x, slider.top + 60f), end, lift = false)
            for (i in 1..8) touch(android.view.MotionEvent.ACTION_MOVE, listOf(end + (slider.center - end) * (i / 8f)))
            touch(android.view.MotionEvent.ACTION_UP, listOf(slider.center)); settle(40)
            assertTrue("landed in the middle, on $page", abs(page - 12.5f) <= 1.5f)
            assertEquals(98f, chapter, 0f)
            val landed = page
            close()
            settleSaves()
            assertEquals("no chapter was marked read", readBefore, read(2))
            assertEquals(landed - 1L, saved(2, 98.0))
        }
        preferences.defaultReadingMode().set(ReadingMode.RIGHT_TO_LEFT.flagValue)
    }

    /** The tap waits for a second one in real time, which is not the time the animation runs in, so this waits for the rest itself. */
    private fun Window.stepBack() {
        press(at(0.5f, 0.5f))
        for (i in 1..100) { if (stage.open && stage.progress.value == 1f && !stage.progress.isRunning) break; settle(1) }
        settle(4)
    }

    private fun Window.shownPage() = nodes().first { node -> node.label().any { it == "Page" } }.config[SemanticsProperties.StateDescription]
    private fun Window.leadsBack() = nodes().first { node -> node.label().any { it == "Page" } }.config.getOrNull(SemanticsActions.CustomActions).orEmpty().any { it.label.startsWith("Return to p.") }
    private fun Window.touchScroll() { drag(at(0.5f, 0.6f), at(0.5f, 0.45f)); settle(30) }
    private fun android.app.Activity.onBackPressedDispatcherCompat() = (this as ReaderActivity).onBackPressedDispatcher.onBackPressed()
    private fun settleSaves() = repeat(20) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle(); Thread.sleep(20) }
    private fun saved(manga: Long, number: Double) =
        runBlocking { Injekt.get<GetChaptersByMangaId>().await(manga).first { it.chapterNumber == number }.lastPageRead }
}
