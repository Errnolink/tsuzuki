package dev.errnolink.tsuzuki.polish

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import dev.errnolink.tsuzuki.preference.TsuzukiPreferences
import org.junit.Assert.assertFalse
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

/** Blend's library changes category from its large name, by a swipe of the covers, and from the held tab. */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    application = RenderApplication::class,
    shadows = [ShadowDisplayContext::class, ShadowPathIterator::class],
    instrumentedPackages = ["androidx.graphics.path"],
)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
class BlendLibraryTest {
    private val preferences get() = Injekt.get<TsuzukiPreferences>()

    private fun Window.control(name: String) = nodes().filter { node -> node.label().any { it.startsWith(name) } }
        .firstNotNullOfOrNull { node -> generateSequence(node) { it.parent }.firstOrNull { it.config.getOrNull(SemanticsActions.OnClick) != null } }

    /** The large name is the heading of the page; the names beside it are not. */
    private fun Window.shows(category: String) = nodes().any { node -> node.config.getOrNull(SemanticsProperties.Heading) != null && category in node.label() }

    @Test
    fun `categories change from the name, the covers and the held tab`() {
        Window.configure(Look.Light)
        val window = Window.home()
        window.settleImages()
        val screen = window.activity.window.decorView
        assertTrue("opens on the first", window.shows("Reading"))
        assertNull("the others wait", window.control("Finished"))
        assertNotNull("filter stands beside the name", window.control("Filter"))

        assertTrue(window.tapStart("Reading"))
        assertNotNull("the others are out", window.control("Finished"))
        assertTrue("48 dp to touch", window.control("Finished")!!.boundsInWindow.height >= 47.5f * window.density)
        window.activity.runOnUiThread { @Suppress("DEPRECATION") window.activity.onBackPressed() }
        window.settle(20)
        assertNull("back puts them away", window.control("Finished"))
        assertTrue("and stays here", window.shows("Reading"))

        window.tapStart("Reading")
        assertTrue(window.tap("Finished"))
        window.settle(20)
        assertTrue("a tapped name is the title", window.shows("Finished"))
        assertNull("and the rest are away", window.control("Reading"))

        val from = Offset(screen.width * 0.25f, screen.height * 0.5f)
        window.drag(from, from.copy(x = screen.width * 0.9f), steps = 6)
        window.settle(30)
        assertTrue("a swipe goes back one", window.shows("Plan to read"))

        window.holdLibrary(rows = 1.5f, lift = true)
        assertTrue("the second row above the tab", window.shows("Finished"))

        // An ordinary tap on another tab and back, by touch, still works next to the hold.
        window.press(window.control("Browse")!!.boundsInWindow.center); window.settle(30)
        assertFalse(window.shows("Finished"))
        window.holdLibrary(rows = 1.5f, lift = true)
        assertTrue("the hold also leads back to the library", window.shows("Reading"))
        window.press(window.control("Browse")!!.boundsInWindow.center); window.settle(30)
        window.press(window.control("Library")!!.boundsInWindow.center); window.settle(30)
        assertTrue("a tap only changes the tab", window.shows("Reading"))
        window.close()
    }
}
