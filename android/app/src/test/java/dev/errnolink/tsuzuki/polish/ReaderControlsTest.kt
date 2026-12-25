package dev.errnolink.tsuzuki.polish

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.view.KeyEvent
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import dev.errnolink.tsuzuki.reader.engine.model.ChapterTransitionUiModel
import dev.errnolink.tsuzuki.ui.reader.ReaderSlider
import dev.errnolink.tsuzuki.ui.reader.ReadingSheetTag
import dev.errnolink.tsuzuki.ui.reader.viewer.LocalTapNavigationClaim
import dev.errnolink.tsuzuki.ui.reader.viewer.ReaderTransitionPage
import dev.errnolink.tsuzuki.ui.reader.viewer.TapNavigationClaim
import eu.kanade.presentation.theme.TachiyomiTheme
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import java.io.File
import kotlin.math.abs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** Keys, colours and errors of the reader on the real screen. */
class ReaderControlsTest : RenderScenes() {
    private val preferences get() = Injekt.get<ReaderPreferences>()
    private val Window.model get() = (activity as ReaderActivity).viewModel

    @After
    fun reset() {
        preferences.defaultReadingMode().delete()
        preferences.invertedColors().delete()
        mode(SourceMode.Ready)
        Window.configure(Look.Light)
    }

