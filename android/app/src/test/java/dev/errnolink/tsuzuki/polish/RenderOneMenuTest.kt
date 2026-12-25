package dev.errnolink.tsuzuki.polish

import eu.kanade.tachiyomi.ui.manga.MangaScreen
import org.junit.Test

/** The menus that got the Feed's menu. */
class RenderOneMenuTest : RenderScenes() {
    private val looks = listOf(Look.Light, Look.Dark, Look.LargestText)

    private fun tags(before: Int, keyboard: Int) = screen(TagsPage(before)).apply {
        inDialog = true; withPopups = true; this.keyboard = if (activity.window.decorView.height < 600 * density) keyboard * 2 / 3 else keyboard
        settle(30)
        typeTag("com")
        settle(20)
    }

    @Test
    fun menus() = render(listOf(
        Scene("download-queued", looks, undo = { forgetDownloads() }) {
            queueDownloads(listOf(6L to 5))
            screen(MangaScreen(6)).apply { settleImages(); scrollPage(200f); check(tap("Download queued")) }
        },
        Scene("download-states", looks) { screen(DownloadsPage).apply { check(tap("Downloaded chapter")) } },
        Scene("matches", looks) { screen(MatchesPage).apply { settleImages(); check(tap("More")) } },
        Scene("display-mode", looks) { screen(RelatedPage).apply { settleImages(); check(tap("Display mode")) } },
        Scene("tags", looks) { tags(before = 0, keyboard = 300) },
        Scene("tags-low", listOf(Look.Light, Look.Dark)) { tags(before = 8, keyboard = 300) },
    ))
}
