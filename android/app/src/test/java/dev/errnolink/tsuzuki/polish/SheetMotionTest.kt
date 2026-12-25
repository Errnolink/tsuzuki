package dev.errnolink.tsuzuki.polish

import android.content.Intent
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import dev.errnolink.tsuzuki.designsystem.DesignGalleryActivity
import dev.errnolink.tsuzuki.designsystem.DetentSheet
import dev.errnolink.tsuzuki.designsystem.SheetKind
import dev.errnolink.tsuzuki.designsystem.TsuzukiText
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** A sheet comes and goes calmly, and whatever stops it half way takes over from where it is. */
class SheetMotionTest : RenderScenes() {
    private val shown = mutableStateOf(false)

    @After
    fun reset() = Window.closeAll()

    private fun page(room: Room = Room.Phone, reduced: Boolean = false): Window {
        Window.configure(Look.Light, room)
        return Window.open(DesignGalleryActivity::class.java, Intent()).apply {
            (activity as ComponentActivity).setContent {
                TsuzukiTheme(dark = false, reducedMotion = reduced) {
                    DetentSheet(shown.value, Title, { shown.value = false }, kind = if (room == Room.Phone) SheetKind.Picker else SheetKind.LiveSettings) {
                        repeat(9) { TsuzukiText("Line $it") }
                    }
                }
            }
            settle(10)
            shown.value = true
            inDialog = true
        }
    }

    private fun Window.top() = runCatching { placeOf(Title).y }.getOrDefault(activity.window.decorView.height.toFloat())

    @Test
    fun `it rises and leaves calmly`() {
        val window = page()
        val open = window.trace(75) { top() }
        window.settle(40)
        assertEquals("it rests where it stops", window.top(), open.values.last(), 1f)
        println("NOTE sheet open ${open.arrives(0.5f)} ${open.arrives(0.95f)}: $open")
        check(window.tap("Close $Title", settles = false))
        val close = window.trace(40) { top() }
        println("NOTE sheet close ${close.arrives(0.5f)} ${close.arrives(0.95f)}: $close")
        assertTrue("calmer up than before: $open", open.arrives(0.95f) >= 352)
        assertTrue("and down: $close", close.arrives(0.5f) >= 128)
        assertEquals("it only rises", open.values.sortedDescending(), open.values)
        assertEquals("it only sinks", close.values.sorted(), close.values)
        assertTrue("gone", !shown.value)
    }

    @Test
    fun `closed half way up it turns at the speed it has`() {
        val window = page()
        val open = window.trace(14) { top() }
        val before = open.values.takeLast(2).let { it[1] - it[0] }
        check(window.tap("Close $Title", settles = false))
        val close = window.trace(8) { top() }
        println("NOTE sheet turn $open then $close")
        val steps = listOf(before) + close.values.zipWithNext { a, b -> b - a }
        assertTrue("on its way: $open", before < -4 * window.density)
        assertTrue("no jolt: $steps", steps.zipWithNext { a, b -> abs(b - a) }.max() < 24 * window.density)
    }

    @Test
    fun `asked for again on its way out it comes back from there`() {
        val window = page()
        window.settle(30)
        shown.value = false
        val out = window.trace(10) { top() }
        shown.value = true
        val again = window.trace(40) { top() }
        println("NOTE sheet again $out then $again")
        assertTrue("on its way: $out", out.values.last() > out.values.first() + 40 * window.density)
        assertTrue("there in every frame: $out", out.values.max() == out.values.last())
        assertTrue("no jump down: $again", again.values.max() < out.values.last() + 100 * window.density)
        assertEquals("up again", out.values.first(), again.values.last(), 2f)
    }

    @Test
    fun `a finger catches it on its way out`() {
        val window = page()
        window.settle(30)
        val rest = window.top()
        check(window.tap("Close $Title", settles = false))
        repeat(9) { window.frame() }
        val at = Offset(window.activity.window.decorView.width / 2f, window.top() + 6 * window.density)
        assertTrue("on its way", window.top() > rest + 20 * window.density)
        fun step(action: Int, dy: Float) { window.touch(action, listOf(at.copy(y = at.y + dy * window.density)), settles = false); window.frame() }
        step(MotionEvent.ACTION_DOWN, 0f)
        for (i in 1..8) step(MotionEvent.ACTION_MOVE, -10f * i)
        val held = window.trace(6) { top() }
        assertTrue("it stands under the finger: $held", held.step < 1f)
        repeat(6) { step(MotionEvent.ACTION_MOVE, -80f) }
        step(MotionEvent.ACTION_UP, -80f)
        window.settle(30)
        assertTrue("still open", shown.value)
        assertEquals("back at its place", rest, window.top(), 2f)
    }

    @Test
    fun `without animations it does not move`() {
        val window = page(reduced = true)
        // Its height is known after its first frames.
        repeat(8) { window.frame() }
        val open = window.trace(20) { top() }
        assertTrue("$open", open.step < 1f)
    }

    private companion object {
        const val Title = "A sheet"
    }
}
