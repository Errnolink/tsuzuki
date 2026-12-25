package dev.errnolink.tsuzuki.polish

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.ui.geometry.Rect
import dev.errnolink.tsuzuki.preference.TsuzukiPreferences
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import kotlin.math.abs

/** Settings > Appearance > Book edge: off at first, and on the library's covers at once in unlike styles. */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    application = RenderApplication::class,
    shadows = [ShadowDisplayContext::class, ShadowPathIterator::class],
    instrumentedPackages = ["androidx.graphics.path"],
)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
class BookEdgeTest {
    private val preferences get() = Injekt.get<TsuzukiPreferences>()

    @After
    fun reset() {
        preferences.bookEdge().delete()
    }

    /** One method, because Compose keeps the main dispatcher of the first app a test process starts. */
    @Test
    fun `the switch in settings adds the edge to covers at once`() {
        Window.configure(Look.Light)
        assertFalse("off by default", preferences.bookEdge().get())
        edgeAppears()

        val window = Window.home()
        window.settle(12)
        window.push(eu.kanade.tachiyomi.ui.setting.SettingsScreen())
        window.settle(20)
        assertTrue(window.tap("Appearance", opensScreen = true))
        assertTrue("the row is there", window.reveal("Book edge"))
        assertTrue(window.tap("Book edge"))
        assertTrue("switched on", preferences.bookEdge().get())
        window.close()
    }

    private fun edgeAppears() {
        val window = Window.home()
        window.settleImages()
        val activity = window.activity
        val cover = window.pictures().filter { it.width > 200 }.minBy { it.top * 10_000 + it.left }
        val plain = window.picture()
        preferences.bookEdge().set(true)
        window.settle(10)
        val edged = window.picture()
        preferences.bookEdge().set(false)
        window.settle(10)
        val again = window.picture()

        val fold = plain.difference(edged, cover, 0.01f, 0.08f)
        println("MEASURE book edge: fold ${"%.1f".format(fold)}, rest ${"%.1f".format(plain.difference(edged, cover, 0.3f, 0.95f))}")
        assertTrue("it shows the fold, got $fold", fold > 6.0)
        assertEquals("the rest of the cover is untouched", 0.0, plain.difference(edged, cover, 0.3f, 0.95f), 0.5)
        assertEquals("and it goes away again", 0.0, plain.difference(again, cover, 0.01f, 0.95f), 0.5)
        assertSame("no restart", activity, window.activity)
        window.close()
    }

    /** Mean change of brightness, 0 to 255, in the part of [cover] between two shares of its width. */
    private fun Bitmap.difference(other: Bitmap, cover: Rect, from: Float, to: Float): Double {
        var sum = 0L
        var count = 0
        for (y in (cover.top + cover.height * 0.3f).toInt() until (cover.top + cover.height * 0.7f).toInt() step 3) {
            for (x in (cover.left + cover.width * from).toInt() until (cover.left + cover.width * to).toInt()) {
                val a = getPixel(x, y)
                val b = other.getPixel(x, y)
                sum += (abs((a shr 16 and 255) - (b shr 16 and 255)) + abs((a shr 8 and 255) - (b shr 8 and 255)) + abs((a and 255) - (b and 255))) / 3
                count++
            }
        }
        return sum.toDouble() / count
    }

    private fun Window.picture(): Bitmap {
        val file = File.createTempFile("edge", ".png")
        save(file)
        return BitmapFactory.decodeFile(file.path).also { file.delete() }
    }
}
