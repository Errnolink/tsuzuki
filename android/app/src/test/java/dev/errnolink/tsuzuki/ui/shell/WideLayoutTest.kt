package dev.errnolink.tsuzuki.ui.shell

import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.designsystem.WindowWidthClass
import dev.errnolink.tsuzuki.ui.browse.wideStackWidth
import dev.errnolink.tsuzuki.ui.details.DetailsPlace
import dev.errnolink.tsuzuki.ui.details.besidePaneWidth
import dev.errnolink.tsuzuki.ui.details.chapterAt
import dev.errnolink.tsuzuki.ui.feed.DayLine
import dev.errnolink.tsuzuki.ui.feed.FeedChapterItem
import dev.errnolink.tsuzuki.ui.feed.FeedMerger
import dev.errnolink.tsuzuki.ui.feed.dayLines
import dev.errnolink.tsuzuki.ui.feed.feedIndexOf
import dev.errnolink.tsuzuki.ui.feed.panelPlace
import dev.errnolink.tsuzuki.ui.feed.wideFeedColumns
import dev.errnolink.tsuzuki.ui.history.besideMonthWidth
import dev.errnolink.tsuzuki.ui.history.DayTitle
import dev.errnolink.tsuzuki.ui.history.FlowDay
import dev.errnolink.tsuzuki.ui.history.dayColumns
import dev.errnolink.tsuzuki.ui.history.dayCoverWidth
import dev.errnolink.tsuzuki.ui.history.dayGap
import dev.errnolink.tsuzuki.ui.history.linesOfDays
import dev.errnolink.tsuzuki.ui.history.monthFitsBeside
import dev.errnolink.tsuzuki.ui.library.ShellTabScrollStates
import dev.errnolink.tsuzuki.ui.library.listColumns
import dev.errnolink.tsuzuki.ui.reader.cardStandsBeside
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The pages of Blend at the widths a tab has: a phone on its side, a foldable and two tablets. */
class WideLayoutTest {
    private val landscape = 856.dp
    private val foldable = 673.dp
    private val tablet = 800.dp
    private val tabletLandscape = 1280.dp

    @Test
    fun `an open cover in Feed leaves room for Read on a low screen`() {
        val columns = wideFeedColumns(landscape, low = true, fontScale = 1f)
        val cover = (landscape - 32.dp) / columns
        assertTrue("$columns covers of $cover", cover * 1.5f <= 412.dp - 82.dp - 80.dp)
        assertEquals(4, wideFeedColumns(foldable, low = false, fontScale = 1f))
        assertTrue(wideFeedColumns(tabletLandscape, low = false, fontScale = 1f) in 6..8)
        assertTrue(wideFeedColumns(landscape, low = true, fontScale = 1.5f) < columns)
    }

    @Test
    fun `the chapters of an open title never leave the page`() {
        for (page in listOf(foldable, tablet, tabletLandscape)) for (columns in 3..8) for (column in 0 until columns) {
            val (start, panel) = panelPlace(column, columns, page)
            assertTrue("$column of $columns on $page starts at $start", start >= 0.dp && start + panel <= page + 0.01.dp)
        }
        val (start, width) = panelPlace(3, 7, tabletLandscape)
        val cover = tabletLandscape * 3 / 7
        assertTrue("under its cover, $start and $width", start <= cover && start + width >= cover + tabletLandscape / 7 && width in 640.dp..800.dp)
        assertEquals("no hole beside it", 0.dp to tablet, panelPlace(0, 5, tablet))
    }

    private val monday = LocalDate.of(2026, 12, 21)

    /** The titles "a", "b" and so on, each found on its day. */
    private fun titles(day: Int, names: String) = monday.plusDays(day.toLong()) to names.map { name ->
        FeedMerger.groupByDayAndTitle(
            listOf(FeedChapterItem("$name", name.code.toLong(), 1, "$name", "Chapter", 1.0, 0, null, true, false)), ZoneOffset.UTC,
        ).values.single().single()
    }

