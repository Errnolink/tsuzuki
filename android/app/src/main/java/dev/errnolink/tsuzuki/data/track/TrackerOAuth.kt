package dev.errnolink.tsuzuki.data.track

import android.net.Uri
import eu.kanade.tachiyomi.util.PkceUtil
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class TrackerOAuth private constructor(
    private val preferences: () -> PreferenceStore,
    private val now: () -> Long,
) {
    constructor(preferences: PreferenceStore, now: () -> Long = System::currentTimeMillis) : this({ preferences }, now)
    data class Session(val state: String, val verifier: String) {
        override fun toString() = "Session"
    }

    @Synchronized
    fun begin(host: String, verifier: String = ""): Session {
        val session = Session(PkceUtil.generateCodeVerifier(), verifier)
        preferences().getString(OLD_PENDING_SIGN_IN + host, "").delete()
        pending(host).set("${now()}|${session.state}|${session.verifier}")
        return session
    }

    @Synchronized
    fun consume(host: String, state: String?): Session? {
        val preference = pending(host)
        val fields = preference.get().split('|', limit = 3)
        val startedAt = fields.firstOrNull()?.toLongOrNull() ?: return null
        val age = now() - startedAt
        if (age !in 0..600_000 || fields.size != 3) {
            preference.delete()
            return null
        }
        if (state.isNullOrBlank() || fields[1] != state) return null
        // The state is worthless now. It stays to recognise a callback that comes twice.
        preference.set("$USED|$state")
        return Session(fields[1], fields[2])
    }

    internal fun consumeRedirect(host: String, redirect: String, uri: Uri): Session? {
        if (!uri.isHierarchical || uri.fragment != null || uri.toString().substringBefore('?') != redirect) return null
        return consume(host, uri.getQueryParameters("state").singleOrNull())
    }

    @Synchronized
    fun wasUsed(host: String, state: String?): Boolean = !state.isNullOrBlank() && pending(host).get() == "$USED|$state"

    private fun pending(host: String) = preferences().getString(
        // Of this device and of the next few minutes, so nothing for a backup or a sync
        Preference.appStateKey("tracker_oauth_pending_$host"),
        "",
    )

    companion object {
        private const val USED = "used"

        // Keep a single lock for simultaneous callbacks, but don't retain an earlier application store.
        val instance = TrackerOAuth({ Injekt.get<PreferenceStore>() }, System::currentTimeMillis)
    }
}
