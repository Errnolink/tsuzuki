package dev.errnolink.tsuzuki.polish

import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import eu.kanade.tachiyomi.ui.home.HomeScreen
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.robolectric.RuntimeEnvironment
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

class RenderDayFeedTest : RenderScenes() {
    private val looks = listOf(Look.Light, Look.Dark, Look.LargestText)

    @Test fun covers() {
        feedDays()
        render(listOf(
            Scene("day-feed", looks) { tab(HomeScreen.Tab.Updates) },
            Scene("day-open", looks + Look.HugeText) { tab(HomeScreen.Tab.Updates).apply { check(tap(SampleTitles[0].title)) } },
            Scene("day-switch", looks) { tab(HomeScreen.Tab.Updates).apply {
                check(tap(SampleTitles[0].title))
                check(tap(SampleTitles[1].title))
            } },
            // The page moved up a little and a lot, with the covers behind its name.
            Scene("day-open-moved", LightDark) { tab(HomeScreen.Tab.Updates).apply {
                check(tap(SampleTitles[0].title))
                scrollPage(110f)
            } },
            Scene("day-open-below", LightDark) { tab(HomeScreen.Tab.Updates).apply {
                check(tap(SampleTitles[0].title))
                scrollPage(260f)
            } },
            Scene("day-open-rtl", listOf(Look.Dark)) {
                RuntimeEnvironment.setQualifiers("+ldrtl")
                tab(HomeScreen.Tab.Updates).apply { check(tap(SampleTitles[0].title)) }
            },
            Scene("day-feed-empty", looks, undo = ::feedDays) {
                sql("UPDATE chapters SET date_fetch = 0", "chapters")
                tab(HomeScreen.Tab.Updates)
            },
        ))
    }

    /** A week of days with few titles, which share their lines where the page is wide. */
    @Test fun week() {
        fun days() {
            feedDays()
            val found = listOf(1..3, 4..5, 6..6, 7..10, 11..17, 18..18)
            sql("UPDATE chapters SET date_fetch = 0", "chapters")
            found.forEachIndexed { ago, titles ->
                sql(
                    """UPDATE chapters SET date_fetch = ${LocalDate.now().minusDays(ago.toLong()).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli() + 1} WHERE manga_id BETWEEN ${titles.first} AND ${titles.last}
                    AND chapter_number = (SELECT MAX(c.chapter_number) FROM chapters c WHERE c.manga_id = chapters.manga_id)""",
                    "chapters",
                )
            }
        }
        days()
        render(listOf(
            Scene("day-week", looks) { tab(HomeScreen.Tab.Updates) },
            Scene("day-week-open", looks) { tab(HomeScreen.Tab.Updates).apply { check(tap(SampleTitles[4].title) || tap(SampleTitles[0].title)) } },
        ))
    }

    /** A batch that opens in a list of its own. */
    @Test fun long() {
        feedDays()
        longBatch()
        render(listOf(Scene("day-all", looks) { tab(HomeScreen.Tab.Updates).apply {
            check(tap(SampleTitles[0].title))
            settleImages()
            check(tap("Show all 97"))
            settle(40)
        } }))
    }

    /** Movements as rows of pictures, 32 ms apart unless the name says otherwise. */
    @Test fun motion() {
        assumeTrue(System.getProperty("polish.render").let { it != null && it != "ideas" })
        feedDays()
        fun file(name: String, look: Look) = File(System.getProperty("polish.out"), "motion-$name-${look.suffix}.png")
        for (look in LightDark) {
            Window.configure(look, Room.Phone)
            tab(HomeScreen.Tab.Updates).apply {
                await("title in the feed") { nodes().any { node -> SampleTitles[0].title in node.label() } }
                settleImages()
                check(tap(SampleTitles[0].title, settles = false))
                strip(file("feed-open", look), 12)
                settle(20)
                check(tap(SampleTitles[1].title, settles = false))
                strip(file("feed-switch", look), 10)
                settle(20)
                tapCover(SampleTitles[1].title, settles = false)
                strip(file("feed-close", look), 10)
                close()
            }
        }
        fullFeed()
        for (tab in listOf(HomeScreen.Tab.Library(), HomeScreen.Tab.Updates, HomeScreen.Tab.Browse())) {
            Window.configure(Look.Dark, Room.Phone)
            tab(tab).apply {
                settleImages()
                var finger = Offset(activity.window.decorView.width / 2f, 640 * density)
                // In one stroke: taking a picture lasts longer than the rest after which a leaning bar stands up.
                fun stroke(dp: Int) = repeat(6) {
                    finger = finger.copy(y = finger.y + dp * density / 6)
                    touch(MotionEvent.ACTION_MOVE, listOf(finger))
                }
                touch(MotionEvent.ACTION_DOWN, listOf(finger))
                strip(file("bar-${tab.javaClass.simpleName.lowercase()}", Look.Dark), 24, top = 760, before = { step ->
                    when (step) {
                        1 -> stroke(-36)
                        3 -> stroke(-40)
                        13 -> stroke(40)
                    }
                })
                touch(MotionEvent.ACTION_CANCEL, listOf(finger))
                close()
            }
        }
    }
}
