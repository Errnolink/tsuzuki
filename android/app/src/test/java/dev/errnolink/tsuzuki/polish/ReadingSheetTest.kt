package dev.errnolink.tsuzuki.polish

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import dev.errnolink.tsuzuki.ui.reader.ReadingSheetTag
import eu.kanade.domain.manga.model.readingMode
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.reader.ReaderViewModel
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** The reading sheet on the real reader: what each choice stores, and that the open page follows. */
class ReadingSheetTest : RenderScenes() {
    private val preferences get() = Injekt.get<ReaderPreferences>()
    private val Window.model get() = (activity as ReaderActivity).viewModel
    private val Window.host
        get() = (activity as ReaderActivity).composeReaderHost!!
    private val Window.own get() = ReadingMode.fromPreference(model.manga!!.readingMode.toInt())
    private val shared get() = ReadingMode.fromPreference(preferences.defaultReadingMode().get())
    private fun Window.choose(label: String) { assertTrue(label, tap(label)); settle(60) }

    /** What a finger can hit, which is more than the icon that carries the name. */
    private fun SemanticsNode.touchArea() = generateSequence(this) { it.parent }.first { it.config.getOrNull(SemanticsActions.OnClick) != null }.boundsInWindow
    private fun Window.touchArea(name: String) = nodes().first { name in it.label() }.touchArea()
    private val Window.density get() = activity.resources.displayMetrics.density
    private fun Window.onlyHere(): Boolean {
        val words = nodes().first { "Only for this series" in it.label() }
        return generateSequence(words) { it.parent }.firstNotNullOf { row ->
            fun state(node: SemanticsNode): ToggleableState? = node.config.getOrNull(SemanticsProperties.ToggleableState) ?: node.children.firstNotNullOfOrNull(::state)
            state(row)
        } == ToggleableState.On
    }

    @Test
    fun `the sheet stores the five modes and the reader follows`() {
        Window.configure(Look.Light)
        preferences.defaultReadingMode().set(ReadingMode.RIGHT_TO_LEFT.flagValue)
        reader(2, 98).apply {
            settleImages()
            val page = model.state.value.currentPage
            val roomBefore = nodes().first { "The Cartographer's Apprentice" in it.label() }.boundsInWindow.width
            val tools = listOf("Previous chapter", "Next chapter", "Chapters", "Settings", "More", "Back").map { touchArea(it) }
            assertTrue("48 dp each: $tools", tools.all { it.width >= 48f * density - 1f && it.height >= 48f * density - 1f })
            choose("Settings")
            val sheet = nodes().first { it.config.getOrNull(SemanticsProperties.TestTag) == ReadingSheetTag }.boundsInWindow
            val screen = activity.window.decorView
            assertEquals("across the screen, down to its edge", listOf(0f, screen.width.toFloat(), screen.height.toFloat()), listOf(sheet.left, sheet.right, sheet.bottom))
            val roomAfter = nodes().first { "The Cartographer's Apprentice" in it.label() }.boundsInWindow.width
            assertTrue("the title takes the room: $roomBefore to $roomAfter", roomAfter >= roomBefore)

            // As it opens, a choice is for this series and nobody else.
            assertTrue("on by default", onlyHere())
            var before = host
            choose("Long strip")
            assertEquals(ReadingMode.WEBTOON, own)
            assertEquals("no other series changes", ReadingMode.RIGHT_TO_LEFT, shared)
            assertNotSame("the open page follows", before, host)
            choose("Gaps between pages")
            assertEquals(ReadingMode.CONTINUOUS_VERTICAL, own)
            val crop = preferences.cropBordersContinuousVertical().get()
            choose("Crop borders")
            assertEquals("the switch belongs to the way that is on", !crop, preferences.cropBordersContinuousVertical().get())
            assertEquals(false, preferences.cropBordersWebtoon().get())
            preferences.cropBordersContinuousVertical().set(crop)
            choose("Pages")
            assertEquals(ReadingMode.RIGHT_TO_LEFT, own)
            choose("Downwards")
            assertEquals(ReadingMode.VERTICAL, own)
            assertEquals("still nobody else", ReadingMode.RIGHT_TO_LEFT, shared)

            // Switched off on purpose, the series reads like the others and the next choice is for all.
            choose("Only for this series")
            assertEquals(ReadingMode.DEFAULT, own)
            assertEquals("switching it off changes no other series by itself", ReadingMode.RIGHT_TO_LEFT, shared)
            before = host
            choose("Left to right")
            assertEquals(ReadingMode.LEFT_TO_RIGHT, shared)
            assertEquals(ReadingMode.DEFAULT, own)
            assertNotSame("the open page follows", before, host)
            assertEquals("and stays where it was", page, model.state.value.currentPage)

            // One level down, back leads to the first page of the sheet, by the arrow and by the system.
            listOf("Light and colour" to "Grayscale", "More options" to "Rotation").forEach { (row, inside) ->
                listOf(true, false).forEach { system ->
                    choose(row)
                    assertTrue(row, nodes().any { node -> node.label().any { it == inside } })
                    if (system) {
                        (activity as ReaderActivity).onBackPressedDispatcher.onBackPressed(); settle(40)
                    } else {
                        val arrow = nodes().filter { "Back" in it.label() }.map { it.touchArea() }.maxBy { it.top }
                        assertTrue("48 dp to touch", arrow.width >= 48f * density - 1f && arrow.height >= 48f * density - 1f)
                        press(arrow.center); settle(40)
                    }
                    assertTrue("$row, back to the sheet", nodes().any { node -> node.label().any { it == "Page fit" } })
                    assertTrue(model.state.value.dialog is ReaderViewModel.Dialog.Settings)
                    assertFalse(activity.isFinishing)
                }
            }

            // Off is for one visit: the sheet opens safe again.
            assertFalse(onlyHere())
            (activity as ReaderActivity).onBackPressedDispatcher.onBackPressed(); settle(60)
            // The next one may wait already, out of sight.
            assertFalse("from the first page back closes the sheet", nodes().any { node -> node.layoutInfo.isPlaced && node.label().any { it == "Page fit" } })
            assertFalse(activity.isFinishing)
            choose("Settings")
            assertTrue(onlyHere())
            close()
        }
        preferences.defaultReadingMode().set(ReadingMode.RIGHT_TO_LEFT.flagValue)
    }
}
