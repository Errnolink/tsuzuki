package dev.errnolink.tsuzuki.data.backup

import dev.errnolink.tsuzuki.extension.MutableTestPreferenceStore
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.backup.create.creators.PreferenceBackupCreator
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.StringPreferenceValue
import eu.kanade.tachiyomi.data.backup.restore.restorers.PreferenceRestorer
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class WebDavPreferencesTest {
    private val store = MutableTestPreferenceStore()
    private val old = mapOf("url" to "https://dav.invalid", "username" to "reader", "password" to "local", "folder" to "books")

    @Test
    fun `the 0_4_2 account stays on the device before and after opening sync settings`() {
        old.forEach { (key, value) -> store.getString("connection_webdav_$key").set(value) }
        store.getString("language").set("en")
        val creator = PreferenceBackupCreator(mockk(), store)
        assertEquals(listOf("language"), creator.createApp(false).map { it.key })
        val prefs = SyncPreferences(store)
        assertEquals(old.values.toList(), listOf(prefs.webDavUrl(), prefs.webDavUsername(), prefs.webDavPassword(), prefs.webDavFolder()).map { it.get() })
        assertEquals(listOf("language"), creator.createApp(true).map { it.key })
        assertEquals("local", SyncPreferences(store).webDavPassword().get())
    }

    @Test
    fun `an old backup cannot replace the local WebDAV account`() = runBlocking {
        val prefs = SyncPreferences(store)
        prefs.webDavPassword().set("mine")
        PreferenceRestorer(mockk(), mockk(), store).restorePreferences(
            old.keys.map { BackupPreference("connection_webdav_$it", StringPreferenceValue("foreign")) },
            store,
        )
        val restored = SyncPreferences(store)
        assertEquals("mine", restored.webDavPassword().get())
        assertEquals("", restored.webDavUrl().get())
    }
}
