package dev.errnolink.tsuzuki.data.backup

import dev.errnolink.tsuzuki.extension.MutableTestPreferenceStore
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.BooleanPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.IntPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.StringPreferenceValue
import eu.kanade.tachiyomi.data.backup.restore.restorers.PreferenceRestorer
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.Preference

class ProtectedPreferencesTest {
    @Test
    fun `a hand restored tracker login returns without changing the download password or encryption choice`() = runBlocking {
        val store = MutableTestPreferenceStore()
        val token = Preference.privateKey("track_token_2")
        val encrypt = Preference.privateKey("password_protect_downloads")
        val password = Preference.privateKey("cbz_password")
        PreferenceRestorer(mockk(), mockk(), store).restorePreferences(
            listOf(
                BackupPreference(token, StringPreferenceValue("imported")),
                BackupPreference(encrypt, BooleanPreferenceValue(true)),
                BackupPreference(password, StringPreferenceValue("foreign")),
            ),
            store,
        )
        assertEquals(mapOf(token to "imported"), store.getAll())
        assertEquals(true, BackupPreferencePolicy.localOnly(encrypt))
        assertEquals(true, BackupPreferencePolicy.localOnly(password))
    }

    @Test
    fun `ordinary settings return without changing lock, credentials, sync or network policy`() = runBlocking {
        val store = MutableTestPreferenceStore()
        store.getBoolean("use_biometric_lock").set(true)
        store.getString("secure_screen_v2").set("ALWAYS")
        store.getString(Preference.privateKey("login")).set("local")
        val before = store.getAll()
        PreferenceRestorer(mockk(), mockk(), store).restorePreferences(
            listOf(
                BackupPreference("use_biometric_lock", BooleanPreferenceValue(false)),
                BackupPreference("secure_screen_v2", StringPreferenceValue("NEVER")),
                BackupPreference("hide_notification_content", BooleanPreferenceValue(false)),
                BackupPreference("biometric_days", IntPreferenceValue(0)),
                BackupPreference("lock_app_after", IntPreferenceValue(100)),
                BackupPreference(Preference.privateKey("login"), StringPreferenceValue("remote")),
                BackupPreference("connection_sync_client_host", StringPreferenceValue("https://untrusted.invalid")),
                BackupPreference("connection_sync_client_api_key", StringPreferenceValue("foreign")),
                BackupPreference("sync_interval", IntPreferenceValue(15)),
                BackupPreference("sync_service", IntPreferenceValue(1)),
                BackupPreference("sync_privateSettings", BooleanPreferenceValue(true)),
                BackupPreference("doh_provider", IntPreferenceValue(2)),
                BackupPreference("extension_installer", IntPreferenceValue(2)),
                BackupPreference("default_user_agent", StringPreferenceValue("foreign")),
                BackupPreference("data_saver_server", StringPreferenceValue("https://untrusted.invalid")),
                BackupPreference("eh_enable_source_blacklist", BooleanPreferenceValue(false)),
                BackupPreference("reader_theme", IntPreferenceValue(2)),
            ),
            store,
        )
        val sync = SyncPreferences(store)
        assertFalse(sync.isSyncEnabled())
        assertFalse(sync.clientHost().isSet())
        assertEquals(before + ("reader_theme" to 2), store.getAll())
    }
}
