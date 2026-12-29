package dev.errnolink.tsuzuki.data.track

import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import tachiyomi.core.common.preference.Preference

private val loginKeys = listOf(
    "pref_mangasync_username_",
    "pref_mangasync_password_",
    "pref_tracker_auth_expired_",
    "track_display_username_",
    "track_token_",
).map { Preference.privateKey(it) }

/** Komga, Kavita and Suwayomi: "user" and "pass" only say that they are on. */
private val withoutAccount = setOf("6", "8", "9")

/** Only account-bearing tracker preferences are eligible for an explicit file transfer. */
internal fun isTrackerLogin(key: String): Boolean = loginKeys.any { prefix ->
    key.startsWith(prefix) && key.removePrefix(prefix).let { it.toLongOrNull() != null && it !in withoutAccount }
}

/**
 * A tracker login belongs to one device: a site takes back a refresh token once it is used, so a second device with the
 * same one signs both out. It stays out of a sync in both directions, and as a whole: a name without its token, or
 * beside another person's token, would be wrong.
 */
fun List<BackupPreference>.withoutTrackerLogins(): List<BackupPreference> = filterNot { preference ->
    loginKeys.any { preference.key.startsWith(it) && preference.key.removePrefix(it) !in withoutAccount } ||
        preference.key.startsWith(OLD_PENDING_SIGN_IN)
}

/** Where sign-ins under way were kept before they moved out of reach of backups. */
internal val OLD_PENDING_SIGN_IN = Preference.privateKey("tracker_oauth_pending_")
