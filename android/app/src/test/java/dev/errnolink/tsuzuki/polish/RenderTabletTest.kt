package dev.errnolink.tsuzuki.polish

import java.io.File
import android.view.MotionEvent
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.GlobalSearchScreen
import eu.kanade.tachiyomi.ui.download.DownloadQueueScreen
import eu.kanade.tachiyomi.ui.home.HomeScreen
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/*
 * Every screen of docs/design/TABLET-UI.md in the sizes named there:
 * :app:testDebugUnitTest -Ppolish.render=blend -Ppolish.sizes=foldable,tablet,tablet-landscape,landscape
 *   -Ppolish.out=<folder> --tests '*RenderTablet*'
 */

private val looks = listOf(Look.Light, Look.Dark, Look.LargestText)

private fun midnight(day: LocalDate) = day.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()

/** The tabs of the shell and the pages one step below them. */
class RenderTabletTest : RenderScenes() {
    private fun feedDays() {
        val today = midnight(LocalDate.now())
        sql("UPDATE mangas SET date_added = 1", "mangas")
        sql("""UPDATE chapters SET date_fetch = CASE
            WHEN manga_id = 1 AND chapter_number >= 42 THEN $today + 3
            WHEN manga_id = 2 AND chapter_number >= 111 THEN $today + 2
            WHEN manga_id = 3 AND chapter_number = 27 THEN $today + 1
            WHEN manga_id IN (4,5,6,7) AND chapter_number = 60 THEN $today - 1
            WHEN manga_id IN (8,9) AND chapter_number = 20 THEN $today - 90000000
            ELSE 0 END""", "chapters")
    }

    private fun historyDays() {
        val today = LocalDate.now()
        fun day(ago: Int, first: Int, count: Int) {
            val time = midnight(today.minusDays(ago.toLong()))
            sql("INSERT OR REPLACE INTO history(chapter_id, last_read, time_read) SELECT _id, $time + _id, 90000 FROM chapters WHERE _id BETWEEN $first AND ${first + count - 1}", "history")
        }
        sql("DELETE FROM history", "history")
        for (ago in 2..24) if (ago % 4 != 0) day(ago, 400 + ago * 16, 1 + ago % 13)
        day(1, 30, 6)
        listOf(36 to 6, 110 to 1, 165 to 3, 200 to 1).forEach { (first, count) -> day(0, first, count) }
    }

    @Test
    fun render() = render(
        listOf(
            Scene("library", looks) { Window.home() },
            Scene("library-scrolled", looks) { Window.home().apply { settleImages(); scroll(); settle(30) } },
            Scene("feed", looks) { feedDays(); tab(HomeScreen.Tab.Updates) },
            Scene("feed-open", looks) { feedDays(); tab(HomeScreen.Tab.Updates).apply { check(tap(SampleTitles[0].title)) } },
            Scene("history", looks) { historyDays(); tab(HomeScreen.Tab.History) },
            Scene("history-month", looks) { historyDays(); tab(HomeScreen.Tab.History).apply { tap("Today") } },
            Scene("browse", looks) { app.showSources(11, 2); tab(HomeScreen.Tab.Browse()) },
            Scene("browse-story", looks, undo = { app.installSources() }) {
                val front = SampleTitles.indexOfFirst { it.story.startsWith("Twelve years") }
                app.installSources(listOf(SampleSource("Quiet Press", "en", SampleTitles.lastIndex - front, app.art)))
                File(app.cacheDir, "listings").deleteRecursively()
                tab(HomeScreen.Tab.Browse())
            },
            Scene("title", looks) { screen(MangaScreen(2)) },
            Scene("title-chapters", looks) { screen(MangaScreen(2)).apply { settleImages(); scroll(); scroll() } },
            Scene("settings", looks) { settings() },
            Scene("settings-library", looks) { settings("Library") },
        ),
    )
}

/** What opens over or beside a page, and the pages of a single job. */
class RenderTabletLayersTest : RenderScenes() {
    @Test
    fun render() = render(
        listOf(
            Scene("library-search", looks) { Window.home().apply { settleImages(); check(tap("Search")); settle(20) } },
            Scene("library-filter", looks) { Window.home().apply { settleImages(); check(tap("Filter")); settle(20) } },
            Scene("library-more", looks) { Window.home().apply { settleImages(); check(tap("Menu")); settle(20) } },
            Scene("library-selection", looks) { Window.home().apply { settleImages(); holdCover(); check(tap("Select")) } },
            Scene("library-categories", looks) { Window.home().apply { settleImages(); if (!hold("Library")) liftBar() } },
            Scene("sources", looks) { app.showSources(60, 6); tab(HomeScreen.Tab.Browse()).apply { settleImages(); check(tap("All sources")); settle(20) } },
            Scene("source-options", looks) { app.showSources(4); tab(HomeScreen.Tab.Browse()).apply { settleImages(); check(hold("Harbor Comics")) } },
            Scene("all-source-options", looks) { app.showSources(60, 6); tab(HomeScreen.Tab.Browse()).apply { settleImages(); check(tap("All sources")); settle(20); check(hold("Harbor Comics")) } },
            Scene("search", looks) { screen(GlobalSearchScreen("river")) },
            Scene("downloads", looks, undo = ::forgetDownloads) { queueDownloads(running = true); screen(DownloadQueueScreen) },
            Scene("cover", looks) {
                screen(MangaScreen(2)).apply { settleImages(); check(tap("Cover")) { names() }; settle(40) }
            },
            Scene("reader", looks, pageIsContent = true) { reader(2, 98) },
            Scene("reader-settings", looks, pageIsContent = true) { reader(2, 98).apply { settleImages(); check(tap("Settings")); settle(30) } },
            Scene("reader-chapters", looks, pageIsContent = true) { reader(2, 98).apply { settleImages(); check(tap("Chapters")) { names() }; settle(30) } },
        ),
    )

    /** A finger rests on a cover until its menu opens. */
    private fun Window.holdCover() {
        val at = pictures().filter { it.top > 60 * density }.minBy { it.top + it.left }.center
        touch(MotionEvent.ACTION_DOWN, listOf(at))
        // The wait for a long press runs on the real clock.
        Thread.sleep(600)
        settle(6)
        touch(MotionEvent.ACTION_UP, listOf(at))
        settle(30)
    }

    /** On a phone the categories rise from under the finger that rests on the bar. */
    private fun Window.liftBar() {
        touch(MotionEvent.ACTION_DOWN, listOf(bounds("Library").center))
        Thread.sleep(600)
        settle(20)
    }

    /** Every control on the screen, for finding the one a scene wants. */
    private fun Window.names() = nodes().flatMap { it.label() }.distinct().joinToString(" | ")
}
