package dev.errnolink.tsuzuki.polish

import android.graphics.Color
import android.provider.Settings
import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.RuntimeEnvironment
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import kotlin.math.abs

/** The page slider's handle opens into a pill while a finger is on it, measured in the drawn picture. */
class StageSliderPillTest : RenderScenes() {
    private val preferences get() = Injekt.get<ReaderPreferences>()
    private var window: Window? = null

    @After
    fun reset() {
        window?.close()
        Settings.Global.putFloat(RuntimeEnvironment.getApplication().contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        preferences.defaultReadingMode().set(ReadingMode.RIGHT_TO_LEFT.flagValue)
    }

    private fun open(mode: ReadingMode): Window {
        window?.close()
        Window.configure(Look.Dark)
        preferences.defaultReadingMode().set(mode.flagValue)
        return reader(2, 98, menus = true).apply { window = this; settleImages() }
    }

    private val Window.density get() = activity.resources.displayMetrics.density

    /** The handle's ends in dp from the slider's left end, on a line above the track, where the handle is all there is to see. */
    private fun Window.handle(): ClosedFloatingPointRange<Float> {
        val slider = bounds("Page")
        val picture = shot()
        val y = (slider.center.y - 15f * density).toInt()
        val from = (slider.left - 40f * density).toInt()
        val until = (slider.right + 40f * density).toInt()
        val line = (from until until).map { picture.getPixel(it, y) }
        picture.recycle()
        val ground = line.sortedBy { Color.red(it) + Color.green(it) + Color.blue(it) }[line.size / 4]
        fun other(pixel: Int) = abs(Color.red(pixel) - Color.red(ground)) + abs(Color.green(pixel) - Color.green(ground)) + abs(Color.blue(pixel) - Color.blue(ground)) > 36
        val seen = line.indices.filter { other(line[it]) }
        assertTrue("a handle on the slider", seen.isNotEmpty())
        return (from + seen.first() - slider.left) / density..(from + seen.last() + 1 - slider.left) / density
    }

    private val ClosedFloatingPointRange<Float>.width get() = endInclusive - start

    private fun Rect.at(share: Float) = Offset(left + width * share, center.y)

    @Test
    fun `the handle is a pill while held, stays inside at both ends, and closes again`() {
        for (mode in listOf(ReadingMode.RIGHT_TO_LEFT, ReadingMode.LEFT_TO_RIGHT)) {
            with(open(mode)) {
                val slider = bounds("Page")
                val rest = handle()
                assertTrue("$mode at rest: $rest", rest.width in 3f..6f)

                touch(MotionEvent.ACTION_DOWN, listOf(slider.center)); settle(30)
                val held = handle()
                assertTrue("$mode held still: $held", held.width in 50f..67f)

                for (end in listOf(0f, 1f)) {
                    for (i in 1..8) touch(MotionEvent.ACTION_MOVE, listOf(slider.center + (bounds("Page").at(end) - slider.center) * (i / 8f)))
                    settle(30)
                    val pill = handle()
                    val width = bounds("Page").width / density
                    assertTrue("$mode at the end $end: $pill of $width", pill.width in 50f..67f && pill.start >= -0.5f && pill.endInclusive <= width + 0.5f)
                    assertTrue("$mode reaches the end $end: $pill of $width", if (end == 0f) pill.start < 10f else pill.endInclusive > width - 10f)
                }
                touch(MotionEvent.ACTION_MOVE, listOf(slider.center))
                touch(MotionEvent.ACTION_CANCEL, listOf(slider.center)); settle(60)
                assertEquals("$mode after a cancel", rest.width, handle().width, 0.7f)
                assertEquals("$mode after a cancel, in its place", rest.start, handle().start, 0.7f)

                drag(slider.center, slider.center + Offset(60f, 0f), lift = false); settle(30)
                assertTrue("$mode dragged", handle().width in 50f..67f)
                touch(MotionEvent.ACTION_UP, listOf(slider.center + Offset(60f, 0f))); settle(60)
                assertEquals("$mode after a release", rest.width, handle().width, 0.7f)
            }
        }
    }

    @Test
    fun `with reduced motion the handle stays a bar`() {
        Settings.Global.putFloat(RuntimeEnvironment.getApplication().contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        with(open(ReadingMode.RIGHT_TO_LEFT)) {
            val slider = bounds("Page")
            touch(MotionEvent.ACTION_DOWN, listOf(slider.center)); settle(30)
            assertTrue("held: ${handle()}", handle().width in 2f..6f)
            touch(MotionEvent.ACTION_UP, listOf(slider.center)); settle(30)
        }
    }
}