    /** What Android does with a key: the activity first, and a direction nobody used moves the focus. */
    private fun Window.key(code: Int) {
        val root = activity.window.decorView
        val window = View::class.java.getMethod("getViewRootImpl").invoke(root)
        window.javaClass.getDeclaredMethod("ensureTouchModeLocally", Boolean::class.java).apply { isAccessible = true }.invoke(window, false)
        settle(2)
        if (!activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))) {
            val direction = when (code) {
                KeyEvent.KEYCODE_TAB -> View.FOCUS_FORWARD
                KeyEvent.KEYCODE_DPAD_LEFT -> View.FOCUS_LEFT
                KeyEvent.KEYCODE_DPAD_RIGHT -> View.FOCUS_RIGHT
                KeyEvent.KEYCODE_DPAD_UP -> View.FOCUS_UP
                KeyEvent.KEYCODE_DPAD_DOWN -> View.FOCUS_DOWN
                else -> 0
            }
            if (direction != 0) {
                val from = root.findFocus()
                if (from == null) root.restoreDefaultFocus() else from.focusSearch(direction)?.takeIf { it !== from }?.requestFocus(direction)
            }
        }
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        settle(8)
    }

    private fun Window.picture(): Bitmap {
        val file = File.createTempFile("reader", ".png")
        save(file)
        return BitmapFactory.decodeFile(file.path).also { file.delete() }
    }

    private fun Window.focused() = nodes().filter { it.config.getOrNull(SemanticsProperties.Focused) == true }

    private fun read(look: Look = Look.Light): Window {
        Window.configure(look)
        preferences.defaultReadingMode().set(ReadingMode.RIGHT_TO_LEFT.flagValue)
        return reader(2, 98, menus = false).apply { settleImages() }
    }

    /** One method, because Compose keeps the main dispatcher of the first app a test process starts. */
    @Test
    fun `keys, inverted colours, retry and a chapter that does not open`() {
        invertedOnceInTheDark()
        keysLeaveThePagesAlone()
        sliderFollowsKeys()
        retryIsNotAPageTurn()
        aChapterThatDoesNotOpenStaysInTheReader()
        theCounterFollowsThePages()
        aSlowChapterShowsItsName()
    }

    private fun invertedOnceInTheDark() {
        val plain = read(Look.Dark).run { picture().also { close() } }
        preferences.invertedColors().set(true)
        val inverted = read(Look.Dark).run { picture().also { close() } }
        preferences.invertedColors().set(false)
        var light = 0
        var wrong = 0
        // The middle of the window belongs to the page. White paper has to become black, not white again.
        for (y in plain.height / 4 until plain.height * 3 / 4 step 7) for (x in plain.width / 8 until plain.width * 7 / 8 step 7) {
            val before = plain.getPixel(x, y) and 0xFF
            val after = inverted.getPixel(x, y) and 0xFF
            if (before > 200) light++
            if (abs(255 - before - after) > 12) wrong++
        }
        assertTrue("The page has light parts", light > 100)
        assertEquals("Pixels that are not the opposite", 0, wrong)
    }

    private fun keysLeaveThePagesAlone() = read().run {
        val page = model.state.value.currentPage
        model.showMenus(true)
        settle(30)
        check(tap("Settings"))
        settle(40)
        val sheet = nodes().first { it.config.getOrNull(SemanticsProperties.TestTag) == ReadingSheetTag }.boundsInWindow
        var inSheet = 0
        repeat(14) { step ->
            key(if (step % 3 == 2) KeyEvent.KEYCODE_DPAD_DOWN else KeyEvent.KEYCODE_TAB)
            assertTrue("Key $step gave the focus to a page behind the sheet", !(activity as ReaderActivity).binding.readerContainer.hasFocus())
            if (focused().any { sheet.contains(it.boundsInWindow.center) }) inSheet++
        }
        assertTrue("The keys walk through the sheet: $inSheet of 14", inSheet >= 8)
        listOf(KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_N).forEach { key(it) }
        assertEquals("No key turned the page behind the sheet", page, model.state.value.currentPage)
        assertEquals(98f, model.state.value.currentChapter!!.chapter.chapter_number, 0f)
        close()
    }

    private fun sliderFollowsKeys() {
        val value = mutableIntStateOf(5)
        val focus = FocusRequester()
        val window = Window.open(ComponentActivity::class.java, android.content.Intent())
        (window.activity as ComponentActivity).setContent {
            TachiyomiTheme {
                ReaderSlider(
                    value = value.intValue, valueRange = 1..10, onCommit = { value.intValue = it }, label = "Page",
                    modifier = Modifier.focusRequester(focus),
                )
            }
        }
        window.settle(10)
        window.activity.runOnUiThread { focus.requestFocus() }
        window.settle(4)
        window.key(KeyEvent.KEYCODE_DPAD_RIGHT)
        window.key(KeyEvent.KEYCODE_DPAD_RIGHT)
        window.key(KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals(6, value.intValue)
        window.close()
    }

    private fun retryIsNotAPageTurn() {
        val claim = TapNavigationClaim()
        var retries = 0
        val window = Window.open(ComponentActivity::class.java, android.content.Intent())
        (window.activity as ComponentActivity).setContent {
            TachiyomiTheme {
                CompositionLocalProvider(LocalTapNavigationClaim provides claim) {
                    ReaderTransitionPage(
                        uiModel = ChapterTransitionUiModel.Next(
                            fromChapterName = "Chapter 1",
                            toChapter = ChapterTransitionUiModel.TargetChapterInfo(
                                2L, "Chapter 2", preloadState = ChapterTransitionUiModel.PreloadState.Error("Offline"),
                            ),
                        ),
                        onRetry = { retries++ },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
        window.settle(10)
        fun claimed() = TapNavigationClaim::class.java.getDeclaredField("claimed").apply { isAccessible = true }.get(claim)
        window.press(Offset(4f, 4f))
        assertEquals("A tap beside the button belongs to the page", null, claimed())
        window.press(window.bounds("Retry").center)
        window.settle(4)
        assertEquals(1, retries)
        assertTrue("The page behind the button must not turn", claimed() != null)
        window.close()
    }

    private fun aChapterThatDoesNotOpenStaysInTheReader() {
        mode(SourceMode.Failing)
        // A chapter no other test opened, so that no page list is in the cache.
        val window = reader(6, 39, menus = false)
        window.settle(60)
        assertTrue("The reader stays open", !window.activity.isFinishing)
        listOf("Retry", "Open in WebView").forEach { label ->
            assertTrue("$label is offered: ${window.nodes().flatMap { it.label() }}", window.nodes().any { node -> node.label().any { it.equals(label, ignoreCase = true) } })
        }
        mode(SourceMode.Ready)
        check(window.tap("Retry"))
        window.settleImages()
        assertEquals("Retry opens the chapter", 24, window.model.state.value.totalPages)
        assertEquals(null, window.model.state.value.initialLoadError)
        window.close()
    }

    private fun theCounterFollowsThePages() = read().run {
        preferences.showPageNumber().set(true)
        settle(10)
        fun shown(count: Int) = nodes().any { node -> node.label().any { it.contains(Regex("\\b$count\\b.*\\b${model.state.value.totalPages}\\b")) } }
        val from = model.state.value.currentPage
        assertTrue("The counter shows page $from: ${nodes().flatMap { it.label() }}", shown(from))
        repeat(3) { step ->
            key(KeyEvent.KEYCODE_PAGE_DOWN)
            settle(30)
            assertEquals(false, model.state.value.menuVisible)
            assertTrue("The counter stopped after turn ${step + 1}", model.state.value.currentPage == from + step + 1 && shown(from + step + 1))
        }
        preferences.showPageNumber().delete()
        close()
    }

    private fun aSlowChapterShowsItsName() {
        mode(SourceMode.Loading)
        val window = reader(6, 20, menus = false)
        val labels = window.nodes().flatMap { it.label() }
        val manga = window.model.manga!!.title
        assertTrue("$manga is named while it opens: $labels", labels.any { manga in it })
        assertTrue("The chapter is named while it opens: $labels", labels.any { "20" in it })
        mode(SourceMode.Ready)
        window.close()
    }
}
