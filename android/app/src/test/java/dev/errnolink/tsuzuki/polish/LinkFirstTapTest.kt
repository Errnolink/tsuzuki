package dev.errnolink.tsuzuki.polish

import android.app.NotificationManager
import android.content.Intent
import androidx.core.net.toUri
import dev.errnolink.tsuzuki.sync.PairDeepLink
import eu.kanade.presentation.more.settings.screen.browse.ExtensionStoresScreen
import eu.kanade.presentation.more.settings.screen.data.RestoreBackupScreen
import eu.kanade.tachiyomi.data.notification.NotificationReceiver
import eu.kanade.tachiyomi.ui.download.DownloadQueueScreen
import eu.kanade.tachiyomi.ui.home.HomeScreen
import eu.kanade.tachiyomi.ui.main.MainActivity
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import eu.kanade.tachiyomi.ui.setting.SettingsScreen
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import tachiyomi.core.common.Constants

/** Whatever opens the app from outside is there after one tap, in every state the app can be in, and only once. */
class LinkFirstTapTest : RenderScenes() {
    @Before
    fun start() {
        Window.configure(Look.Light)
        PairDeepLink.dismiss()
    }

    @After
    fun reset() {
        Window.closeAll()
        PairDeepLink.dismiss()
    }

    /** What the link's own activity sends once it knows the title. */
    private fun title(id: Long) = Intent(app, MainActivity::class.java).setAction(Constants.SHORTCUT_MANGA)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP).putExtra(Constants.MANGA_EXTRA, id)

    private fun view(address: String) = Intent(Intent.ACTION_VIEW, address.toUri(), app, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)

    private fun launcher() = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)

    private fun home(): Window = Window.open(MainActivity::class.java, launcher()).apply { settle(20) }

    private fun Window.pages() = navigator().items.map { (it as? MangaScreen)?.mangaId?.toString() ?: it::class.simpleName }

    private fun Window.assertPages(vararg pages: String) {
        settle(25)
        assertEquals(listOf("HomeScreen") + pages, pages())
    }

    @Test
    fun `a link that brings back an app that was ended opens its title`() {
        val before = home().apply { push(SettingsScreen()); settle(10) }
        before.restoredAfterDeath(title(3)).assertPages("3")
    }

    @Test
    fun `an app that was ended and comes back on its own stays on its page`() {
        val before = Window.open(MainActivity::class.java, title(3)).apply { assertPages("3") }
        val back = before.restoredAfterDeath().apply { assertPages("3") }
        back.navigator().popUntilRoot()
        back.settle(10)
        back.restoredAfterDeath().assertPages()
    }

    @Test
    fun `cold start`() = Window.open(MainActivity::class.java, title(3)).assertPages("3")

    @Test
    fun `app in front`() = home().run { receive(title(3)); assertPages("3") }

    @Test
    fun `app in front on another title`() = home().run {
        push(MangaScreen(5))
        receive(title(3))
        assertPages("3")
    }

    @Test
    fun `app in the background`() = home().run {
        push(SettingsScreen())
        settle(10)
        leave()
        comeBack(title(3))
        assertPages("3")
    }

    @Test
    fun `turning the screen does not open the old link again`() = Window.open(MainActivity::class.java, title(3)).run {
        assertPages("3")
        navigator().popUntilRoot()
        settle(20)
        turn(Look.Light, Room.Landscape)
        assertPages()
        receive(title(5))
        assertPages("5")
        navigator().popUntilRoot()
        settle(20)
        turn(Look.Light, Room.Phone)
        assertPages()
    }

    @Test
    fun `the screen turns before the link was opened`() {
        val window = home()
        window.receive(title(3))
        window.turn(Look.Light, Room.Landscape)
        window.assertPages("3")
    }

    @Test
    fun `two links at once, the last one wins`() = home().run {
        receive(title(3), title(5))
        assertPages("5")
    }

    @Test
    fun `two links one after the other at every distance, the last one wins`() = home().run {
        for (frames in 0..12) {
            receive(title(3))
            repeat(frames) { frame() }
            receive(title(5))
            settle(25)
            assertEquals("after $frames frames", listOf("HomeScreen", "5"), pages())
        }
    }

    @Test
    fun `two links to an app that was ended`() = home().restoredAfterDeath(title(3), title(5)).assertPages("5")

    @Test
    fun `the same link twice opens one page each time`() = home().run {
        receive(title(3), title(3))
        assertPages("3")
        navigator().pop()
        settle(20)
        receive(title(3))
        assertPages("3")
    }

    @Test
    fun `reopened from the recent apps after Back the link stays closed`() =
        Window.open(MainActivity::class.java, title(3).addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)).assertPages()

    @Test
    fun `a notification brings back an app that was ended and is dismissed`() {
        val sent = shadowOf(NotificationReceiver.openEntryPendingActivity(app, 3)).savedIntent
        val before = home().apply { push(SettingsScreen()); settle(10) }
        val notices = app.getSystemService(NotificationManager::class.java)
        notices.notify(3L.hashCode(), android.app.Notification.Builder(app, "x").setSmallIcon(android.R.drawable.star_on).build())
        before.restoredAfterDeath(sent).assertPages("3")
        assertEquals(0, notices.activeNotifications.size)
    }

    @Test
    fun `the notification of new chapters shows them above any page`() {
        val sent = Intent(app, MainActivity::class.java).setAction(Constants.SHORTCUT_UPDATES)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        home().apply { push(MangaScreen(5)); settle(10); receive(sent); assertPages() }
            .apply { push(MangaScreen(5)); settle(10) }.restoredAfterDeath(sent).assertPages()
    }

    @Test
    fun `a cover on the widget brings back an app that was ended`() =
        home().apply { push(SettingsScreen()); settle(10) }.restoredAfterDeath(title(3).addCategory("3")).assertPages("3")

    @Test
    fun `an app shortcut brings back an app that was ended`() {
        val sent = Intent(app, MainActivity::class.java).setAction(Constants.SHORTCUT_DOWNLOADS)
        val back = home().apply { push(SettingsScreen()); settle(10) }.restoredAfterDeath(sent)
        back.settle(25)
        assertEquals(listOf(HomeScreen, DownloadQueueScreen), back.navigator().items)
    }

    @Test
    fun `every other address brings back an app that was ended`() {
        fun opened(address: String) = home().apply { push(SettingsScreen()); settle(10) }.restoredAfterDeath(view(address)).run {
            settle(10)
            navigator().items.drop(1).map { it::class.simpleName }.also { close() }
        }
        assertEquals("backup", listOf(RestoreBackupScreen::class.simpleName), opened("content://files/one.tachibk"))
        assertEquals("store", listOf(ExtensionStoresScreen::class.simpleName), opened("mihon://extension-store?url=https%3A%2F%2Fexample.invalid%2Findex.min.json"))
        assertEquals("tracker", listOf("MangaDexTrackerScreen"), opened("https://anilist.co/manga/0"))
        assertEquals("list", listOf("MangaDexListScreen"), opened("https://mangadex.org/list/00000000-0000-0000-0000-000000000000"))
    }

    @Test
    fun `a pairing link brings back an app that was ended`() {
        home().restoredAfterDeath(view("tsuzuki://pair?host=http%3A%2F%2F10.0.0.2%3A8080&key=abc123")).settle(10)
        assertNotNull(PairDeepLink.pending.value)
    }

    // The task the activity finds itself in.

    private fun above(intent: Intent) = Robolectric.buildActivity(MainActivity::class.java, intent).apply {
        shadowOf(get()).setIsTaskRoot(false)
        create()
    }

    @Test
    fun `the launcher still cannot put a second app on top of the first`() {
        val second = above(launcher()).get()
        assertTrue(second.isFinishing)
        assertNull(shadowOf(second).nextStartedActivity)
    }

    @Test
    fun `a link stays when the reader or the link's own activity is under it`() {
        assertFalse(above(title(3)).get().isFinishing)
    }

    @Test
    fun `a link opened inside another app's task moves to the app's own`() {
        val guest = above(Intent(Intent.ACTION_VIEW, "https://anilist.co/manga/0".toUri(), app, MainActivity::class.java)).get()
        assertTrue(guest.isFinishing)
        val moved = shadowOf(guest).nextStartedActivity
        assertEquals("https://anilist.co/manga/0", moved.dataString)
        assertEquals(Intent.ACTION_VIEW, moved.action)
        assertTrue(moved.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertTrue(moved.flags and Intent.FLAG_ACTIVITY_CLEAR_TOP != 0)
    }
}
