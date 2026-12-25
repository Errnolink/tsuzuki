package dev.errnolink.tsuzuki.polish

import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import dev.errnolink.tsuzuki.designsystem.DesignGalleryActivity
import dev.errnolink.tsuzuki.designsystem.DetentSheet
import dev.errnolink.tsuzuki.designsystem.LocalWindowWidthClass
import dev.errnolink.tsuzuki.designsystem.SheetKind
import dev.errnolink.tsuzuki.designsystem.TsuzukiText
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.designsystem.WindowWidthClass
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test

/** The panel at the side of a tablet comes and goes calmly and turns half way. */
class PanelMotionTest : RenderScenes() {
    private val shown = mutableStateOf(false)

    @After
    fun reset() {
        Window.closeAll()
        Window.configure(Look.Light)
    }

    private fun Window.left() = runCatching { placeOf(Title).x }.getOrDefault(activity.window.decorView.width.toFloat())

    @Test
    fun `it comes and goes calmly and turns where it is`() {
        Window.configure(Look.Light, Room.Tablet)
        val window = Window.open(DesignGalleryActivity::class.java, Intent())
        (window.activity as ComponentActivity).setContent {
            TsuzukiTheme(dark = false) {
                CompositionLocalProvider(LocalWindowWidthClass provides WindowWidthClass.Medium) {
                    DetentSheet(shown.value, Title, { shown.value = false }, kind = SheetKind.LiveSettings) { TsuzukiText("Line") }
                }
            }
        }
        window.settle(10)
        window.inDialog = true
        shown.value = true
        val open = window.trace(40) { left() }
        println("NOTE panel open ${open.arrives(0.98f)}: $open")
        assertTrue("$open", open.arrives(0.98f) in 240..400)
        shown.value = false
        val out = window.trace(11) { left() }
        shown.value = true
        val again = window.trace(40) { left() }
        println("NOTE panel out $out again $again")
        assertTrue("on its way after 11 frames: $out", out.values.last() > out.values.first() + 10 * window.density)
        assertTrue("it comes back from there: $again", again.values.max() < out.values.last() + 60 * window.density)
        assertTrue("and stays", again.values.last() == open.values.last())
        shown.value = false
        val close = window.trace(30) { left() }
        println("NOTE panel close $close")
        assertTrue("it leaves calmly: $close", close.arrives(0.5f) >= 160 && !shown.value)
    }

    private companion object {
        const val Title = "A panel"
    }
}
