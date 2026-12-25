package dev.errnolink.tsuzuki.polish

import android.provider.Settings
import androidx.activity.ComponentActivity
import dev.errnolink.tsuzuki.ui.settings.TsuzukiSettingsLibraryScreen
import eu.kanade.tachiyomi.ui.home.HomeScreen
import eu.kanade.tachiyomi.ui.setting.SettingsScreen
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import uy.kohesive.injekt.api.get
import kotlin.math.abs

/** A page slides in and out calmly and can turn round on its way. */
class PageSlideTest : RenderScenes() {
    @Before
    fun start() {
        Window.configure(Look.Light)
    }

    @After
    fun reset() {
        Window.closeAll()
    }

    private val Window.width get() = activity.window.decorView.width.toFloat()

    private fun library() = tab(HomeScreen.Tab.Library()).apply { settleImages() }

    /** How far the page above the library has come, read from the way the library makes for it. */
    private fun Window.come(home: Float): Float = (home - placeOf(Neighbour).x) / (0.25f * width)

    @Test
    fun `a page takes its time and lands without a step`() {
        val window = library()
        window.navigator().push(SettingsScreen())
        val open = window.trace(60) { runCatching { placeOf(Row).x }.getOrDefault(width) }
        val moving = MotionTrace(open.values.drop(3))
        println("NOTE page open ${open.arrives(0.95f)} ${open.arrives(0.5f)}: $open")
        assertTrue("calmer than 400 ms of a curve that is there at once: $open", open.arrives(0.5f) >= 128 && open.arrives(0.95f) in 320..480)
        assertTrue("no frame jumps: $open", moving.step < 0.16f * window.width)
        window.navigator().pop()
        window.frame()
        val close = window.trace(24) { placeOf(Row).x }
        println("NOTE page close $close")
        assertTrue("it speeds up and slows down: $close", close.step < 0.16f * window.width)
    }

    @Test
    fun `a page that is left half way turns at the speed it has`() {
        val window = library()
        window.navigator().push(SettingsScreen())
        val open = window.trace(9) { runCatching { placeOf(Row).x }.getOrDefault(width) }
        val before = open.values.takeLast(2).let { it[1] - it[0] }
        assertTrue("half way: $open", open.values.last() in 0.1f * window.width..0.9f * window.width)
        window.navigator().pop()
        val back = window.trace(14) { placeOf(Row).x }
        println("NOTE page turn $open then $back")
        val steps = back.values.zipWithNext { a, b -> b - a }
        assertTrue("it does not stop dead: $before, $steps", steps.zipWithNext { a, b -> abs(b - a) }.max() < 0.05f * window.width)
        assertTrue("it leaves: $back", back.values.last() > 0.8f * window.width)
    }

    @Test
    fun `a page asked for again on its way out turns where it is`() {
        val window = library()
        val home = window.placeOf(Neighbour).x
        window.navigator().push(TsuzukiSettingsLibraryScreen)
        window.settle(30)
        window.navigator().pop()
        val out = window.trace(8) { come(home) }
        assertTrue("on its way: $out", out.values.last() in 0.1f..0.9f)
        window.navigator().push(TsuzukiSettingsLibraryScreen)
        val again = window.trace(12) { come(home) }
        println("NOTE page again $out then $again")
        assertTrue("no jump: $out then $again", again.step < 0.16f)
        assertTrue("it does not stand still on the way: $again", again.values.windowed(3).none { it.max() - it.min() < 0.002f })
        assertTrue("it comes back: $again", again.values.last() > 0.6f)
        window.settle(20)
        assertEquals(2, window.navigator().items.size)
    }

    @Test
    fun `back while a page slides out goes one page further and not out of the app`() {
        val window = library()
        window.navigator().push(SettingsScreen())
        window.settle(30)
        window.navigator().push(TsuzukiSettingsLibraryScreen)
        window.settle(30)
        val back = (window.activity as ComponentActivity).onBackPressedDispatcher
        back.onBackPressed()
        repeat(6) { window.frame() }
        back.onBackPressed()
        window.settle(30)
        assertFalse("the app stays open", window.activity.isFinishing)
        assertEquals(listOf(HomeScreen), window.navigator().items.toList())
    }

    @Test
    fun `without animations a page does not slide`() {
        Settings.Global.putFloat(app.contentResolver, Settings.Global.TRANSITION_ANIMATION_SCALE, 0f)
        try {
            val window = library()
            window.navigator().push(SettingsScreen())
            repeat(2) { window.frame() }
            val open = window.trace(20) { placeOf(Row).x }
            assertTrue("$open", open.step < 0.05f * window.width)
        } finally {
            Settings.Global.putFloat(app.contentResolver, Settings.Global.TRANSITION_ANIMATION_SCALE, 1f)
        }
    }

    private companion object {
        const val Neighbour = "Wavelength"
        const val Row = "Appearance"
    }
}
