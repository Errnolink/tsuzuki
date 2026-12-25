package eu.kanade.tachiyomi.data.download

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.graphics.BitmapFactory
import android.os.Build
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import dev.errnolink.tsuzuki.data.download.DownloadProgress
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.core.security.SecurityPreferences
import eu.kanade.tachiyomi.data.notification.NotificationHandler
import eu.kanade.tachiyomi.data.notification.NotificationReceiver
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.util.lang.chop
import eu.kanade.tachiyomi.util.system.cancelNotification
import eu.kanade.tachiyomi.util.system.notificationBuilder
import eu.kanade.tachiyomi.util.system.notify
import java.util.regex.Pattern
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.MR
import uy.kohesive.injekt.injectLazy

/**
 * DownloadNotifier is used to show notifications when downloading one or multiple chapters.
 *
 * @param context context of application
 */
internal class DownloadNotifier(private val context: Context) {

    private val preferences: SecurityPreferences by injectLazy()

    private val progressNotificationBuilder by lazy {
        context.notificationBuilder(Notifications.CHANNEL_DOWNLOADER_PROGRESS) {
            setColor(ContextCompat.getColor(context, R.color.ic_launcher))
            setLargeIcon(BitmapFactory.decodeResource(context.resources, R.drawable.tsuzuki))
            setAutoCancel(false)
            setOnlyAlertOnce(true)
        }
    }

    private val errorNotificationBuilder by lazy {
        context.notificationBuilder(Notifications.CHANNEL_DOWNLOADER_ERROR) {
            setColor(ContextCompat.getColor(context, R.color.ic_launcher))
            setLargeIcon(BitmapFactory.decodeResource(context.resources, R.drawable.tsuzuki))
            setAutoCancel(false)
        }
    }

    /** Tsuzuki: the title the buttons of the progress notification lead to. Null while they are to be set. */
    private var shownManga: Long? = null

    /**
     * Shows a notification from this builder.
     *
     * @param id the id of the notification.
     */
    private fun NotificationCompat.Builder.show(id: Int) {
        context.notify(id, build())
    }

    /**
     * Dismiss the downloader's progress and paused notifications. Error notifications use a
     * different id, so those can only be dismissed by the user.
     */
    fun dismissProgress() {
        context.cancelNotification(Notifications.ID_DOWNLOAD_CHAPTER_PROGRESS)
        // KMK -->
        context.cancelNotification(Notifications.ID_DOWNLOAD_CHAPTER_PAUSED)
    }

    /**
     * Dismiss the pause notification. Called when resuming downloads.
     */
    fun dismissPaused() {
        context.cancelNotification(Notifications.ID_DOWNLOAD_CHAPTER_PAUSED)
        // KMK <--
    }

    private var lastProgressNotificationTime = 0L

    // Tsuzuki -->
    /**
     * Shows how far the queue is.
     *
     * @param progress asked for in here, so a page that ends late finds the downloads paused and brings nothing back.
     * @param now whether to show it even when the last one was a moment ago.
     */
    // Pages report their progress from several threads, and they share the builder
    @Synchronized
    fun onProgressChange(now: Boolean, progress: () -> DownloadProgress?) {
        val time = SystemClock.elapsedRealtime()
        if (!now && time - lastProgressNotificationTime < PROGRESS_NOTIFICATION_INTERVAL_MS) return
        val state = progress() ?: return
        lastProgressNotificationTime = time
        context.notify(Notifications.ID_DOWNLOAD_CHAPTER_PROGRESS, progressNotification(state))
    }

