package dev.errnolink.tsuzuki.ui.feed

import java.time.Instant
import java.time.ZoneId
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class DayFeedTest {
    @Test fun inlineSelection() {
        val open = DaySelection().tap("today-1")
        assertEquals("today-1", open.key)
        assertNull(open.tap("today-1").key)
        val switched = open.more().tap("yesterday-1")
        assertEquals(DaySelection("yesterday-1"), switched)
        assertNull(switched.tap(null).key)
    }

    @Test fun panelScrollsOnlyAsFarAsItMust() {
        assertEquals(0, panelScroll(rowTop = 100, rowBottom = 300, panel = 200, end = 600))
        assertEquals(50, panelScroll(rowTop = 100, rowBottom = 300, panel = 350, end = 600))
        assertEquals(100, panelScroll(rowTop = 100, rowBottom = 300, panel = 900, end = 600), "the cover stays in sight")
        assertEquals(160, panelScroll(rowTop = 100, rowBottom = 700, panel = 900, end = 600, least = 60), "but not at the cost of the buttons")
    }

    /** The parts of a panel come in one after the other as it opens, the last one whole when it is open. */
    @Test fun partsFollowTheEdge() {
        val parts = listOf(17 to 34, 51 to 52, 103 to 52, 155 to 72)
        val needs = 155 + 72 + 12
        for (shown in 0..needs step 5) {
            val here = parts.map { (top, height) -> partShown(shown.toFloat(), top, height) }
            assertEquals(here.sortedDescending(), here)
        }
        assertEquals(listOf(1f, 1f, 1f, 1f), parts.map { (top, height) -> partShown(needs.toFloat(), top, height) })
    }

    @Test fun midnightIsLocal() {
        val updates = listOf("2026-03-08T04:59:59Z", "2026-03-08T05:00:00Z").mapIndexed { i, time ->
            FeedChapterItem("$i", 1, i.toLong(), "Title", "Chapter", i.toDouble(), Instant.parse(time).toEpochMilli(), null, true, false)
        }
        assertEquals(listOf(7, 8), FeedMerger.groupByDayAndTitle(updates, ZoneId.of("America/New_York")).keys.map { it.dayOfMonth }.sorted())
        assertEquals(2, FeedMerger.groupByDayAndTitle(updates, ZoneId.of("UTC")).values.single().single().chapters.size)
    }
}
