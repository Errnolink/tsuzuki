package dev.errnolink.tsuzuki.sync

import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.backup.create.creators.PreferenceBackupCreator
import eu.kanade.tachiyomi.data.sync.SyncManager
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore.InMemoryPreference
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore

class HubIdentityTest {
    private val entries = mutableMapOf<String, Preference<*>>()
    @Suppress("UNCHECKED_CAST")
    private fun <T> pref(key: String, default: T): Preference<T> =
        entries.getOrPut(key) { InMemoryPreference(key, null, default) } as Preference<T>

    private val store = mockk<PreferenceStore> {
        every { getString(any(), any()) } answers { pref<String>(firstArg(), secondArg()) }
        every { getLong(any(), any()) } answers { pref<Long>(firstArg(), secondArg()) }
        every { getBoolean(any(), any()) } answers { pref<Boolean>(firstArg(), secondArg()) }
        every { getInt(any(), any()) } answers { pref<Int>(firstArg(), secondArg()) }
        every { getStringSet(any(), any()) } answers { pref<Set<String>>(firstArg(), secondArg()) }
        every { getAll() } answers { entries.filterValues { it.isSet() }.mapValues { it.value.get() } }
    }

    @Test
    fun `an old QR without a name is a LAN pairing but a plain server remains a server`() {
        pref("sync_paired_pc_name", "").set("")
        pref("connection_sync_client_host", "").set("http://192.168.1.2:10000")
        val prefs = SyncPreferences(store)
        prefs.syncService().set(SyncManager.SyncService.SYNCYOMI.value)
        assertTrue(prefs.isPairedHub())
        prefs.configureServer("https://example.org", "server-key")
        assertTrue(!SyncPreferences(store).isPairedHub())
    }

    @Test
    fun `only an address on the local network can be a paired PC`() {
        val prefs = SyncPreferences(store)
        prefs.syncService().set(SyncManager.SyncService.SYNCYOMI.value)
        // A PC names itself in its answer, however it was reached.
        fun answersAt(address: String): Boolean {
            prefs.configureServer(address, "key")
            prefs.rememberHub("a".repeat(32), address)
            return prefs.isPairedHub()
        }
        for (address in listOf("http://my-pc:8282", "http://100.101.102.103:8282", "https://hub.example.org", "http://8.8.8.8", "http://[fe80::1]:80")) {
            assertTrue(!answersAt(address), address)
            assertEquals("a".repeat(32), prefs.hubId.get())
        }
        for (address in listOf("http://192.168.1.5:10001", "http://10.0.0.2:1", "http://172.20.0.2:1")) assertTrue(answersAt(address), address)
        // The mark an earlier build left on such a server no longer stops it.
        prefs.configureServer("http://my-pc:8282", "key")
        prefs.paired.set(true)
        assertTrue(!prefs.isPairedHub())
    }

    @Test
    fun `legacy cursor migrates on first contact, survives DHCP, resets for a different hub`() {
        val host = "http://192.168.1.2:10000"
        val other = "http://192.168.1.3:10001"
        pref("connection_sync_client_host", "").set(host)
        pref("connection_sync_client_api_key", "").set("test-key")
        pref("sync_paired_pc_name", "").set("Old PC")
        val prefs = SyncPreferences(store)
        prefs.syncService().set(SyncManager.SyncService.SYNCYOMI.value)
        assertTrue(prefs.isPairedHub())
        assertEquals(host, prefs.clientHost().get())
        assertEquals("test-key", prefs.clientAPIKey().get())
        prefs.prepareSyncIdentity()
        prefs.syncCursor().set(42L)
        prefs.rememberHub("a".repeat(32), host)
        assertEquals(42L, prefs.syncCursor().get())
        prefs.rememberHub("a".repeat(32), other)
        val reopened = SyncPreferences(store)
        reopened.prepareSyncIdentity()
        assertEquals(other, reopened.clientHost().get())
        assertEquals(42L, reopened.syncCursor().get())
        val backup = PreferenceBackupCreator(mockk(), store).createApp(includePrivatePreferences = true)
        // Which service syncs, and with what, belongs to this device.
        assertEquals(emptyList<String>(), backup.map { it.key })
        reopened.rememberHub("b".repeat(32), other)
        assertEquals(0L, reopened.syncCursor().get())
        assertTrue(reopened.fullSyncRequested().get())
    }
}
