package dev.errnolink.tsuzuki.polish

import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import cafe.adriel.voyager.core.screen.Screen
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceScreen
import eu.kanade.tachiyomi.ui.home.HomeScreen
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import kotlin.math.abs

/** A node and everything under it. */
private fun SemanticsNode.family(): List<SemanticsNode> {
    val all = mutableListOf<SemanticsNode>()
    fun visit(node: SemanticsNode) {
        all += node
        node.children.forEach(::visit)
    }
    visit(this)
    return all
}

/** The first words of a control. A lone letter is the picture of a source without an icon, which is not read out. */
private fun SemanticsNode.words(): String? = family()
    .firstNotNullOfOrNull { node -> node.config.getOrNull(SemanticsProperties.Text)?.firstOrNull()?.text?.takeIf { it.length > 1 } }

/** Whether a control, or something under it, is described or said to be selected: the mark of the chosen row. */
private fun SemanticsNode.marked(): Boolean =
    family().any { node -> node.config.getOrNull(SemanticsProperties.ContentDescription)?.isNotEmpty() == true || node.config.getOrNull(SemanticsProperties.Selected) == true }

/**
 * Whose list feeds the covers on top of Browse: the page says it over them, a tap on that picks another source
 * there, and the pick stays when the app opens again or another source is opened.
 */
class BrowseCoverSourceTest : RenderScenes() {
    private val browseTab = HomeScreen.Tab.Browse()
    private val sources get() = Injekt.get<SourcePreferences>()

    /** The first favourite, the second one, and one that is no favourite. */
    private val first = "Harbor Comics"
    private val second = "Lantern Library"
    private val other = "Quiet Press"

    @Before
    fun blend() {
        Window.configure(Look.Light)
    }

    @After
    fun reset() {
        Window.closeAll()
        // A test may end on a source's screen; it must not lie over the next test's Browse.
        app.forgetScreens()
        app.installSources()
        sources.lastUsedSource().delete()
    }

    /** Browse as the app opens it. [again]: the app opened once more, every window closed and every screen forgotten, as after a start. */
    private fun browse(again: Boolean = false): Window {
        if (again) {
            Window.closeAll()
            app.forgetScreens()
        }
        return tab(browseTab).apply { settleImages() }
    }

    private fun Window.toTop() {
        scrollPage(-4000f)
        settle(12)
    }

    private fun Window.says(text: String) = nodes().any { node -> node.label().any { it.startsWith(text) } }

    /** Whether the page has a shelf of [source] after [kind]; it stands below the covers, so the page is turned to find it. */
    private fun Window.shows(source: String, kind: String = "New on"): Boolean {
        val found = reveal("$kind $source")
        toTop()
        return found
    }

    /** The same on a page that had another screen over it, which the harness no longer looks at. */
    private fun Window.find(text: String): Boolean {
        repeat(12) {
            if (says(text)) return true
            nodes().firstNotNullOfOrNull { node -> node.config.getOrNull(SemanticsActions.ScrollBy)?.takeIf { node.boundsInWindow.height > 300 * density } }
                ?.action?.invoke(0f, 600f)
            settle(12)
        }
        return says(text)
    }

    /**
     * The line that says whose list the covers are: a button over the covers, or on a low screen beside them, that
     * names [source]. The icon under the covers, which opens the source, lies below or among them and is left out.
     */
    private fun Window.coverLine(source: String): SemanticsNode? {
        val covers = pictures()
        if (covers.isEmpty()) return null
        val foot = covers.maxOf { it.bottom }
        return nodes().firstOrNull { node ->
            val at = node.boundsInWindow
            node.config.getOrNull(SemanticsActions.OnClick) != null && node.label().any { source in it } &&
                at.bottom <= foot + 1f && at.left >= 16f * density - 1f && covers.none { at.center in it }
        }
    }

    private fun Window.lineSaying(source: String, where: String): SemanticsNode = coverLine(source)
        ?: error(
            "No line $where the covers says $source; covers ${pictures()}; named " +
                nodes().filter { node -> node.label().any { source in it } }.map { it.boundsInWindow to it.label() },
        )

    /** The row of the open menu that is named [name]. It is as wide as the menu, which no icon on the page is. */
    private fun Window.row(name: String): SemanticsNode? = nodes().lastOrNull { node -> node.label().any { it == name } }
        ?.let { label -> generateSequence(label) { it.parent }.firstOrNull { it.config.getOrNull(SemanticsActions.OnClick) != null } }
        ?.takeIf { it.boundsInWindow.width >= 200 * density }

