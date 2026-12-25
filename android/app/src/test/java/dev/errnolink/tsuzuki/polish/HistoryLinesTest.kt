package dev.errnolink.tsuzuki.polish

import eu.kanade.tachiyomi.ui.home.HomeScreen
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.RuntimeEnvironment

/** The covers of a day fill their lines from the start, however many lines the words under one of them take. */
class HistoryLinesTest : RenderScenes() {

    @Test
    fun `no line of covers has a hole at any text size`() {
        val today = LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        Window.configure(Look.Light)
        sql("DELETE FROM history", "history")
        // Five titles on a phone's three columns; the second has the longest words.
        for ((first, last) in listOf(1000 to 1000, 170 to 172, 110 to 110, 30 to 31)) {
            sql("INSERT OR REPLACE INTO history(chapter_id, last_read, time_read) SELECT _id, $today + _id, 90000 FROM chapters WHERE _id BETWEEN $first AND $last", "history")
        }
        sql("INSERT OR REPLACE INTO history(chapter_id, last_read, time_read) SELECT _id, $today + _id, 90000 FROM chapters WHERE _id BETWEEN 900 AND 910 AND _id != 904", "history")
        for (room in listOf(Room.Phone, Room.Landscape)) for (scale in listOf(1f, 1.5f, 2f)) {
            Window.configure(Look.Light, room)
            RuntimeEnvironment.setFontScale(scale)
            val window = tab(HomeScreen.Tab.History)
            try {
                window.settleImages()
                val lines = window.pictures().groupBy { it.bottom.roundToInt() }.toSortedMap().values.map { line -> line.map { it.left.roundToInt() }.sorted() }
                val places = lines.first()
                assertTrue("covers are there in $room at $scale: $lines", lines.sumOf { it.size } >= 3)
                lines.forEachIndexed { index, line ->
                    assertEquals("line $index of $room at $scale: $lines", places.take(line.size), line)
                    if (index < lines.lastIndex) assertEquals("full before the next begins: $lines", places.size, line.size)
                }
            } finally {
                window.close()
            }
        }
    }
}
