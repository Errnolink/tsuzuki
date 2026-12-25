package dev.errnolink.tsuzuki.polish

import eu.kanade.tachiyomi.ui.home.HomeScreen
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Test

/** Round 9: Feed covers stand whole in a slot of one size. Always in Blend. */
class RenderBlendFeedCoversTest : RenderScenes() {
    private fun feed(): Window {
        return tab(HomeScreen.Tab.Updates)
    }

    @Test fun feedCovers() {
        val midnight = LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        // Newest first: 0.62, 2:3, 0.70, 0.707, 0.75, square, landscape, very tall, and 0.70 on a white ground.
        listOf(620 to 1000, 600 to 900, 700 to 1000, 707 to 1000, 750 to 1000, 600 to 600, 1280 to 720, 300 to 1200)
            .forEachIndexed { index, (width, height) -> app.shapedCover(index + 1L, width, height) }
        app.cornerCover(9L, CornerWhite, 700, 1000)
        sql("UPDATE mangas SET date_added = 1", "mangas")
        sql("""UPDATE chapters SET date_fetch = CASE
            WHEN manga_id <= 9 AND chapter_number = (SELECT MAX(c.chapter_number) FROM chapters c WHERE c.manga_id = chapters.manga_id) THEN $midnight + 20 - manga_id
            ELSE 0 END""", "chapters")
        render(listOf(
            Scene("feed-fit", LightDark + Look.LargestText) { feed() },
            Scene("feed-fit-wide-open", LightDark) { feed().apply { check(tap(SampleTitles[6].title)) } },
            Scene("feed-fit-open", LightDark) { feed().apply { check(tap(SampleTitles[2].title)) } },
        ))
    }
}
