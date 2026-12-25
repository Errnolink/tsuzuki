package eu.kanade.tachiyomi.data.download

import android.Manifest
import android.app.Application
import android.app.Notification
import android.os.Build
import dev.errnolink.tsuzuki.data.download.DownloadProgress
import eu.kanade.tachiyomi.core.security.SecurityPreferences
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.util.system.notificationManager
import io.mockk.every
import io.mockk.mockk
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.InjektScope
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.registry.default.DefaultRegistrar

/** The notification of running downloads on both sides of Android 16. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35, 36], application = Application::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class DownloadNotifierTest {
    private val app = RuntimeEnvironment.getApplication()
    private val hidden = TestPreference(false)
    private lateinit var notifier: DownloadNotifier

    @Before
    fun setUp() {
        Injekt = InjektScope(DefaultRegistrar())
        Injekt.addSingleton(mockk<SecurityPreferences> { every { hideNotificationContent() } returns hidden })
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        Notifications.createChannels(app)
        notifier = DownloadNotifier(app)
    }

    @After
    fun tearDown() {
        Injekt = InjektScope(DefaultRegistrar())
    }

    private fun download(id: Long, state: Download.State, ready: Int = 0, pages: Int = 0) = Download(
        mockk<HttpSource>(relaxed = true),
        Manga.create().copy(id = id / 10, ogTitle = "Title ${id / 10}"),
        Chapter.create().copy(id = id, name = "Ch.$id"),
    ).apply {
        if (pages > 0) this.pages = List(pages) { i -> Page(i).apply { if (i < ready) status = Page.State.Ready } }
        status = state
    }

    private fun waiting(count: Int) = List(count) { download(100L + it, Download.State.QUEUE) }
    private fun shown(id: Int): Notification? = app.notificationManager.activeNotifications.firstOrNull { it.id == id }?.notification
    private fun show(progress: DownloadProgress?) = notifier.onProgressChange(now = true) { progress }
    private val progress get() = shown(Notifications.ID_DOWNLOAD_CHAPTER_PROGRESS)
    private fun Notification.text(key: String) = extras.getCharSequence(key)?.toString()
    private fun Notification.actions() = actions.map { it.title.toString() }

    /** Value and length of the bar, whichever way it is drawn. */
    private fun Notification.bar(): Pair<Int, Int> {
        if (Build.VERSION.SDK_INT < 36) return extras.getInt(Notification.EXTRA_PROGRESS) to extras.getInt(Notification.EXTRA_PROGRESS_MAX)
        val style = Notification.Builder.recoverBuilder(app, this).style as Notification.ProgressStyle
        return style.progress to style.progressSegments.sumOf { it.length }
    }

    private fun Notification.parts() = (Notification.Builder.recoverBuilder(app, this).style as Notification.ProgressStyle).progressSegments.size

    @Test
    fun `one bar covers the whole queue`() {
        show(DownloadProgress.of(listOf(download(10, Download.State.DOWNLOADING, ready = 5, pages = 20)) + waiting(2), finished = 1))
        val shown = progress!!
        assertEquals("Title 1 - Ch.10", shown.text(Notification.EXTRA_TITLE))
        assertEquals("1 of 4 done, page 5 of 20", shown.text(Notification.EXTRA_TEXT))
        assertEquals(125 to 400, shown.bar())
        if (Build.VERSION.SDK_INT >= 36) assertEquals(4, shown.parts())
        assertTrue(shown.flags and Notification.FLAG_ONGOING_EVENT != 0)
        assertEquals(listOf("Pause", "Show entry"), shown.actions())
    }

    @Test
    fun `a single chapter has no count, a long queue no parts`() {
        show(DownloadProgress.of(listOf(download(10, Download.State.DOWNLOADING, ready = 5, pages = 20)), finished = 0))
        assertEquals("Downloading (5/20)", progress!!.text(Notification.EXTRA_TEXT))
        assertEquals(25 to 100, progress!!.bar())

        show(DownloadProgress.of(listOf(download(10, Download.State.DOWNLOADING, ready = 10, pages = 20)) + waiting(299), finished = 0))
        assertEquals(50 to 30_000, progress!!.bar())
        if (Build.VERSION.SDK_INT >= 36) assertEquals(1, progress!!.parts())
    }

    @Test
    fun `nothing is named when notifications hide their content`() {
        hidden.set(true)
        show(DownloadProgress.of(listOf(download(10, Download.State.DOWNLOADING, ready = 5, pages = 20)) + waiting(2), finished = 1))
        assertEquals("1 of 4 done, page 5 of 20", progress!!.text(Notification.EXTRA_TITLE))
        assertNull(progress!!.text(Notification.EXTRA_TEXT))
    }

    @Test
    fun `the button leads to the title that is shown`() {
        fun target() = shadowOf(progress!!.actions[1].actionIntent).savedIntent.getIntExtra("notificationId", 0)
        show(DownloadProgress.of(listOf(download(10, Download.State.DOWNLOADING, 1, 2)), 0))
        assertEquals(1, target())
        show(DownloadProgress.of(listOf(download(20, Download.State.DOWNLOADING, 1, 2)), 1))
        assertEquals(2, target())
    }

    @Test
    fun `a pause leaves one notification without a bar`() {
        show(DownloadProgress.of(listOf(download(10, Download.State.DOWNLOADING, 1, 2)) + waiting(1), 0))
        notifier.onPaused()
        show(null)
        assertNull(progress)
        val paused = shown(Notifications.ID_DOWNLOAD_CHAPTER_PAUSED)!!
        assertEquals("Paused", paused.text(Notification.EXTRA_TITLE))
        assertNull(paused.text(Notification.EXTRA_TEMPLATE))
        assertEquals(0, paused.extras.getInt(Notification.EXTRA_PROGRESS_MAX))
        assertEquals(listOf("Resume", "Cancel all"), paused.actions())
        assertFalse(paused.flags and Notification.FLAG_ONGOING_EVENT != 0)
    }

    @Test
    fun `the first notification of a job already knows the queue`() {
        val first = notifier.progressNotification(DownloadProgress.of(waiting(3), 0))
        assertEquals("Title 10 - Ch.100", first.text(Notification.EXTRA_TITLE))
        assertTrue(first.extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE))
        assertEquals("0 of 3 done", first.text(Notification.EXTRA_TEXT))
        assertEquals("Downloader", notifier.progressNotification(null).text(Notification.EXTRA_TITLE))
    }
}
