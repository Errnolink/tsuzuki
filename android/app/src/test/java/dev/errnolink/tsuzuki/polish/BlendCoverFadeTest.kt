package dev.errnolink.tsuzuki.polish

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import dev.errnolink.tsuzuki.preference.TsuzukiPreferences
import dev.errnolink.tsuzuki.ui.shell.ShellTopControls
import eu.kanade.tachiyomi.ui.home.HomeScreen
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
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

/** The header of Blend is dark over covers and the page's own where there are none. */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    application = RenderApplication::class,
    shadows = [ShadowDisplayContext::class, ShadowPathIterator::class],
    instrumentedPackages = ["androidx.graphics.path"],
)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
class BlendCoverFadeTest {
    private val preferences get() = Injekt.get<TsuzukiPreferences>()
    private var current: Window? = null

    private fun close() { current?.close(); current = null }

    @After
    fun reset() {
        close()
    }

    private fun home(look: Look, browse: Boolean): Window {
        close()
        Window.configure(look)
        return Window.home().apply {
            current = this
            settle(20)
            if (browse) CoroutineScope(Dispatchers.Main).launch { HomeScreen.openTab(HomeScreen.Tab.Browse()) }
            settle(20); settleImages()
        }
    }

    /** How far the header takes its ground for covers after every [step] dp, once the page has begun to move. */
    private fun Window.shares(steps: Int, step: Float): List<Float> {
        scrollPage(30f)
        return List(steps) {
            scrollPage(step)
            ShellTopControls.declarations.values.mapNotNull { it.coverGround }.single().share
        }
    }

    /** One method, because Compose keeps the main dispatcher of the first app a test process starts. */
    @Test
    fun `the header follows the covers under it and lets the gaps between them pass`() {
        listOf(Look.Light, Look.LargestText).forEach { look ->
            val library = home(look, browse = false).shares(steps = 40, step = 15f)
            assertTrue("two rows and their names pass without a flicker: $look $library", library.all { it > 0.99f })
        }

        app().showSources(11, pinned = 2)
        // Past the line over the covers, which says whose list they are and has no cover behind it.
        val browse = home(Look.Light, browse = true).apply { scrollPage(48f) }.shares(steps = 36, step = 15f)
        assertEquals("over the stack: $browse", 1f, browse.first(), 0.01f)
        assertEquals("over the sources: $browse", 0f, browse.last(), 0.01f)
        assertTrue("never at rest half-way, where the title is grey on grey: $browse", browse.all { it < 0.01f || it > 0.99f })
        assertTrue("and one way between them: $browse", browse.zipWithNext().all { (before, after) -> after <= before + 0.01f })

        assertTrue("dark stays as it was", home(Look.Dark, browse = true).shares(steps = 6, step = 90f).all { it == 1f })
    }

    private fun ground() = ShellTopControls.declarations.values.single { it.coverGround != null }

    /** How solid the header's ground is, how dark, and how much of the scrolled page is to be seen. */
    private data class Header(val solid: Float, val dark: Float, val seen: Float)

    private fun Window.pick(from: String, to: String, page: Int, back: Boolean = false): List<Header> {
        assertTrue("$from opens", tapStart(from))
        assertTrue("$to is there", nodes().last { node -> node.label().any { it == to || it.startsWith("$to, ") } }.let { node ->
            generateSequence(node) { it.parent }.first { it.config.getOrNull(SemanticsActions.OnClick) != null }.config[SemanticsActions.OnClick].action!!.invoke()
        })
        val width = activity.window.decorView.width
        return List(34) {
            frame()
            val at = nodes().first { it.config.getOrNull(SemanticsProperties.HorizontalScrollAxisRange) != null && it.boundsInWindow.height > 400 * density }
                .config[SemanticsProperties.HorizontalScrollAxisRange].value() / width
            val top = ground()
            Header(top.scrolledUnderFraction!!(), top.coverGround!!.share, abs(page - at).coerceIn(0f, 1f).let { if (back) 1f - it else it })
        }
    }

    @Test
    fun `the title has a ground for as long as covers are behind it, and changes it once`() {
        val library = home(Look.Light, browse = false)
        library.scrollPage(200f)
        listOf(Triple("Plan to read", 1, "near"), Triple("Finished", 2, "far")).forEach { (name, page, what) ->
            val going = library.pick("Reading", name, page)
            assertTrue("$what: $going", going.all { it.seen < 0.2f || it.solid > 0.99f })
            assertTrue("$what, from dark to the page: $going", going.first().dark == 1f && going.zipWithNext().all { (a, b) -> b.dark <= a.dark })
            assertTrue("$what, no grey left behind: $going", going.all { it.seen > 0.01f || it.solid * it.dark < 0.35f } && going.last().solid == 0f)
            library.settle(12)
            val coming = library.pick(name, "Reading", 0, back = true)
            assertTrue("$what, back: $coming", coming.all { it.seen < 0.2f || it.solid > 0.99f })
            val grounds = coming.filter { it.solid > 0f }
            assertTrue("$what, back, from the page to dark: $coming", grounds.first().dark == 0f && grounds.last().dark == 1f && grounds.zipWithNext().all { (a, b) -> b.dark >= a.dark })
            library.settle(12)
        }
        close()

        fullFeed()
        fullHistory()
        val feed = home(Look.Light, browse = false)
        CoroutineScope(Dispatchers.Main).launch { HomeScreen.openTab(HomeScreen.Tab.Updates) }
        feed.settle(30); feed.settleImages()
        feed.scrollPage(110f)
        assertEquals("Feed over covers", 1f, ground().coverGround!!.share, 0.01f)
        CoroutineScope(Dispatchers.Main).launch { HomeScreen.openTab(HomeScreen.Tab.History) }
        feed.settle(30); feed.settleImages()
        feed.scrollPage(110f)
        assertEquals("History over covers", 1f, ground().coverGround!!.share, 0.01f)
        assertTrue(feed.tap("Today"))
        feed.scrollPage(110f)
        assertEquals("History over its calendar", 0f, ground().coverGround!!.share, 0.01f)
    }

    private fun app() = RuntimeEnvironment.getApplication() as RenderApplication
}
