package dev.errnolink.tsuzuki.polish

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import dev.errnolink.tsuzuki.preference.TsuzukiPreferences
import dev.errnolink.tsuzuki.ui.browse.SourceIconTag
import eu.kanade.tachiyomi.ui.home.HomeScreen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** The sources of Blend stand on the page's edge, each name under the middle of its icon. */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    application = RenderApplication::class,
    shadows = [ShadowDisplayContext::class, ShadowPathIterator::class],
    instrumentedPackages = ["androidx.graphics.path"],
)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
class BlendSourcesTest {
    private val app get() = RuntimeEnvironment.getApplication() as RenderApplication
    private val preferences get() = Injekt.get<TsuzukiPreferences>()

    private var current: Window? = null

    /** Also after a failure: a window left open breaks the next test of the process. */
    private fun close() { current?.close(); current = null }

    @After
    fun reset() {
        close()
        preferences.blendSourceList().delete()
    }

    private fun browse(look: Look): Window {
        Window.configure(look)
        return Window.home().apply {
            current = this
            settle(20)
            CoroutineScope(Dispatchers.Main).launch { HomeScreen.openTab(HomeScreen.Tab.Browse()) }
            settle(20); settleImages()
        }
    }

    private fun Window.shows(label: String) = nodes().any { node -> label in node.label() }

    /** The icons on the page, each with the control it belongs to. */
    private fun Window.icons(): List<Pair<SemanticsNode, SemanticsNode>> = nodes()
        .filter { it.config.getOrNull(SemanticsProperties.TestTag) == SourceIconTag }
        .map { icon -> icon to generateSequence(icon.parent) { it.parent }.first { it.config.getOrNull(SemanticsActions.OnClick) != null } }

    private fun Window.left(label: String) = nodes().first { node -> label in node.label() }.let { it.positionInWindow.x / density }

    private fun Window.checkIcons(columns: Int) {
        val icons = icons()
        assertTrue("there are icons", icons.isNotEmpty())
        assertEquals("one size", 1, icons.map { it.first.size }.distinct().size)
        assertEquals("the first icon is on the page's edge", 16f, icons.minOf { it.first.positionInWindow.x } / density, 1f)
        assertEquals("columns", columns, icons.map { it.first.positionInWindow.x.toInt() }.distinct().size)
        icons.forEach { (icon, control) ->
            val middle = icon.positionInWindow.x + icon.size.width / 2f
            control.children.filter { it.config.getOrNull(SemanticsProperties.Text) != null }.forEach { name ->
                assertEquals("${name.label()} is under its icon", middle, name.positionInWindow.x + name.size.width / 2f, 1.5f)
            }
            assertTrue("a finger hits it", control.size.width >= 48 * density && control.size.height >= 48 * density)
        }
    }

    /** One method, because Compose keeps the main dispatcher of the first app a test process starts. */
    @Test
    fun `sources share the page's edge, keep their layout and clear the bar`() {
        listOf(Look.Light to 4, Look.LargestText to 3).forEach { (look, columns) ->
            app.showSources(11, pinned = 2)
            val window = browse(look)
            listOf("Favourites", "Other sources").forEach { label ->
                assertTrue("$label is there", window.reveal(label))
                assertEquals("$label starts on the edge", 16f, window.left(label), 1f)
            }
            // The line over the covers, which says whose list they are, takes a finger's room above everything.
            window.scrollPage(160f)
            window.settle(12)
            window.checkIcons(columns)
            assertTrue(window.reveal("Add sources"))
            assertTrue(window.reveal("New on Harbor Comics"))
            assertEquals("so do the rows of covers", 16f, window.left("New on Harbor Comics"), 1f)
            window.scrollToEnd()
            assertTrue(window.shows("Popular on Harbor Comics"))
            val end = window.nodes().filter { node -> node.config.getOrNull(SemanticsActions.OnClick) != null && window.pictures().any { it.center in node.boundsInWindow } }
                .maxOf { it.positionInWindow.y + it.size.height }
            // The page's own title says Browse too; the tab is the lower one.
            val bar = window.nodes().filter { "Browse" in it.label() }.maxOf { it.boundsInWindow.top }
            assertTrue("the last row clears the bar: $end, $bar", end <= bar)
            close()
        }

        app.showSources(4)
        var window = browse(Look.Light)
        assertTrue(window.reveal("Add sources"))
        assertFalse("one group needs no name", window.shows("Favourites") || window.shows("Other sources"))
        assertTrue(window.tap("All sources"))
        window.checkIcons(4)
        assertTrue(window.tap("Show as list"))
        assertTrue("rows offer the pin", window.shows("Add to favourites"))
        close()

        window = browse(Look.Light)
        assertTrue(window.tap("All sources"))
        assertTrue("the choice is kept", window.shows("Show as grid") && window.shows("Add to favourites"))

        // Back from a source comes to the list, and back again to Browse, not to the Library.
        assertTrue(window.tap("Harbor Comics", opensScreen = true))
        window.settle(40)
        window.back()
        assertTrue("back to the list", window.shows("Show as grid"))
        window.back()
        assertTrue("and to Browse, not ${window.nodes().flatMap { it.label() }.take(12)}", window.shows("All sources") && !window.shows("Show as grid"))
        close()
    }

    @Suppress("DEPRECATION")
    private fun Window.back() { activity.onBackPressed(); settle(40) }
}