    private fun DayLine.shape() = parts.joinToString(" ") { part -> "${part.column}${if (part.named) "+" else "-"}${part.groups.joinToString("") { it.mangaTitle }}" }

    @Test
    fun `a cover is found again in rows of another length`() {
        val days = listOf(titles(1, "abcd"), titles(0, "ef"))
        fun index(columns: Int, name: String, shares: Boolean = false): Int? {
            val lines = dayLines(days, columns, if (shares) { _ -> 1 } else null)
            val key = lines.flatMap { it.parts }.firstNotNullOfOrNull { part -> part.groups.find { it.mangaTitle == name }?.let(part::key) }
            return feedIndexOf(lines, key ?: name)
        }
        assertEquals(2, index(3, "d"))
        assertEquals(1, index(6, "d"))
        assertEquals(3, index(6, "f"))
        assertEquals(2, index(6, "heading-$monday"))
        assertNull(index(6, "g"))
        assertEquals("on one line with the day before", 1, index(6, "f", shares = true))
        assertEquals("and so is its name", 0, index(6, "heading-$monday", shares = true))
    }

    @Test
    fun `in Feed a day begins where the one before it ends, if it fits there whole`() {
        val days = listOf(titles(6, "abc"), titles(5, "de"), titles(4, "fgh"), titles(3, "i"), titles(2, "jklmnopqr"), titles(1, "st"), titles(0, "u"))
        fun shapes(name: ((LocalDate) -> Int)?) = dayLines(days, 7, name).map { it.shape() }
        assertEquals(listOf("0+abc 3+de", "0+fgh 3+i", "0+jklmnop", "0-qr 2+st 4+u"), shapes { 1 })
        assertEquals("a long name keeps its room", listOf("0+abc 3+de", "0+fgh 3+i", "0+jklmnop", "0-qr 2+st 4+u"), shapes { 2 })
        assertEquals("or goes to the next line", listOf("0+abc", "0+de", "0+fgh", "0+i", "0+jklmnop", "0-qr 2+st", "0+u"), shapes { 4 })
        assertEquals("on other windows every day has its own lines", listOf("0+abc", "0+de", "0+fgh", "0+i", "0+jklmnop", "0-qr", "0+st", "0+u"), shapes(null))
        for (columns in 3..9) for (name in 1..4) dayLines(days, columns) { name }.forEach { line ->
            var end = 0
            line.parts.forEach { part ->
                assertTrue(line.shape(), part.column >= end)
                end = part.column + part.groups.size
            }
            assertTrue(line.shape(), end <= columns)
        }
    }

    @Test
    fun `the row in the pull panel hides the last cover that went by`() {
        for (width in 300..1300 step 7) for (slots in 1..24) {
            val covers = 64f * slots - 8f
            val way = 16f + covers + wholeEnd(slots, width.dp).value - width
            if (16f + covers + 8f <= width) {
                assertTrue("$slots on $width all fit", way <= 0.01f)
            } else {
                assertEquals("$slots on $width", 8f, way % 64f, 0.02f)
                assertTrue("$slots on $width: the last is whole", 16f + covers - way <= width - 8f)
            }
        }
    }

    @Test
    fun `the month leaves two covers beside it`() {
        for (page in listOf(landscape, foldable, tablet, tabletLandscape)) {
            assertTrue("$page has the month beside", monthFitsBeside(page))
            val room = page - besideMonthWidth(page) - 32.dp
            assertTrue("seven days on $page", besideMonthWidth(page) - 24.dp >= 336.dp)
            assertTrue("$page leaves $room", room / dayColumns(room) >= 100.dp)
        }
    }

    @Test
    fun `the stack and its words share the page`() {
        assertTrue("sources stay in view on a low screen", wideStackWidth(landscape, 412.dp * 0.56f) * 1.5f <= 232.dp)
        for ((page, height) in listOf(foldable to 840, tablet to 1280, tabletLandscape to 800)) {
            val front = wideStackWidth(page, height.dp * 0.56f)
            assertTrue("$page has a cover of $front", front in 150.dp..240.dp)
        }
    }

