package dev.errnolink.tsuzuki.polish

import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import org.junit.Test
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File

/** The reader's movements frame by frame: the page's step back, the way home, the answer of a button, the slider that grows while it is held, and the sheets. */
class RenderReaderMotionTest : RenderScenes() {
    private fun mode(mode: ReadingMode) = Injekt.get<ReaderPreferences>().defaultReadingMode().set(mode.flagValue)
    private val paged = { mode(ReadingMode.RIGHT_TO_LEFT) }

    private fun reader(strip: Boolean, menus: Boolean): Window {
        mode(if (strip) ReadingMode.WEBTOON else ReadingMode.RIGHT_TO_LEFT)
        return reader(2, 98, menus).apply { settleImages() }
    }

    /** Saves the movement that [start] begins, a picture every few frames of 16 ms. The last one is the scene itself. */
    private fun film(name: String, strip: Boolean, menus: Boolean, prepare: Window.() -> Unit = {}, start: Window.() -> Unit) =
        Scene("motion-$name-end", listOf(Look.Dark), waitForImages = false, undo = paged) {
            reader(strip, menus).apply {
                prepare()
                start()
                for (at in 1..Frames.last()) {
                    frame()
                    if (at in Frames) save(File(System.getProperty("polish.out"), "motion-$name-${"%03d".format(at * 16)}.png"))
                }
                settle(20)
            }
        }

    private fun Window.finger(action: Int, share: Float, label: String = "Page") =
        bounds(label).let { touch(action, listOf(Offset(it.left + it.width * share, it.center.y)), settles = false) }

    private fun Window.controls(shown: Boolean) = (activity as ReaderActivity).viewModel.showMenus(shown)
    private fun Window.back() = (activity as ReaderActivity).onBackPressedDispatcher.onBackPressed()

    @Test
    fun render() = render(
        listOf(false, true).flatMap { strip ->
            val kind = if (strip) "strip" else "page"
            listOf(
                film("$kind-open", strip, menus = false) { controls(true) },
                film("$kind-close", strip, menus = true) { controls(false) },
            )
        } + listOf("Chapters" to "chapters", "Settings" to "settings").flatMap { (label, name) ->
            listOf(
                film("$name-open", strip = false, menus = true) { check(tap(label, settles = false)) },
                film("$name-close", strip = false, menus = true, prepare = { check(tap(label)); settle(40) }) { back() },
            )
        } + listOf(
            film("press", strip = false, menus = true) { finger(MotionEvent.ACTION_DOWN, 0.5f, "Chapters") },
            film("drag-start", strip = false, menus = true, prepare = { finger(MotionEvent.ACTION_DOWN, 0.7f) }) { finger(MotionEvent.ACTION_MOVE, 0.55f) },
            film("drag-end", strip = false, menus = true, prepare = { finger(MotionEvent.ACTION_DOWN, 0.7f); finger(MotionEvent.ACTION_MOVE, 0.4f); settle(40); finger(MotionEvent.ACTION_MOVE, 0.4f); settleImages() }) {
                finger(MotionEvent.ACTION_UP, 0.4f)
            },
            film("slider-hold", strip = false, menus = true) { finger(MotionEvent.ACTION_DOWN, 0.5f) },
            film("slider-left", strip = false, menus = true, prepare = { finger(MotionEvent.ACTION_DOWN, 0.7f); finger(MotionEvent.ACTION_MOVE, 0.4f); settle(40) }) { finger(MotionEvent.ACTION_MOVE, 0f) },
            film("slider-right", strip = false, menus = true, prepare = { finger(MotionEvent.ACTION_DOWN, 0.3f); finger(MotionEvent.ACTION_MOVE, 0.6f); settle(40) }) { finger(MotionEvent.ACTION_MOVE, 1f) },
            film("slider-strip", strip = true, menus = true) { finger(MotionEvent.ACTION_DOWN, 0.5f) },
        ),
    )

    private companion object {
        val Frames = listOf(1, 3, 5, 7, 9, 12, 15, 18, 24)
    }
}
