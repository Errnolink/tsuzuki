package dev.errnolink.tsuzuki.data.track

import android.app.Application
import eu.kanade.tachiyomi.data.track.Tracker
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.data.track.comick.ComickMissingScopesException
import eu.kanade.tachiyomi.data.track.mangabaka.MangaBakaApi
import eu.kanade.tachiyomi.network.HttpException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.MR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.IOException
import java.util.concurrent.atomic.AtomicReference

/**
 * Finishes a sign-in when a tracker's site sends the reader back. It runs on its own, not in the activity that got the
 * callback, so turning the phone or a second callback does not break it off; [trackerLogin] ends it after 20 seconds.
 */
class TrackerCallback(
    private val trackers: TrackerManager,
    private val sessions: TrackerOAuth,
    private val app: Application,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {
    /** [takeMessage] gives the error once, also when two activities wait for the same sign-in. */
    class Outcome(message: String?) {
        private val message = AtomicReference(message)
        fun takeMessage(): String? = message.getAndSet(null)
    }

    private class Run(val host: String, val state: String, val outcome: Deferred<Outcome>)

    private var last: Run? = null

    suspend fun handle(host: String?, data: Map<String, String?>): Outcome {
        val state = data["state"]
        if (host == null || state.isNullOrBlank()) return finish(host, data)
        val run = synchronized(this) {
            last?.takeIf { it.host == host && it.state == state }
                ?: Run(host, state, scope.async { finish(host, data) }).also { last = it }
        }
        return run.outcome.await()
    }

    private suspend fun finish(host: String?, data: Map<String, String?>): Outcome {
        val tracker = when (host) {
            "anilist-auth" -> trackers.aniList
            "bangumi-auth" -> trackers.bangumi
            "comick-auth" -> trackers.comick
            MangaBakaApi.HOST -> trackers.mangaBaka
            "myanimelist-auth" -> trackers.myAnimeList
            "shikimori-auth" -> trackers.shikimori
            else -> null
        }
        if (host == null || tracker == null) return Outcome(app.stringResource(MR.strings.tsuzuki_tracker_login_failed))
        if (host == MangaBakaApi.HOST && data["iss"].let { it != null && it != MangaBakaApi.ISSUER }) {
            return Outcome(app.stringResource(MR.strings.tsuzuki_tracker_login_failed))
        }
        val session = sessions.consume(host, data["state"])
        if (data["error"] != null) return Outcome(app.stringResource(MR.strings.tsuzuki_tracker_login_cancelled))
        if (session == null) {
            // Android may show a finished callback again, for example from the list of recent apps.
            val repeated = sessions.wasUsed(host, data["state"]) && tracker.isLoggedIn && !TrackerSignIn.isNeeded(tracker)
            return Outcome(if (repeated) null else app.stringResource(MR.strings.tsuzuki_tracker_login_stale))
        }
        val code = data[if (host == "anilist-auth") "access_token" else "code"]?.takeIf { it.isNotBlank() }
            ?: return Outcome(app.stringResource(MR.strings.tsuzuki_tracker_login_cancelled))
        return try {
            trackerLogin { tracker.login(session.verifier, code) }
            TrackerSignIn.done(tracker)
            Outcome(null)
        } catch (e: Exception) {
            // The network layer wraps what an interceptor throws in an error of its own.
            Outcome(explain(tracker, generateSequence<Throwable>(e) { it.cause }.firstOrNull { it is TrackerException } ?: e))
        }
    }

    /** Never the text of an unknown error: it can hold a piece of the site's answer. */
    private fun explain(tracker: Tracker, e: Throwable): String = when (e) {
        is TimeoutCancellationException -> app.stringResource(MR.strings.tsuzuki_tracker_login_timeout)
        is HttpException -> app.stringResource(MR.strings.tsuzuki_tracker_login_refused, tracker.name, e.code)
        is TrackerSignInNeeded -> app.stringResource(MR.strings.tsuzuki_tracker_login_failed)
        is TrackerException, is ComickMissingScopesException -> e.message!!
        is IOException -> app.stringResource(MR.strings.tsuzuki_tracker_login_offline, tracker.name)
        else -> app.stringResource(MR.strings.tsuzuki_tracker_login_failed)
    }

    companion object {
        val instance: TrackerCallback by lazy { TrackerCallback(Injekt.get(), TrackerOAuth.instance, Injekt.get()) }
    }
}
