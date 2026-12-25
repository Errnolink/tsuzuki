package dev.errnolink.tsuzuki.polish

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import cafe.adriel.voyager.core.screen.Screen
import dev.errnolink.tsuzuki.mangadex.MangaDexFeedScreen
import dev.errnolink.tsuzuki.preference.TsuzukiPreferences
import eu.kanade.domain.source.service.SourcePreferences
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
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import kotlin.math.abs

/** Browse in Blend: titles as the Library draws them, a short story only where there is one, and MangaDex's pages inside its source. */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    application = RenderApplication::class,
    shadows = [ShadowDisplayContext::class, ShadowPathIterator::class],
    instrumentedPackages = ["androidx.graphics.path"],
)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
class BlendBrowseTest : RenderScenes() {
    private val preferences get() = Injekt.get<TsuzukiPreferences>()
    private val sources get() = Injekt.get<SourcePreferences>()
    private val windows = mutableListOf<Window>()
    private val longTitle = "I Retired from Saving the World"

    @After
    fun reset() {
        windows.forEach { it.close() }
        windows.clear()
        app.installSources()
        sources.lastUsedSource().delete()
    }

    private fun Window.dp(value: Float) = value * density

    private fun Window.text(start: String): androidx.compose.ui.semantics.SemanticsNode? = nodes().firstOrNull { node -> node.label().any { it.startsWith(start) } }

