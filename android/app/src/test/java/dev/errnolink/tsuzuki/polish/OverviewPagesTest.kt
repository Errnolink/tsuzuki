package dev.errnolink.tsuzuki.polish

import androidx.compose.ui.geometry.Offset
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** The overview of a chapter brings the pages it shows, only those, in the order they are read in. */
class OverviewPagesTest : RenderScenes() {
    private var window: Window? = null

    @After
    fun reset() {
        window?.close()
        Injekt.get<ReaderPreferences>().defaultReadingMode().set(ReadingMode.RIGHT_TO_LEFT.flagValue)
    }

    private val Window.pages get() = (activity as ReaderActivity).viewModel.state.value.viewerChapters!!.currChapter.pages!!
    private fun Window.here() = pages.filter { it.status is Page.State.Ready }.map { it.index }.toSet()

    /** The tiles whose picture is there, by page number. */
    private fun Window.pictured() = (1..pages.size).mapNotNull { number ->
        nodes().firstOrNull { node -> node.label().any { it == "Page $number" } && node.boundsInWindow.height > 1f }?.let { number to it.boundsInWindow }
    }.toMap()

    @Test
    fun `tiles bring their pages, only those on the screen, in reading order`() {
        for (mode in listOf(ReadingMode.RIGHT_TO_LEFT, ReadingMode.LEFT_TO_RIGHT)) {
            window?.close()
            Window.configure(Look.Dark)
            Injekt.get<ReaderPreferences>().defaultReadingMode().set(mode.flagValue)
            with(reader(2, 98, menus = true)) {
                window = this
                settleImages()
                val before = here()
                (activity as ReaderActivity).composeReaderHost!!.stage!!.onWholeChapter()
                // It opens at the page being read.
                val current = (activity as ReaderActivity).viewModel.state.value.currentPage
                await("$mode: page $current, being read, is in the first look", 30) { current in pictured() }
                val middle = activity.window.decorView.run { Offset(width / 2f, height / 2f) }
                repeat(2) { drag(middle - Offset(0f, 500f), middle + Offset(0f, 700f)); settle(20) }
                await("$mode: the tiles from the first page on have pictures", 30) { pictured().keys.containsAll((1..9).toList()) }
                settleImages()

                val shown = pictured()
                assertTrue("$mode: the last pages are out of sight", 24 !in shown)
                assertTrue("$mode: some of them had to be brought, here before: $before", (0..8).any { it !in before })
                assertTrue("$mode: pages far below are not loaded: ${here()}", (21..23).none { it in here() })
                val (first, second, fourth) = listOf(1, 2, 4).map { shown.getValue(it) }
                assertEquals("$mode: the first row", mode == ReadingMode.RIGHT_TO_LEFT, first.left > second.left)
                assertEquals("$mode: the second row starts under the first", first.left, fourth.left, 1f)

                repeat(4) { drag(middle + Offset(0f, 500f), middle - Offset(0f, 700f)); settle(20) }
                await("$mode: the end comes when it is looked at", 30) { 24 in pictured() }
            }
        }
    }
}
