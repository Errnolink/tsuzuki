package dev.errnolink.tsuzuki.polish

import android.view.WindowManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import cafe.adriel.voyager.core.screen.Screen
import eu.kanade.tachiyomi.data.download.model.Download
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tachiyomi.domain.library.model.LibraryDisplayMode

/** Every entry of the menus that got the Feed's menu does what it did. */
class OneMenuTest : RenderScenes() {
    @After
    fun reset() {
        RelatedPage.mode = LibraryDisplayMode.CompactGrid
        asked.clear()
    }

    private fun on(page: Screen, act: Window.() -> Unit) {
        asked.clear()
        val window = screen(page)
        try { window.act() } finally { window.close() }
    }

    /** The first control with this name: the app prepares a title page beneath, which has a few of the same. */
    private fun Window.control(name: String): SemanticsNode? = nodes().filter { name in it.label() }
        .firstNotNullOfOrNull { node -> generateSequence(node) { it.parent }.firstOrNull { it.config.getOrNull(SemanticsActions.OnClick) != null } }

    private fun Window.choose(name: String) {
        val row = control(name) ?: error("No $name among ${nodes().flatMap { it.label() }}")
        assertTrue("$name is ${row.touchBoundsInRoot.height / density} dp high", row.touchBoundsInRoot.height >= 48 * density - 1f)
        row.config[SemanticsActions.OnClick].action!!.invoke()
        settle(25)
    }

    /** One method, because Compose keeps the main dispatcher of the first app a test process starts. */
    @Test
    fun `every entry does what it did`() {
        Window.configure(Look.Light)
        downloads()
        matches()
        displayModes()
        tags()
    }

    private fun downloads() = on(DownloadsPage) {
        val names = mapOf(
            Download.State.NOT_DOWNLOADED to "Download chapter", Download.State.QUEUE to "Download queued", Download.State.DOWNLOADING to "Downloading · 40%",
            Download.State.DOWNLOADED to "Downloaded chapter", Download.State.ERROR to "Download failed · Retry",
        )
        fun expect(button: String, held: Boolean, entry: String?, result: String) {
            if (held) assertTrue(hold(button)) else { control(button)!!.config[SemanticsActions.OnClick].action!!.invoke(); settle(25) }
            if (entry != null) choose(entry)
            assertEquals(listOf(result), asked)
            assertTrue("the menu closed", entry == null || control(entry) == null)
            asked.clear()
        }
        expect(names[Download.State.NOT_DOWNLOADED]!!, false, null, "NOT_DOWNLOADED START")
        expect(names[Download.State.NOT_DOWNLOADED]!!, true, "Download now", "NOT_DOWNLOADED START_NOW")
        expect(names[Download.State.QUEUE]!!, false, "Cancel download", "QUEUE CANCEL")
        expect(names[Download.State.DOWNLOADING]!!, false, "Cancel download", "DOWNLOADING CANCEL")
        expect(names[Download.State.DOWNLOADED]!!, false, "Delete downloaded chapter", "DOWNLOADED DELETE")
        expect(names[Download.State.ERROR]!!, false, null, "ERROR START")
        expect(names[Download.State.ERROR]!!, true, "Download now", "ERROR START_NOW")
    }

    private fun matches() = on(MatchesPage) {
        val dots = { nodes().filter { "More" in it.label() }.map { node -> generateSequence(node) { it.parent }.first { it.config.getOrNull(SemanticsActions.OnClick) != null } }.distinctBy { it.id } }
        assertEquals(3, dots().size)
        dots().forEach { assertTrue("${it.touchBoundsInRoot}", it.touchBoundsInRoot.width >= 48 * density - 1f && it.touchBoundsInRoot.height >= 48 * density - 1f) }
        fun open(row: Int) { dots()[row].config[SemanticsActions.OnClick].action!!.invoke(); settle(25) }
        listOf(MatchEntries[0] to "search 1", MatchEntries[1] to "skip 1", MatchEntries[2] to "migrate 1", MatchEntries[3] to "copy 1").forEach { (entry, result) ->
            open(0); choose(entry)
            assertEquals(result, asked.last())
        }
        open(1)
        assertNotNull(control(MatchEntries[0]))
        assertTrue("nothing to migrate without a match", control(MatchEntries[2]) == null && control(MatchEntries[3]) == null)
        choose(MatchEntries[1])
        assertEquals("skip 3", asked.last())
    }

    private fun displayModes() = on(RelatedPage) {
        val entries = listOf(
            "Comfortable grid" to LibraryDisplayMode.ComfortableGrid, "Panorama comfortable grid" to LibraryDisplayMode.ComfortableGridPanorama,
            "Compact grid" to LibraryDisplayMode.CompactGrid, "List" to LibraryDisplayMode.List,
        )
        entries.forEach { (name, mode) ->
            choose("Display mode")
            entries.forEach { (other, its) ->
                assertEquals(other, its == RelatedPage.mode, control(other)!!.config.getOrNull(SemanticsProperties.Selected))
                assertEquals(Role.RadioButton, control(other)!!.config.getOrNull(SemanticsProperties.Role))
            }
            choose(name)
            assertEquals(mode, RelatedPage.mode)
        }
        choose("Bulk selection mode")
        assertEquals("select", asked.last())
    }

    private fun tags() {
        val page = TagsPage()
        on(page) {
            inDialog = true; withPopups = true
            settle(30)
            typeTag("co")
            assertTrue("two letters find nothing yet", popups().isEmpty())
            typeTag("com")
            assertNotNull(control("comedy"))
            assertEquals("the field keeps the keyboard", true, tagField().config.getOrNull(SemanticsProperties.Focused))
            val flags = (popups().single().layoutParams as WindowManager.LayoutParams).flags
            assertTrue("the menu takes no keys", flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE != 0)

            typeTag("come")
            assertEquals("typing goes on", "come", tagField().config[SemanticsProperties.EditableText].text)
            assertTrue(control("comet hunters") != null && control("comrades") == null)
            choose("comet hunters")
            assertEquals(listOf("comet hunters"), page.tags.state)
            assertEquals("", tagField().config[SemanticsProperties.EditableText].text)
            assertTrue("the menu closed", popups().isEmpty())

            typeTag("-comr")
            choose("-comrades")
            assertEquals("a prefix stays", listOf("comet hunters", "-comrades"), page.tags.state)

            typeTag("romantic")
            choose("romantic comedy")
            assertEquals("this one waits for more words", "romantic comedy", tagField().config[SemanticsProperties.EditableText].text)
            assertEquals(2, page.tags.state.size)

            typeTag("comet hunters")
            tagField().config[SemanticsActions.OnImeAction].action!!.invoke()
            settle(25)
            assertEquals("the keyboard's own button adds it", 3, page.tags.state.size)
            assertFalse("sheet closed" in asked)
        }
    }
}

internal val MatchEntries = listOf("Search manually", "Don't migrate", "Migrate now", "Copy now")
