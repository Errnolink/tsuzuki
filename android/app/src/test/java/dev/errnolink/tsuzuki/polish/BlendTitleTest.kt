package dev.errnolink.tsuzuki.polish

import android.content.Context
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.getOrNull
import dev.errnolink.tsuzuki.preference.DetailsHeader
import dev.errnolink.tsuzuki.preference.TsuzukiPreferences
import dev.errnolink.tsuzuki.ui.details.ContinueFoldMemory
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** The title page of Blend: where things stand, and Continue with its actions in one joined row that folds. */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    application = RenderApplication::class,
    shadows = [ShadowDisplayContext::class, ShadowPathIterator::class],
    instrumentedPackages = ["androidx.graphics.path"],
)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
class BlendTitleTest {
    private val preferences get() = Injekt.get<TsuzukiPreferences>()
    private val spoken = "Continue, Chapter 98, page 10"

    @Before
    fun unfold() = ContinueFoldMemory.set(false)

    private val windows = mutableListOf<Window>()

    @After
    fun reset() {
        // A window left open by a failed test would draw into the next one.
        windows.forEach { it.close() }
        ContinueFoldMemory.set(false)
        preferences.detailsHeader().delete()
    }

    private fun Window.node(start: String): SemanticsNode = nodes().first { node -> node.label().any { it.startsWith(start) } }

    private fun Window.continueButton() = nodes().first { node ->
        node.label().any { it.startsWith("Continue") } && node.config.getOrNull(SemanticsActions.OnClick) != null
    }

    private fun Window.dp(value: Float) = value * activity.resources.displayMetrics.density

    private fun onLine(node: SemanticsNode, line: Rect) =
        node.boundsInWindow.top >= line.top - 20f && node.boundsInWindow.bottom <= line.bottom + 20f &&
            generateSequence(node) { it.parent }.none { it.config.isClearingSemantics }

    /** The names of the controls that stand on the line of [line]. */
    private fun Window.actions(line: Rect): List<String> =
        nodes().filter { node -> node.config.getOrNull(SemanticsActions.OnClick) != null && onLine(node, line) }.flatMap { it.label() }

    private fun Window.named(name: String, line: Rect): SemanticsNode? = nodes().firstOrNull { name in it.label() && onLine(it, line) }

    private fun title(): Window = Window.home().also { window ->
        windows += window
        window.settle(12)
        window.push(MangaScreen(2))
        window.settleImages()
    }

    private fun fold(window: Window) {
        val open = window.continueButton().boundsInWindow
        window.drag(open.center, open.center.copy(x = open.left - open.width / 2))
        window.settle(40)
    }

    /** One method, because Compose keeps the main dispatcher of the first app a test process starts. */
    @Test
    fun `Continue and its actions are one row that folds, reveals the rest, and remembers it`() {
        Window.configure(Look.Light)
        val window = title()

        val cover = window.node("Cover").boundsInWindow
        val title = window.node("The Cartographer's Apprentice").boundsInWindow
        assertTrue("the words stand beside the cover", title.left >= cover.right && title.top < cover.bottom)
        assertTrue("related titles come after the chapters", window.nodes().none { node -> node.label().any { it == "Related titles" } })

        val open = window.continueButton().boundsInWindow
        val dp = window.activity.resources.displayMetrics.density
        assertEquals("48 dp for a finger", 48 * dp, open.height, 1f)
        assertEquals(spoken, window.continueButton().label().first { it.startsWith("Continue") })
        val beside = listOf("Library", "Tracking", "Merge").mapNotNull { window.named(it, open)?.boundsInWindow }
        assertEquals("three actions stand beside it", 3, beside.size)
        (listOf(open) + beside).zipWithNext { one, next -> assertEquals("one cut apart", 3 * dp, next.left - one.right, 1f) }
        beside.forEach {
            assertEquals("one width", beside.first().width, it.width, 0.01f)
            assertEquals("as high as Continue", open.height, it.height, 0.01f)
        }
        assertTrue("Continue is the wide one", open.width > beside.first().width * 2)
        val shown = window.actions(open).sorted()
        assertTrue("what found no place is not on the line: $shown", "Notes" !in shown && "Covers" !in shown)
        window.tap("More title actions"); window.settle()
        assertTrue(
            "notes are in the menu of title actions",
            window.nodes().any { node -> "Notes" in node.label() && generateSequence(node) { it.parent }.any { it.config.getOrNull(SemanticsActions.OnClick) != null } && !onLine(node, open) },
        )
        (window.activity as androidx.activity.ComponentActivity).onBackPressedDispatcher.onBackPressed(); window.settle(30)

        // A swipe to the left folds it and brings in the rest.
        fold(window)
        val folded = window.continueButton().boundsInWindow
        assertEquals("the line keeps its place", open.top, folded.top, 1f)
        assertEquals("notes came in", (shown + "Notes").sorted(), window.actions(folded).sorted())
        val all = listOf("Library", "Tracking", "Merge", "Notes").map { window.named(it, folded)!!.boundsInWindow }
        all.forEach { assertEquals("as wide as Continue", folded.width, it.width, 0.01f) }
        assertEquals("the same words, for a reader", spoken, window.continueButton().label().first { it.startsWith("Continue") })
        assertEquals("Make Continue wider", window.continueButton().config.getOrNull(SemanticsActions.OnLongClick)?.label)
        assertTrue(
            "a reader can unfold it without a gesture",
            window.continueButton().config.getOrNull(SemanticsActions.CustomActions).orEmpty().any { it.label == "Make Continue wider" },
        )

        // A swipe to the right unfolds it.
        val small = window.continueButton().boundsInWindow
        window.drag(small.center, small.center.copy(x = small.right + open.width)); window.settle(40)
        assertEquals("and a swipe back", open.width, window.continueButton().boundsInWindow.width, 2f)

        // Without a swipe: a long press, announced to a reader.
        val hold = window.continueButton().config.getOrNull(SemanticsActions.OnLongClick)
        assertEquals("Make Continue smaller", hold?.label)
        hold?.action?.invoke(); window.settle(40)
        assertEquals("the same without a swipe", folded.width, window.continueButton().boundsInWindow.width, 1f)
        assertEquals(
            "the choice is kept on disk",
            true,
            RuntimeEnvironment.getApplication().getSharedPreferences("tsuzuki_continue_fold", Context.MODE_PRIVATE).getBoolean("folded", false),
        )

        // The folded button reads, up to its edge.
        val started = shadowOf(RuntimeEnvironment.getApplication())
        while (started.nextStartedActivity != null) Unit
        window.continueButton().boundsInWindow.let { window.press(Offset(it.right - window.dp(5f), it.center.y)) }; window.settle(40)
        assertEquals("a tap reads the chapter", "eu.kanade.tachiyomi.ui.reader.ReaderActivity", started.nextStartedActivity?.component?.className)
        window.close(); windows -= window

        // The choice is remembered the next time the app opens.
        val again = title()
        val kept = again.continueButton().boundsInWindow
        assertEquals("folded after a restart", folded.width, kept.width, 1f)
        again.drag(kept.center, kept.center.copy(x = kept.right + window.dp(200f))); again.settle(40)
        assertTrue("and it opens again", again.continueButton().boundsInWindow.width > window.dp(150f))
        again.close(); windows -= again

        preferences.detailsHeader().set(DetailsHeader.CENTERED)
        val large = title()
        assertTrue("the setting still gives the large cover", large.node("Cover").boundsInWindow.width > cover.width * 1.3f)
    }
}