    private fun Window.menu(): List<SemanticsNode> = (app.sources.map { it.name } + "Local source").mapNotNull { row(it) }.sortedBy { it.boundsInWindow.top }

    /** Opens the menu of the line and waits for [name] in it; when it does not come, says what the page shows instead. */
    private fun Window.openMenu(name: String): SemanticsNode {
        lineSaying(first, "over").config[SemanticsActions.OnClick].action!!.invoke()
        try {
            await("the menu of the line") { row(name) != null }
        } catch (e: IllegalStateException) {
            throw IllegalStateException("${e.message}; on the page: ${nodes().flatMap { it.label() }.filter { it.isNotBlank() }.distinct().take(60)}", e)
        }
        return checkNotNull(row(name))
    }

    /** What a toast says now; nothing while none is shown. */
    private fun Window.toast(): List<String> =
        nodes().filter { it.config.getOrNull(SemanticsProperties.LiveRegion) != null }.flatMap { it.family().flatMap { node -> node.label() } }.filter { it.isNotBlank() }

    /** Picks [name] for the covers from the line over them, and waits for its list. */
    private fun Window.pick(name: String): Window {
        openMenu(name).config[SemanticsActions.OnClick].action!!.invoke()
        settleImages()
        return this
    }

    @Suppress("DEPRECATION")
    private fun Window.back() {
        activity.onBackPressed()
        settle(40)
    }

    @Test
    fun `the covers say whose list they are, and a tap on the line picks another source`() {
        val window = browse()
        assertTrue("the first favourite feeds the covers", window.shows(first))
        val line = window.lineSaying(first, "over")
        val at = line.boundsInWindow
        val covers = window.pictures()
        assertTrue("over the covers, on the page's edge: $at, $covers", at.bottom <= covers.minOf { it.top } + 1f && abs(at.left - 16f * window.density) < 2f)
        assertTrue(
            "one line with a finger's room: ${at.height / window.density} dp high, " +
                "${line.touchBoundsInRoot.width / window.density} x ${line.touchBoundsInRoot.height / window.density} dp to touch",
            at.height <= 48f * window.density + 1f && line.touchBoundsInRoot.height >= 47.5f * window.density && line.touchBoundsInRoot.width >= 47.5f * window.density,
        )

        window.openMenu(other)
        val menu = window.menu()
        assertEquals("every source, the favourites first, the local one last", listOf(first, second, "Atelier Nord", "Papel Verde", other, "Local source"), menu.map { it.words() })
        assertEquals("the one shown is marked", listOf(first), menu.filter { it.marked() }.map { it.words() })
        window.row(other)!!.config[SemanticsActions.OnClick].action!!.invoke()
        window.settleImages()
        assertTrue("the line says $other", window.coverLine(other) != null)
        assertTrue("and its list is there", window.shows(other))
        assertFalse("and no longer the first favourite's", window.shows(first))

        // The icon under the covers still opens its source; only the line picks.
        assertTrue(window.tap(first, opensScreen = true))
        window.settle(30)
        assertEquals(BrowseSourceScreen::class.java, (window.navigator().lastItem as Screen)::class.java)
    }

    @Test
    fun `before a pick it is the first favourite, also when another source was opened last`() {
        sources.lastUsedSource().set(app.sources.first { it.name == second }.id)
        val window = browse()
        assertTrue(window.shows(first))
        assertFalse(window.shows(second))
    }

    @Test
    fun `the pick is still there when the app opens again`() {
        browse().pick(other)
        val again = browse(again = true)
        assertTrue("the line still says $other", again.coverLine(other) != null)
        assertTrue("and its list is there", again.shows(other))
    }

    @Test
    fun `opening another source does not change whose list the covers come from`() {
        val window = browse()
        // The way that was always there: the options of a held icon.
        assertTrue(window.hold(other))
        assertTrue(window.tap("Show on Browse"))
        window.settleImages()
        assertTrue(window.shows(other))

        assertTrue(window.tap(second, opensScreen = true))
        window.settle(30)
        assertEquals(BrowseSourceScreen::class.java, (window.navigator().lastItem as Screen)::class.java)
        window.back()
        assertTrue("back on Browse it is the same", window.find("New on $other"))

        // The app opened again.
        val again = browse(again = true)
        val kept = again.shows(other)
        assertTrue("still $other after $second was opened; the shelves say: ${again.shelves()}", kept)
        assertFalse(again.shows(second))
    }

