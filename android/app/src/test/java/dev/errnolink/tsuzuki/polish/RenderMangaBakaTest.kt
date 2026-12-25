package dev.errnolink.tsuzuki.polish

import dev.errnolink.tsuzuki.data.track.TrackerApps
import eu.kanade.domain.track.service.TrackPreferences
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.data.track.mangabaka.MangaBaka
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import eu.kanade.tachiyomi.ui.setting.SettingsScreen
import org.junit.Test
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.time.LocalDate
import java.time.ZoneId

/** MangaBaka where the reader meets it, in a build that has an app ID for it. */
class RenderMangaBakaTest : RenderScenes() {
    private val looks = listOf(Look.Light, Look.Dark, Look.LargestText)

    private fun mangaBaka(signedIn: Boolean): MangaBaka {
        TrackerApps.current = TrackerApps(mangaBakaId = "sample")
        val manager = Injekt.get<TrackerManager>()
        val tracker = MangaBaka(TrackerManager.MANGABAKA)
        TrackerManager::class.java.getDeclaredField("mangaBaka").apply { isAccessible = true }.set(manager, tracker)
        useTrackers(*manager.trackers.filter { it.id != tracker.id }.map { it as eu.kanade.tachiyomi.data.track.BaseTracker }.toTypedArray(), tracker)
        Injekt.get<TrackPreferences>().setCredentials(tracker, if (signedIn) "7" else "", if (signedIn) "sample" else "")
        tracker.saveDisplayUsername(if (signedIn) "Mika" else "")
        return tracker
    }

    private fun undo() {
        sql("DELETE FROM manga_sync", "manga_sync")
        TrackerApps.current = TrackerApps()
    }

    private fun title(name: String, looks: List<Look> = this.looks, then: Window.() -> Unit = {}) = Scene(name, looks, undo = ::undo) {
        val start = LocalDate.now().minusMonths(2).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        link(mangaBaka(signedIn = true), 2, chapter = 97.0, total = 0, score = 83.0, start = start)
        screen(MangaScreen(2)).apply {
            settleImages()
            check(tap("Tracking")) { "no tracking" }
            settle(20)
            then()
        }
    }

    private fun trackers(name: String, signedIn: Boolean) = Scene(name, looks, undo = ::undo) {
        mangaBaka(signedIn)
        screen(SettingsScreen(SettingsScreen.Destination.Tracking)).apply { check(reveal("MangaBaka")) { "no row" }; settle(20) }
    }

    @Test
    fun render() = render(
        listOf(
            trackers("trackers-signed-out", signedIn = false),
            trackers("trackers-signed-in", signedIn = true),
            title("title-tracking"),
            title("title-status") { check(tap("Status")); settle(20) },
        ),
    )
}
