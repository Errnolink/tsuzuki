package dev.errnolink.tsuzuki.data.backup

import eu.kanade.domain.sync.SyncPreferences
import tachiyomi.core.common.preference.Preference

internal object BackupPreferencePolicy {
    private val localKeys = setOf(
        SyncPreferences.PREF_SYNC_EXTENSIONS, SyncPreferences.PREF_SYNC_UNINSTALLS,
        SyncPreferences.PREF_SYNC_EXTENSION_INSTALL_CONSENT,
        "use_biometric_lock", "lock_app_after", "secure_screen_v2", "hide_notification_content",
        "encryption_type", "extension_installer", "extension_repos", "eh_enable_source_blacklist",
        "doh_provider", "default_user_agent", "data_saver_server", "redact_sensitive_headers",
        "password_protect_downloads", "cbz_password",
    )

    /** This device's own account, sync and security choices. */
    fun localOnly(key: String): Boolean {
        val name = key.removePrefix(Preference.privateKey(""))
        return Preference.isAppState(name) || name in localKeys ||
            name.startsWith("sync_") || name.startsWith("connection_sync_") || name.startsWith("biometric_") ||
            name.startsWith("connection_webdav_") || name.startsWith("webdav_") || name.startsWith("tracker_oauth_pending_")
    }
}
