package dev.errnolink.tsuzuki.polish

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import dev.errnolink.tsuzuki.ui.reader.ReadingSheetTag
import dev.errnolink.tsuzuki.ui.reader.stage.SheetGap
import dev.errnolink.tsuzuki.ui.reader.stage.StageTopPadding
import dev.errnolink.tsuzuki.ui.reader.stage.card
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** The reading sheet and the page above it share the screen, on every page of the sheet and on the way between them. */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    application = RenderApplication::class,
    shadows = [ShadowDisplayContext::class, ShadowPathIterator::class],
    instrumentedPackages = ["androidx.graphics.path"],
)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
class ReadingSheetRoomTest : RenderScenes() {
    private val Window.stage
        get() = (activity as ReaderActivity).composeReaderHost!!.stage!!
    private val Window.density get() = activity.resources.displayMetrics.density
    private fun SemanticsNode.whole() = Rect(positionInWindow, androidx.compose.ui.geometry.Size(size.width.toFloat(), size.height.toFloat()))
    private fun Window.sheet() = nodes().first { it.config.getOrNull(SemanticsProperties.TestTag) == ReadingSheetTag }.whole()
    private fun Window.page() = stage.card(stage.pose()).translate(stage.origin)

    @After
    fun reset() {
        Injekt.get<ReaderPreferences>().defaultReadingMode().delete()
    }

    /** One method, because Compose keeps the main dispatcher of the first app a test process starts. */
    @Test
    fun `labels keep their margin and the page fills the room the sheet leaves`() {
        val besides = listOf(1f, 1.3f, 1.5f, 2f).associateWith { scale ->
            Window.configure(Look.Light)
            RuntimeEnvironment.setFontScale(scale)
            Injekt.get<ReaderPreferences>().defaultReadingMode().set(ReadingMode.RIGHT_TO_LEFT.flagValue)
            reader(2, 98).run {
                settleImages()
                assertTrue(tap("Settings")); settle(60)
                val beside = checkDirections(scale)
                checkRoom("$scale: first page")
                listOf("Light and colour", "More options").forEach { row ->
                    val before = stage.pose()
                    val at = (activity as ReaderActivity).viewModel.state.value.currentPage
                    travel("$scale: to $row") { assertTrue(tap(row, settles = false)) }
                    checkRoom("$scale: $row")
                    travel("$scale: back from $row") { (activity as ReaderActivity).onBackPressedDispatcher.onBackPressed() }
                    checkRoom("$scale: back from $row")
                    assertEquals("the page is where it was", before.scale, stage.pose().scale, 0.002f)
                    assertEquals(at, (activity as ReaderActivity).viewModel.state.value.currentPage)
                }
                close()
                beside
            }
        }
        assertEquals("side by side at normal text, rows at twice the size", true to false, besides[1f] to besides[2f])
    }

    /** Whether the three stand side by side. */
    private fun Window.checkDirections(scale: Float): Boolean {
        val segments = listOf("Right to left", "Left to right", "Downwards").map { label ->
            val words = nodes().first { label in it.label() }
            val segment = generateSequence(words) { it.parent }.first { it.config.getOrNull(SemanticsProperties.Role) == androidx.compose.ui.semantics.Role.RadioButton }
            val (w, s) = words.whole() to segment.whole()
            val least = 12f * density - 0.5f
            assertTrue("$scale: $label $w in $s", w.left - s.left >= least && s.right - w.right >= least)
            s
        }
        assertEquals("equal widths", segments.minOf { it.width }, segments.maxOf { it.width }, 1.01f)
        assertEquals("equal heights", segments.minOf { it.height }, segments.maxOf { it.height }, 1.01f)
        val beside = segments[0].top == segments[1].top
        val cuts = segments.zipWithNext { a, b -> if (beside) b.left - a.right else b.top - a.bottom }
        cuts.forEach { assertEquals("3 dp apart", 3f * density, it, 1.01f) }
        return beside
    }

    private fun Window.checkRoom(where: String) {
        val top = stage.topEdge - StageTopPadding.value * density
        val (page, sheet) = page() to sheet()
        val above = page.top - top
        val below = sheet.top - page.bottom
        assertEquals("$where: even above and below, page $page, sheet $sheet", above, below, 2f)
        // A page as wide as its neighbours allow cannot grow into all the height.
        val widest = page.width >= activity.window.decorView.width * 0.835f
        if (widest) assertTrue("$where: $above", above >= SheetGap.value * density - 1f) else assertEquals("$where: the margin", SheetGap.value * density, above, 2f)
    }

    /** Looks at every frame on the way. */
    private fun Window.travel(where: String, start: () -> Unit) {
        start()
        repeat(50) { frame ->
            settle(1)
            assertTrue("$where, frame $frame: page ${page()}, sheet ${sheet()}", page().bottom <= sheet().top)
        }
    }
}