    /** The shelves the page names, turned through to its end. */
    private fun Window.shelves(): List<String> {
        val names = mutableListOf<String>()
        repeat(12) {
            nodes().flatMap { it.label() }.filterTo(names) { it.startsWith("New on ") || it.startsWith("Popular on ") }
            nodes().firstNotNullOfOrNull { node -> node.config.getOrNull(SemanticsActions.ScrollBy)?.takeIf { node.boundsInWindow.height > 300 * density } }
                ?.action?.invoke(0f, 600f)
            settle(12)
        }
        toTop()
        return names.distinct()
    }

    @Test
    fun `a picked source that is gone is said, another is shown, and the pick is kept`() {
        val window = browse().pick(other)
        app.installSources(app.sources.filter { it.name != other })
        window.await("$first in place of $other") { coverLine(first) != null }
        val said = window.toast()
        assertTrue("it is said that the pick is gone, and what is shown: $said", said.any { first in it })
        assertTrue("and its list is there", window.shows(first))

        window.await("the toast to leave", 20) { toast().isEmpty() }
        // The sources change again; it is not said a second time.
        sources.pinnedSources().set(setOf(app.sources.first { it.name == first }.id.toString()))
        window.settle(20)
        assertTrue("said once: ${window.toast()}", window.toast().isEmpty())

        // It comes back: the pick was kept.
        app.installSources()
        window.await("$other back") { coverLine(other) != null }
        window.settleImages()
        assertTrue("and its list again", window.shows(other))
    }

    @Test
    fun `on a phone on its side the line is there, off the covers, and the sources stay in view`() {
        Window.configure(Look.Light, Room.Landscape)
        // Turning the window puts the harness's own style back.
        val window = browse()
        val line = window.lineSaying(first, "on")
        val covers = window.pictures()
        val at = line.boundsInWindow
        assertTrue("off the covers: $at, $covers", covers.none { at.center in it })
        val heading = window.nodes().first { node -> node.label().any { it == "Sources" } }.boundsInWindow
        assertTrue("the sources are on the screen: $heading", heading.bottom <= window.activity.window.decorView.height + 1f)
    }

    @Test
    fun `a long name stays on one line and on the page, on a phone and on its side`() {
        val long = "Aardvark Archive of Collected and Translated Serial Comics, Second Series"
        app.installSources(listOf(SampleSource(long, "en", 8, app.art)))
        for (room in listOf(Room.Phone, Room.Landscape)) {
            Window.closeAll()
            app.forgetScreens()
            Window.configure(Look.Light, room)
            val window = browse()
            val line = window.lineSaying(long, "on").boundsInWindow
            assertTrue("$room: the line ends on the page: $line", line.right <= window.activity.window.decorView.width - 16f * window.density + 1f)
            assertTrue("$room: one line high: $line", line.height <= 48f * window.density + 1f)
        }
    }

    @Test
    fun `on a phone on its side the line keeps its place when another cover comes to the front`() {
        Window.configure(Look.Light, Room.Landscape)
        val window = browse()
        val before = window.lineSaying(first, "on").boundsInWindow
        val covers = window.pictures().first()
        window.drag(covers.center, covers.center.copy(x = covers.center.x - covers.width), steps = 6)
        window.settle(40)
        assertEquals(before, window.lineSaying(first, "on").boundsInWindow)
    }

    @Test
    fun `a source that does not answer says so where the covers would be, and another can be picked`() {
        mode(SourceMode.Failing)
        try {
            val window = browse()
            window.await("the reason") { says("Could not load $first") }
            val line = window.nodes().first { node -> node.label().any { it == "Covers from $first" } }.boundsInWindow
            val reason = window.nodes().first { node -> node.label().any { it.startsWith("Could not load") } }.boundsInWindow
            assertTrue("near the line, not below an empty place for covers: $line, $reason", reason.top - line.bottom < 260f * window.density)
            mode(SourceMode.Ready)
            window.nodes().first { node -> node.label().any { it == "Covers from $first" } }.config[SemanticsActions.OnClick].action!!.invoke()
            window.await("the menu") { row(other) != null }
            window.row(other)!!.config[SemanticsActions.OnClick].action!!.invoke()
            window.settleImages()
            assertTrue(window.coverLine(other) != null)
        } finally {
            mode(SourceMode.Ready)
        }
    }

    @Test
    fun `the menu closes in its own time while the covers already change`() {
        val window = browse()
        window.openMenu(other).config[SemanticsActions.OnClick].action!!.invoke()
        repeat(3) { window.frame() }
        assertTrue("the line already says $other", window.nodes().any { node -> node.label().any { it == "Covers from $other" } })
        assertTrue("the menu is still closing", window.row(other) != null)
        window.settle(60)
        assertTrue("and then it is gone", window.row(other) == null)
    }
}