    @Test
    fun `rows stand in two columns only where each keeps a phone's width`() {
        assertEquals(2, listColumns(tabletLandscape.value, 1f))
        assertEquals(1, listColumns(foldable.value, 1f))
        assertEquals("large text needs the width", 1, listColumns(landscape.value, 1.5f))
    }

    @Test
    fun `a sheet goes beside the page where height is short`() {
        assertTrue(cardStandsBeside(WindowWidthClass.Expanded, 412))
        assertTrue(cardStandsBeside(WindowWidthClass.Expanded, 800))
        assertTrue(cardStandsBeside(WindowWidthClass.Medium, 360))
        assertFalse(cardStandsBeside(WindowWidthClass.Medium, 1280))
        assertFalse(cardStandsBeside(WindowWidthClass.Compact, 892))
    }

    @Test
    fun `the pane of the title keeps a phone's width and gives the rest to the chapters`() {
        assertEquals(360.dp, besidePaneWidth(892.dp))
        assertEquals(492.8f, besidePaneWidth(1280.dp).value, 0.1f)
        assertEquals(500.dp, besidePaneWidth(1600.dp))
    }

    @Test
    fun `the place among the chapters does not count what stands above them`() {
        assertEquals(7, chapterAt(DetailsPlace(twoPane = false, besideFoot = false, headerItems = 3), header = 10, body = 0))
        assertEquals(7, chapterAt(DetailsPlace(twoPane = true, besideFoot = false, headerItems = 4), header = 2, body = 7))
        assertTrue(chapterAt(DetailsPlace(twoPane = false, besideFoot = false, headerItems = 3), header = 1, body = 9) < 0)
    }

    @Test
    fun `every list of the tabs is saved with its place`() {
        val states = ShellTabScrollStates()
        states.libraryGridStateFor(4)
        states.libraryGridStates[9] = androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState(12, 30)
        val saved = with(ShellTabScrollStates.Saver) { androidx.compose.runtime.saveable.SaverScope { true }.save(states) }!!
        val back = ShellTabScrollStates.Saver.restore(saved)!!
        assertEquals(12, back.libraryGridStateFor(9).firstVisibleItemIndex)
        assertEquals(30, back.libraryGridStateFor(9).firstVisibleItemScrollOffset)
        assertEquals(0, back.libraryGridStateFor(4).firstVisibleItemIndex)
        assertEquals(0, back.historyListState.firstVisibleItemIndex)
    }

    @Test
    fun `days share a line while they fit it whole`() {
        fun day(ago: Int, titles: Int) = FlowDay(java.time.LocalDate.of(2026, 12, 23).minusDays(ago.toLong()), "$ago", 60.dp, List(titles) { DayTitle("$it", io.mockk.mockk(relaxed = true), emptyList()) })
        for (room in listOf(388.dp, 384.dp, 860.dp)) {
            val lines = linesOfDays(listOf(day(0, 4), day(1, 2), day(2, 1), day(3, 1), day(4, 9), day(5, 1)), room)
            val cover = dayCoverWidth(room)
            lines.forEach { line -> assertTrue(line.sumOf { it.width(cover, dayGap(room)).value.toDouble() } + dayGap(room).value * (line.size - 1) <= room.value + 0.1) }
            assertEquals(18, lines.sumOf { line -> line.sumOf { it.books.size } })
            assertEquals("every day is named once", listOf("0", "1", "2", "3", "4", "5"), lines.flatten().mapNotNull { it.name })
        }
        assertEquals("two days with one title each stand together", 2, linesOfDays(listOf(day(0, 1), day(1, 1)), 388.dp).single().size)
        // Three covers fill 384 dp exactly. A name a little longer than its cover stands over the gap after its day, and the third day still fits.
        val named = List(3) { FlowDay(java.time.LocalDate.of(2026, 12, 23), "23 Wednesday", 126.dp, List(1) { DayTitle("0", io.mockk.mockk(relaxed = true), emptyList()) }) }
        assertEquals("three days whose names are longer than their covers share their line", 3, linesOfDays(named, 384.dp).single().size)
    }
}