    /** The words themselves, not the cover that carries the same name. */
    private fun Window.written(start: String) = nodes().first { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text.startsWith(start) } }

    /** The name under the front cover. The cover says it to a screen reader, so the name itself is silent and found by its place. */
    private fun Window.nameUnder(front: String): Rect {
        val cover = text(front)!!.boundsInWindow
        return nodes().first { it.config.isClearingSemantics && it.boundsInWindow.top >= cover.bottom && abs(it.boundsInWindow.left - cover.left) < 2f }.boundsInWindow
    }

    private fun Window.shows(label: String) = nodes().any { label in it.label() }

    private fun open(window: Window): Window = window.also { windows += it }

    /** The app opened again. The last window goes first: requests to open a tab reach only one of them. */
    private fun home(): Window {
        windows.forEach { it.close() }
        windows.clear()
        return open(Window.home()).also { it.settle(20) }
    }

    private fun browse(): Window {
        // The size of the screen and the style are set before the app opens on it.
        Window.configure(Look.Light)
        return browseIn(home())
    }

    private fun browseIn(home: Window): Window = home.also { window ->
        CoroutineScope(Dispatchers.Main).launch { HomeScreen.openTab(HomeScreen.Tab.Browse()) }
        window.settle(20)
        window.settleImages()
    }

    /** One source alone, so it is the one Browse shows. The sample sources share an id, so the listings of the last one are dropped. */
    private fun alone(source: SampleSource) {
        app.installSources(listOf(source))
        File(app.cacheDir, "listings").deleteRecursively()
        sources.pinnedSources().set(setOf(source.id.toString()))
        sources.lastUsedSource().delete()
    }

    /** Scrolls the page until a title that starts with [prefix] is on screen. */
    private fun Window.revealStart(prefix: String): Boolean {
        repeat(12) {
            if (text(prefix) != null) return true
            nodes().firstNotNullOfOrNull { node -> node.config.getOrNull(SemanticsActions.ScrollBy)?.takeIf { node.boundsInWindow.height > dp(300f) && node.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) != null } }
                ?.action?.invoke(0f, dp(600f))
            settle(12)
        }
        return text(prefix) != null
    }

    /** Scrolls the shelves sideways until a title that starts with [prefix] is on screen. */
    private fun Window.revealInRow(prefix: String): Boolean {
        repeat(12) {
            if (text(prefix) != null) return true
            nodes().filter { node -> node.config.getOrNull(SemanticsProperties.HorizontalScrollAxisRange) != null && node.boundsInWindow.height in 1f..dp(400f) }
                .forEach { it.config.getOrNull(SemanticsActions.ScrollBy)?.action?.invoke(dp(300f), 0f) }
            settle(12)
        }
        return text(prefix) != null
    }

    /** The words under the front cover's name, up to the Sources heading. */
    private fun Window.words(front: String): List<String> {
        val title = nameUnder(front)
        val next = text("Sources")!!.boundsInWindow
        return nodes().filter { node ->
            val words = node.config.getOrNull(SemanticsProperties.Text)?.firstOrNull()?.text ?: return@filter false
            abs(node.boundsInWindow.left - title.left) < 2f && node.boundsInWindow.top >= title.bottom - 1f && node.boundsInWindow.bottom <= next.top + 1f && !words.startsWith(front)
        }.flatMap { it.label() }
    }

    @Suppress("DEPRECATION")
    private fun Window.back() { activity.onBackPressed(); settle(40) }

    private fun storyGap(front: String): Pair<Float, List<String>> {
        alone(SampleSource("Quiet Press", "en", SampleTitles.lastIndex - SampleTitles.indexOfFirst { it.title == front }, app.art))
        val window = browse()
        assertTrue("$front is the front cover: ${window.nodes().flatMap { it.label() }.take(16)}", window.text(front) != null)
        val gap = (window.text("Sources")!!.boundsInWindow.top - window.nameUnder(front).bottom) / window.dp(1f)
        return gap to window.words(front)
    }

    /** One method, because Compose keeps the main dispatcher of the first app a test process starts. */
    @Test
    fun `titles match the library, a story shows only where there is one, and MangaDex pages live in the source`() {
        // The pages of MangaDex are not on Browse; they open from the source's own options.
        alone(SampleSource("MangaDex", "en", 4, app.art))
        val window = browse()
        assertFalse("no MangaDex pages on Browse", window.shows("Home") || window.shows("Follow feed") || window.shows("My lists"))
        val heading = window.text("Sources")!!.boundsInWindow
        val plus = window.nodes().first { node -> "Add sources" in node.label() && node.config.getOrNull(SemanticsActions.OnClick) != null }.boundsInWindow
        assertTrue("the plus has a finger's room: ${plus.width / window.dp(1f)} x ${plus.height / window.dp(1f)} dp", plus.width >= window.dp(48f) - 1 && plus.height >= window.dp(48f) - 1)
        assertTrue("beside the heading: $heading, $plus", plus.left >= heading.right - 1 && abs(plus.center.y - heading.center.y) < window.dp(4f))
        assertFalse("and nothing wider stands for it", window.nodes().any { node -> "Add sources" in node.label() && node.boundsInWindow.width > window.dp(60f) })
        assertTrue("the source opens its options", window.hold("MangaDex"))
        assertTrue("the pages are in the source's options", window.shows("Home") && window.shows("Follow feed") && window.shows("My lists"))
        assertTrue(window.tap("Follow feed"))
        assertEquals("and open from there", MangaDexFeedScreen::class.java, (window.navigator().lastItem as Screen)::class.java)
        window.back()
        assertTrue(window.tap("MangaDex", opensScreen = true)); window.settle(30)
        assertFalse("the source page itself has no MangaDex pages", window.shows("Home") || window.shows("My lists") || window.shows("Follow feed"))
        window.back()

        // A cover with a story shows it under the name; one without shows nothing and keeps no room.
        val (withStory, words) = storyGap("Kite Season")
        assertEquals(listOf("The line is glass, the wind is borrowed."), words)
        val (without, none) = storyGap("Snowmelt Express")
        assertTrue("no story, nothing drawn: $none", none.isEmpty())
        assertTrue("a story takes room: $withStory dp against $without dp", withStory - without >= 18f)
        assertTrue("and without a story only the page's own room: $without dp", without < 30f)

        // Titles under covers are the Library's: two lines, on the cover's edge, the same line height.
        app.installSources()
        File(app.cacheDir, "listings").deleteRecursively()
        val shelf = browse()
        assertTrue(shelf.revealStart("Popular on"))
        assertTrue("a long title comes to the shelf", shelf.revealInRow(longTitle))
        val title = shelf.written(longTitle).boundsInWindow
        val cover = shelf.pictures().first { abs(it.left - title.left) < 2f && title.top - it.bottom in 0f..shelf.dp(12f) }
        assertEquals("5 dp under the cover", 5f, (title.top - cover.bottom) / shelf.dp(1f), 1f)

        val library = home()
        assertTrue(library.revealStart(longTitle))
        assertEquals("the same line height as the Library", library.written(longTitle).size.height.toFloat(), title.height, 1f)
    }
}
