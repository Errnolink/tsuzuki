package dev.errnolink.tsuzuki.polish

import dev.errnolink.tsuzuki.ui.details.ContinueFoldMemory
import eu.kanade.tachiyomi.ui.browse.extension.ExtensionsScreen
import eu.kanade.tachiyomi.ui.home.HomeScreen
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import org.junit.Test
import org.robolectric.RuntimeEnvironment
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

/** One picture of every main screen, for a look at a build that several branches were joined into. Always in Blend. */
class RenderJoinTest : RenderScenes() {
    private val looks = listOf(Look.Light, Look.Dark, Look.LargestText)

    private fun scene(name: String, looks: List<Look> = this.looks, pageIsContent: Boolean = false, undo: () -> Unit = {}, open: () -> Window) =
        Scene(name, looks, pageIsContent = pageIsContent, undo = undo) {
            open()
        }

    private fun title(folded: Boolean) = scene(if (folded) "title-folded" else "title-open", undo = { ContinueFoldMemory.set(false) }) {
        ContinueFoldMemory.set(folded)
        screen(MangaScreen(2))
    }

    private fun arabic(name: String, open: () -> Window) = scene("arabic-$name", listOf(Look.Light, Look.LargestText)) {
        RuntimeEnvironment.setQualifiers("+ar-ldrtl")
        open()
    }

    private fun read(day: LocalDate, first: Int, count: Int) {
        val time = day.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        sql("INSERT OR REPLACE INTO history(chapter_id, last_read, time_read) SELECT _id, $time + _id, 90000 FROM chapters WHERE _id BETWEEN $first AND ${first + count - 1}", "history")
    }

    private fun readDays() {
        val today = LocalDate.now()
        sql("DELETE FROM history", "history")
        for (ago in 1..24) if (ago % 4 != 0) read(today.minusDays(ago.toLong()), 400 + ago * 16, 1 + ago % 13)
        read(today, 36, 6)
        val last = YearMonth.from(today).minusMonths(1).atEndOfMonth()
        for (day in 0..28) if (day % 5 != 3) read(last.minusDays(day.toLong()), 1000 + day * 16, 1 + (day * 7) % 13)
    }

    /** A wide page opens with the month. */
    private fun month(): Window = tab(HomeScreen.Tab.History).apply {
        if (nodes().none { "Previous month" in it.label() }) check(tap("Today")) { "The title opens the month" }
    }

    @Test
    fun join() = render(
        listOf(
            scene("library") { Window.home() },
            scene("browse") { tab(HomeScreen.Tab.Browse()) },
            scene("sources", undo = { app.installSources() }) {
                app.showSources(11, 2, emptyList())
                tab(HomeScreen.Tab.Browse()).apply { settleImages(); check(tap("All sources")); settle(20) }
            },
            title(folded = false),
            title(folded = true),
            scene("cover", undo = { app.forgetDexTitle() }) {
                val covers = (1..12).map { dexCover(it) }
                app.dexTitle(covers, covers[1])
                screen(MangaScreen(DexTitle)).apply {
                    settleImages()
                    check(tap(SampleTitles[DexTitle.toInt() - 1].title)) { "No cover to tap" }
                    inDialog = true
                    settleImages()
                }
            },
            scene("reader", pageIsContent = true) { reader(2, 98) },
            scene("settings") { settings() },
            scene("backup-sync") { settings("Backup & sync") },
            scene("extensions") { screen(ExtensionsScreen()) },
            arabic("library") { Window.home() },
            arabic("browse") { tab(HomeScreen.Tab.Browse()) },
            arabic("title") { screen(MangaScreen(2)) },
            scene("feed") { feedDays(); tab(HomeScreen.Tab.Updates) },
            scene("feed-open") { feedDays(); tab(HomeScreen.Tab.Updates).apply { check(tap(SampleTitles[0].title)) } },
            arabic("feed") { feedDays(); tab(HomeScreen.Tab.Updates) },
            scene("history") { readDays(); tab(HomeScreen.Tab.History) },
            scene("history-month") { readDays(); month() },
            scene("history-older") { readDays(); month().apply { check(tap("Previous month")) } },
            arabic("history") { readDays(); tab(HomeScreen.Tab.History) },
        ),
    )
}
