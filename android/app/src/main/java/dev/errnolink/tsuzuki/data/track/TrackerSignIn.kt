package dev.errnolink.tsuzuki.data.track

import android.Manifest
import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import dev.icerock.moko.resources.StringResource
import eu.kanade.domain.track.service.DelayedTrackingUpdateJob
import eu.kanade.domain.track.service.TrackPreferences
import eu.kanade.domain.track.store.DelayedTrackingStore
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.data.track.Tracker
import eu.kanade.tachiyomi.ui.main.MainActivity
import eu.kanade.tachiyomi.util.system.notificationBuilder
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.flow.Flow
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.MR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** Remembers which tracker's site refused the login, and tells the reader once. */
internal object TrackerSignIn {
    private const val NOTIFICATION_ID = -7410

    /** Told in this run of the app about a login that only another build can renew. */
    private val told = mutableSetOf<Long>()

    private val preferences get() = Injekt.get<TrackPreferences>()

    fun isNeeded(tracker: Tracker): Boolean = preferences.trackAuthExpired(tracker).get()

    fun isNeededFlow(tracker: Tracker): Flow<Boolean> = preferences.trackAuthExpired(tracker).changes()

    fun notSignedIn(tracker: Tracker) = text(MR.strings.tsuzuki_tracker_not_signed_in, tracker)

    fun cancelled() = Injekt.get<Application>().stringResource(MR.strings.tsuzuki_tracker_login_cancelled)

    fun otherAccount(tracker: Tracker, name: String) = Injekt.get<Application>()
        .stringResource(MR.strings.tsuzuki_tracker_other_account, name, tracker.name, tracker.getDisplayUsername())

    fun needed(tracker: Tracker) = text(MR.strings.tsuzuki_tracker_sign_in_needed, tracker)

    @Synchronized
    fun require(tracker: Tracker) {
        val needed = preferences.trackAuthExpired(tracker)
        if (needed.get()) return
        needed.set(true)
        tell(tracker, needed(tracker))
    }

    /** The site did not refuse this login, so nothing is remembered: the next build may renew it. */
    @Synchronized
    fun cannotRenew(tracker: Tracker): String = text(MR.strings.tsuzuki_tracker_cannot_renew, tracker).also {
        if (told.add(tracker.id)) tell(tracker, it)
    }

    /** Progress that waited for this sign-in goes out now. */
    fun done(tracker: Tracker) {
        val app = Injekt.get<Application>()
        NotificationManagerCompat.from(app).cancel(tag(tracker), NOTIFICATION_ID)
        if (Injekt.get<DelayedTrackingStore>().getItems().isNotEmpty()) DelayedTrackingUpdateJob.setupTask(app)
    }

    private fun tell(tracker: Tracker, message: String) {
        val app = Injekt.get<Application>()
        val manager = NotificationManagerCompat.from(app)
        if (!app.mayNotify() || !manager.areNotificationsEnabled()) {
            ContextCompat.getMainExecutor(app).execute { app.toast(message) }
            return
        }
        val open = Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val notification = app.notificationBuilder(Notifications.CHANNEL_COMMON) {
            setSmallIcon(R.drawable.ic_tsuzuki)
            setContentTitle(tracker.name)
            setContentText(message)
            setStyle(NotificationCompat.BigTextStyle().bigText(message))
            setContentIntent(PendingIntent.getActivity(app, 0, open, PendingIntent.FLAG_IMMUTABLE))
            setAutoCancel(true)
        }.build()
        manager.notify(tag(tracker), NOTIFICATION_ID, notification)
    }

    private fun Context.mayNotify() = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun tag(tracker: Tracker) = "tracker-${tracker.id}"

    private fun text(message: StringResource, tracker: Tracker) = Injekt.get<Application>().stringResource(message, tracker.name)
}
