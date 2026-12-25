package dev.errnolink.tsuzuki.polish

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.geometry.Offset
import eu.kanade.tachiyomi.ui.home.HomeScreen
import eu.kanade.tachiyomi.ui.setting.SettingsScreen
import kotlin.math.abs
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Once Back has brought a page to its place it stays there: the closed page does not show again in any later frame. */
class ReturnFrameTest : RenderScenes() {
    @Before
    fun start() {
        lendPhoneParts()
        Window.configure(Look.Light)
    }

    @After
    fun reset() {
        Window.closeAll()
        takePhonePartsBack()
    }

    private fun grid(shot: Bitmap): IntArray {
        val out = ArrayList<Int>()
        for (y in 8 until shot.height step 16) for (x in 8 until shot.width step 16) out += shot.getPixel(x, y)
        return out.toIntArray()
    }

    /** In percent of the picture. */
    private fun apart(a: IntArray, b: IntArray): Int = a.indices.count {
        maxOf(abs(Color.red(a[it]) - Color.red(b[it])), abs(Color.green(a[it]) - Color.green(b[it])), abs(Color.blue(a[it]) - Color.blue(b[it]))) > 24
    } * 100 / a.size

    /** How far every frame after [back] is from the page it ends on. */
    private fun staysThere(window: Window, back: CoverEye.() -> Unit) {
        val eye = CoverEye(window)
        val frames = mutableListOf<IntArray>()
        eye.each = { frames += grid(it) }
        eye.back()
        eye.frames(70)
        val ways = frames.map { apart(it, frames.last()) }
        assertTrue("another page was there before: $ways", ways.first() >= 3)
        val home = ways.indexOfFirst { it < 1 }
        assertTrue("the closed page shows again: $ways", ways.drop(home).all { it < 1 })
    }

    private fun page(): Window = settings("Library").apply { settle(40) }

    @Test
    fun `from a page of the settings to their list`() = staysThere(page()) { backDone() }

    @Test
    fun `with the back gesture`() = staysThere(page()) {
        backStart(Offset(4f, 800f))
        repeat(8) { backMove(Offset(4f + it * 50f, 800f)) }
        backDone()
    }

    @Test
    fun `without motion`() = staysThere(page().also { CoverEye(it).pace(0f) }) { backDone() }

    @Test
    fun `from a found setting to the results`() = staysThere(
        settings().apply {
            check(tap("Search"))
            settle(40)
            type("backup")
            check(tap("Create backup"))
            settle(60)
        },
    ) { backDone() }

    @Test
    fun `from the settings to the Library`() = staysThere(tab(HomeScreen.Tab.Library()).apply { push(SettingsScreen()); settle(40) }) { backDone() }
}
