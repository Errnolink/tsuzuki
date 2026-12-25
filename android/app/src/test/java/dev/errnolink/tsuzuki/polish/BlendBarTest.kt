package dev.errnolink.tsuzuki.polish

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import dev.errnolink.tsuzuki.preference.BarHiding
import dev.errnolink.tsuzuki.preference.TsuzukiPreferences
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** Blend's bottom bar goes with the page: into its corner, or out of the screen. */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    application = RenderApplication::class,
    shadows = [ShadowDisplayContext::class, ShadowPathIterator::class],
    instrumentedPackages = ["androidx.graphics.path"],
)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
class BlendBarTest {
    private val preferences get() = Injekt.get<TsuzukiPreferences>()

    @After
    fun reset() {
        preferences.barHiding().delete()
    }

    private fun Window.bounds() = nodes().filter { node -> node.config.getOrNull(SemanticsActions.OnClick) != null }

    private fun Window.find(name: String) = bounds().firstOrNull { node -> node.label().any { it.startsWith(name) } }?.boundsInWindow

    /** One method, because Compose keeps the main dispatcher of the first app a test process starts. */
    @Test
    fun `the bar folds with the page, turns halfway, and can leave instead`() {
        Window.configure(Look.Light)
        val window = Window.home()
        window.settleImages()
        val screen = window.activity.window.decorView
        fun page(up: Float, lift: Boolean = true) {
            val from = Offset(screen.width / 2f, screen.height * if (up > 0) 0.75f else 0.35f)
            window.drag(from, from.copy(y = from.y - up * window.density), lift = lift, steps = 6)
            window.settle(20)
        }
        assertNotNull("words at rest", window.find("Browse"))

        page(300f)
        val corner = window.find("Library, ")!!
        assertEquals("round", corner.height, corner.width, 1f)
        assertTrue("in the left corner", corner.left < screen.width * 0.12f)
        assertTrue("search in the right one", window.find("Search")!!.right > screen.width * 0.88f)

        page(-200f)
        assertNull("whole again on the way up", window.find("Library, "))

        preferences.barHiding().set(BarHiding.SLIDE); window.settle()
        page(300f)
        assertTrue("nothing of it stays", window.bounds().none { node -> node.label().any { it == "Browse" } && node.boundsInWindow.let { it.top < screen.height && it.height > 0 } })
        page(-200f)
        assertTrue("and it comes back", window.find("Browse")!!.bottom <= screen.height)
        window.close()
    }
}