    /** The notification of the running downloads. Also the one a job shows when it begins, when [state] can be null. */
    @Synchronized
    fun progressNotification(state: DownloadProgress?): Notification = with(progressNotificationBuilder) {
        val download = state?.current
        val manga = download?.manga?.id ?: NO_MANGA
        if (shownManga != manga) {
            shownManga = manga
            setSmallIcon(android.R.drawable.stat_sys_download)
            clearActions()
            // Open download manager when clicked
            setContentIntent(NotificationHandler.openDownloadManagerPendingActivity(context))
            // Pause action
            addAction(
                R.drawable.ic_pause_24dp,
                context.stringResource(MR.strings.action_pause),
                NotificationReceiver.pauseDownloadsPendingBroadcast(context),
            )
            if (download != null) {
                addAction(
                    R.drawable.ic_book_24dp,
                    context.stringResource(MR.strings.action_show_manga),
                    NotificationReceiver.openEntryPendingActivity(context, manga),
                )
            }
        }

        val pages = download?.pages?.size
        val text = when {
            state == null -> null
            state.total == 1 && pages == null -> null
            state.total == 1 -> context.stringResource(MR.strings.chapter_downloading_progress, state.current.downloadedImages, pages!!)
            pages == null -> context.stringResource(MR.strings.tsuzuki_download_count, state.finished, state.total)
            else -> context.stringResource(
                MR.strings.tsuzuki_download_count_page,
                state.finished,
                state.total,
                state.current.downloadedImages,
                pages,
            )
        }
        if (download == null || preferences.hideNotificationContent().get()) {
            setContentTitle(text ?: context.stringResource(MR.strings.download_notifier_downloader_title))
            setContentText(null)
        } else {
            val title = download.manga.title.chop(15)
            val quotedTitle = Pattern.quote(title)
            val chapter = download.chapter.name.replaceFirst(
                "$quotedTitle[\\s]*[-]*[\\s]*".toRegex(RegexOption.IGNORE_CASE),
                "",
            )
            setContentTitle("$title - $chapter".chop(30))
            setContentText(text)
        }
        // The time only says "now" and takes the room of the title
        setShowWhen(false)
        showBar(state)
        setOngoing(true)
        build()
    }

