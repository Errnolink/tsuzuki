package dev.errnolink.tsuzuki.polish

import androidx.activity.ComponentActivity
import eu.kanade.tachiyomi.ui.home.HomeScreen
import java.io.File
import mihon.feature.upcoming.UpcomingScreen
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.robolectric.RuntimeEnvironment

/** The Feed's menu and the release calendar. */
class RenderReleaseCalendarTest : RenderScenes() {
    private val looks = listOf(Look.Light, Look.Dark, Look.LargestText)

    private fun calendar(): Window = screen(UpcomingScreen())

    @Test
    fun pages() {
        feedDays()
        expectReleases()
        render(listOf(
            Scene("feed-menu", looks) { tab(HomeScreen.Tab.Updates).apply { settleImages(); openFeedMenu(); tap("All"); openFeedMenu() } },
            Scene("feed-menu-unread", LightDark) { tab(HomeScreen.Tab.Updates).apply { openFeedMenu(); check(tap("Unread")); settleImages(); openFeedMenu() } },
            Scene("releases", looks + Look.HugeText) { calendar() },
            Scene("releases-other", looks) { calendar().apply { check(tap("Next month")) } },
            Scene("releases-moved", LightDark) { calendar().apply { scrollPage(330f) } },
            Scene("releases-more", looks) { calendar().apply { check(tap("More actions")) } },
            Scene("releases-rtl", Light) { RuntimeEnvironment.setQualifiers("+ldrtl"); calendar() },
            Scene("releases-empty", Light, undo = { expectReleases() }) { expectReleases(emptyMap()); calendar() },
        ))
    }

    @Test
    fun motion() {
        assumeTrue(System.getProperty("polish.render").let { it != null && it != "ideas" })
        feedDays()
        for (look in LightDark) {
            Window.configure(look)
            fun file(name: String) = File(System.getProperty("polish.out"), "motion/feed-menu-$name-${look.suffix}.png")
            tab(HomeScreen.Tab.Updates).apply {
                settleImages()
                openFeedMenu(settles = false)
                strip(file("opens"), 10, bottom = 440)
                settle(20)
                (activity as ComponentActivity).onBackPressedDispatcher.onBackPressed()
                strip(file("closes"), 10, bottom = 440)
                close()
            }
        }
    }
}
