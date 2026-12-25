package dev.errnolink.tsuzuki.polish

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import org.junit.Test
import org.robolectric.RuntimeEnvironment
import java.time.LocalDate
import java.time.ZoneId

/** The three menus of the title page, open: behind the dots, Library and Tracking. Always in Blend. */
class RenderTitleMenusTest : RenderScenes() {
    private val looks = listOf(Look.Light, Look.Dark, Look.LargestText, Look.HugeText)

    private val names = listOf(
        "Weekend", "Someday", "Webtoons", "Long books for the train and other quiet evenings", "Colour", "Short", "Award winners", "Re-read", "With friends",
        "Sports", "Cooking", "Space", "Mystery", "School", "Slow", "Funny", "Sad", "Classics", "New", "Old", "Paper", "Borrowed", "Paused", "Dropped",
        "Winter", "Summer", "Two volumes",
    )

    private fun millis(day: LocalDate) = day.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()

    private fun scene(name: String, menu: String, looks: List<Look> = this.looks, before: () -> Unit = {}, then: Window.() -> Unit = {}) = Scene(name, looks, undo = ::undo) {
        before()
        screen(MangaScreen(2)).apply {
            settleImages()
            check(tap(menu)) { "no $menu" }
            settle(20)
            then()
        }
    }

    private fun undo() {
        sql("DELETE FROM manga_sync", "manga_sync")
        sql("DELETE FROM categories WHERE _id > 3", "categories")
        sql("INSERT OR IGNORE INTO categories(_id, name, sort, flags, hidden, manga_order) VALUES (3, 'Finished', 2, 0, 0, '')", "categories")
        sql("UPDATE mangas SET favorite = 1 WHERE _id = 2", "mangas")
    }

    private fun trackers(count: Int, broken: Boolean = false) {
        val all = listOf(
            MadeUpTracker(101, "AniList"),
            MadeUpTracker(102, "MyAnimeList", R.drawable.brand_myanimelist),
            MadeUpTracker(103, "MangaUpdates", R.drawable.brand_mangaupdates, supportsReadingDates = false),
        )
        all.first().broken = broken
        useTrackers(*all.toTypedArray())
        all.take(count).forEachIndexed { index, tracker ->
            link(tracker, 2, chapter = 97.0 + index, total = if (index == 2) 0 else 112, start = millis(LocalDate.now().withDayOfMonth(1).minusMonths(2).plusDays(11)))
        }
    }

    private fun Window.press(start: String) {
        nodes().first { node -> node.config.getOrNull(SemanticsActions.OnClick) != null && node.label().any { it.startsWith(start) } }.config[SemanticsActions.OnClick].action!!.invoke()
        settle(24)
    }

    private val few = { sql("DELETE FROM categories WHERE _id = 3", "categories") }
    private val outside = { sql("UPDATE mangas SET favorite = 0 WHERE _id = 2", "mangas") }
    private val many = { names.forEachIndexed { index, name -> sql("INSERT INTO categories(name, sort, flags, hidden, manga_order) VALUES ('$name', ${index + 3}, 0, 0, '')", "categories") } }
    private val rightToLeft = { RuntimeEnvironment.setQualifiers("+ldrtl") }
    private val dots = "More title actions"

    @Test
    fun render() = render(
        listOf(
            scene("dots", dots),
            scene("dots-outside", dots, before = outside),
            scene("dots-options", dots, LightDark) { check(tap("Title options")); settle(20) },
            scene("dots-rtl", dots, LightDark, before = rightToLeft),
            scene("library-2", "Library", before = few),
            scene("library-rtl", "Library", LightDark, before = rightToLeft),
            scene("library-30", "Library", before = many),
            scene("library-30-end", "Library", LightDark, before = many) {
                fun list(node: SemanticsNode): SemanticsNode? = node.takeIf { it.config.getOrNull(SemanticsActions.ScrollBy) != null } ?: node.children.firstNotNullOfOrNull(::list)
                val menu = nodes().first { it.config.getOrNull(SemanticsProperties.PaneTitle) == "Library" }
                list(menu)!!.config[SemanticsActions.ScrollBy].action!!.invoke(0f, 4000f)
                settle(20)
            },
            scene("tracking-1", "Tracking", before = { trackers(1) }),
            scene("tracking-rtl", "Tracking", LightDark, before = { rightToLeft(); trackers(1) }),
            scene("tracking-3", "Tracking", before = { trackers(3) }),
            scene("tracking-3-one", "Tracking", before = { trackers(3) }) { check(tap("MyAnimeList")); settle(20) },
            scene("tracking-status", "Tracking", LightDark, before = { trackers(1) }) { check(tap("Status")); settle(20) },
            scene("tracking-day", "Tracking", before = { trackers(1) }) { press("Started, ") },
            scene("tracking-typing", "Tracking", LightDark, before = { trackers(1) }) {
                nodes().first { "Chapter" in it.label() && it.config.getOrNull(SemanticsProperties.StateDescription) != null }.config[SemanticsActions.OnClick].action!!.invoke()
                settle(6)
            },
            scene("tracking-not-saved", "Tracking", before = { trackers(1, broken = true) }) { check(tap("Increase Chapter")); settle(40) },
            scene("tracking-none", "Tracking", LightDark, before = { trackers(0) }),
        ),
    )
}