    /** One bar for the whole queue. Android 16 draws a part for every chapter while they are few enough to count. */
    private fun NotificationCompat.Builder.showBar(state: DownloadProgress?) {
        val unknown = state == null || (state.value == 0 && state.current.pages == null)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.BAKLAVA) {
            setProgress(state?.max ?: 0, state?.value ?: 0, unknown)
            return
        }
        val style = NotificationCompat.ProgressStyle().setProgressIndeterminate(unknown)
        if (state != null) {
            val parts = if (state.total <= MAX_PARTS) state.total else 1
            repeat(parts) { style.addProgressSegment(NotificationCompat.ProgressStyle.Segment(state.max / parts)) }
            style.setProgress(state.value)
        }
        setStyle(style)
    }
    // Tsuzuki <--

    /**
     * Show notification when download is paused.
     */
    @Synchronized
    fun onPaused() {
        // Tsuzuki: a page that ended late may have shown it once more
        context.cancelNotification(Notifications.ID_DOWNLOAD_CHAPTER_PROGRESS)
        with(progressNotificationBuilder) {
            setStyle(null)
            setShowWhen(true)
            setContentTitle(context.stringResource(MR.strings.chapter_paused))
            setContentText(context.stringResource(MR.strings.download_notifier_download_paused))
            setSmallIcon(R.drawable.ic_pause_24dp)
            setProgress(0, 0, false)
            setOngoing(false)
            clearActions()
            // Open download manager when clicked
            setContentIntent(NotificationHandler.openDownloadManagerPendingActivity(context))
            // Resume action
            addAction(
                R.drawable.ic_play_arrow_24dp,
                context.stringResource(MR.strings.action_resume),
                NotificationReceiver.resumeDownloadsPendingBroadcast(context),
            )
            // Clear action
            addAction(
                R.drawable.ic_close_24dp,
                context.stringResource(MR.strings.action_cancel_all),
                NotificationReceiver.clearDownloadsPendingBroadcast(context),
            )

            // KMK -->
            show(Notifications.ID_DOWNLOAD_CHAPTER_PAUSED)
            // KMK <--
        }

        // Reset initial values
        shownManga = null
    }

    // Tsuzuki -->
    /** The downloads go on by themselves when there is network. */
    @Synchronized
    fun onWaiting(reason: String): Notification {
        val waiting = context.notificationBuilder(Notifications.CHANNEL_DOWNLOADER_PROGRESS) {
            setContentTitle(context.stringResource(MR.strings.chapter_paused))
            setContentText(reason)
            setStyle(NotificationCompat.BigTextStyle().bigText(reason))
            setSmallIcon(R.drawable.ic_pause_24dp)
            setColor(ContextCompat.getColor(context, R.color.ic_launcher))
            setLargeIcon(BitmapFactory.decodeResource(context.resources, R.drawable.tsuzuki))
            setOnlyAlertOnce(true)
            setContentIntent(NotificationHandler.openDownloadManagerPendingActivity(context))
            addAction(
                R.drawable.ic_close_24dp,
                context.stringResource(MR.strings.action_cancel_all),
                NotificationReceiver.clearDownloadsPendingBroadcast(context),
            )
        }.build()
        context.notify(Notifications.ID_DOWNLOAD_CHAPTER_PAUSED, waiting)
        return waiting
    }
    // Tsuzuki <--

    /**
     * Resets the state once downloads are completed.
     */
    @Synchronized
    fun onComplete() {
        dismissProgress()

        // Reset states to default
        shownManga = null
    }

    /**
     * Called when the downloader receives a warning.
     *
     * @param reason the text to show.
     * @param timeout duration after which to automatically dismiss the notification.
     * @param mangaId the id of the entry being warned about
     * Only works on Android 8+.
     */
    fun onWarning(reason: String, timeout: Long? = null, contentIntent: PendingIntent? = null, mangaId: Long? = null) {
        with(errorNotificationBuilder) {
            setContentTitle(context.stringResource(MR.strings.download_notifier_downloader_title))
            setStyle(NotificationCompat.BigTextStyle().bigText(reason))
            setSmallIcon(R.drawable.ic_warning_white_24dp)
            setAutoCancel(true)
            clearActions()
            setContentIntent(NotificationHandler.openDownloadManagerPendingActivity(context))
            if (mangaId != null) {
                addAction(
                    R.drawable.ic_book_24dp,
                    context.stringResource(MR.strings.action_show_manga),
                    NotificationReceiver.openEntryPendingActivity(context, mangaId),
                )
            }
            setProgress(0, 0, false)
            timeout?.let { setTimeoutAfter(it) }
            contentIntent?.let { setContentIntent(it) }

            show(Notifications.ID_DOWNLOAD_CHAPTER_ERROR)
        }
    }

    /**
     * Called when the downloader receives an error. It's shown as a separate notification to avoid
     * being overwritten.
     *
     * @param error string containing error information.
     * @param chapter string containing chapter title.
     * @param mangaId the id of the entry that the error occurred on
     */
    fun onError(error: String? = null, chapter: String? = null, mangaTitle: String? = null, mangaId: Long? = null) {
        // Create notification
        with(errorNotificationBuilder) {
            setContentTitle(
                mangaTitle?.plus(": $chapter") ?: context.stringResource(MR.strings.download_notifier_downloader_title),
            )
            setContentText(error ?: context.stringResource(MR.strings.download_notifier_unknown_error))
            setSmallIcon(R.drawable.ic_warning_white_24dp)
            clearActions()
            setContentIntent(NotificationHandler.openDownloadManagerPendingActivity(context))
            if (mangaId != null) {
                addAction(
                    R.drawable.ic_book_24dp,
                    context.stringResource(MR.strings.action_show_manga),
                    NotificationReceiver.openEntryPendingActivity(context, mangaId),
                )
            }
            setProgress(0, 0, false)

            show(Notifications.ID_DOWNLOAD_CHAPTER_ERROR)
        }
    }
}

private const val PROGRESS_NOTIFICATION_INTERVAL_MS = 500L

/** More chapters than this are one part, since the gaps between them would take the bar's place. */
private const val MAX_PARTS = 12
private const val NO_MANGA = -1L
