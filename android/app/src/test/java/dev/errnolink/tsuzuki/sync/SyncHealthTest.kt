package dev.errnolink.tsuzuki.sync

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.Preference
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class SyncHealthTest {
    private val phone = mutableMapOf<String, Preference<*>>()
    private val prefs = testSyncPreferences(phone)
    private val health = SyncHealth(prefs)
    private val shown get() = testSyncPreferences(phone).syncTrouble.get()

    @AfterEach fun clear() = SyncActivity.idle()

    @Test
    fun `a PC that is off or away stays silent however often it is asked`() {
        val away = listOf(
            ConnectException("refused"), SocketTimeoutException("timeout"), UnknownHostException("my-pc"), IOException("unexpected end of stream"),
            Exception("Failed to refresh", UnknownHostException("oauth2.googleapis.com")),
        )
        repeat(20) { away.forEach { health.failed(it, answered = false); health.probeFailed(it, announced = true) } }
        // Something else that answers at the PC's old address, in another home
        repeat(20) { health.probeFailed(IllegalStateException("Hub discovery failed (HTTP 404)"), announced = false) }
        assertEquals("", shown)
        assertEquals(0, prefs.syncFailures.get())
    }

    @Test
    fun `a refused key shows at the second failure, also when the app was closed in between`() {
        assertFalse(health.failed(SyncRefused("401"), answered = true))
        assertEquals("", shown)
        assertTrue(SyncHealth(testSyncPreferences(phone)).failed(SyncRefused("401"), answered = true))
        assertEquals(SyncTrouble.Refused.name, shown)
        health.succeeded()
        assertEquals("", shown)
        assertFalse(health.failed(SyncRefused("401"), answered = true))
    }

    @Test
    fun `a PC announced nearby that refuses the key shows, and new settings start afresh`() {
        repeat(2) { health.probeFailed(SyncRefused("proof"), announced = true) }
        assertEquals(SyncTrouble.Refused.name, shown)
        prefs.configureServer("http://192.168.1.5:10001", "new key", "PC")
        assertEquals("", shown)
    }

    @Test
    fun `syncs that break off after the PC answered show at the third, unless the phone left`() = runTest {
        val seen = HubContact("wifi", "local", "id", "instance", 30L, true, 10_000L)
        suspend fun breaksOff(left: Boolean) =
            SyncFailurePolicy.report(IOException("reset"), false, seen, HubGate { 0L }, health, left = left) { error("a notification") }
        repeat(5) { breaksOff(left = true) }
        repeat(2) { breaksOff(left = false) }
        assertEquals("", shown)
        assertEquals(SyncActivity.Idle, SyncActivity.state.value)
        breaksOff(left = false)
        assertEquals(SyncTrouble.Dropped.name, shown)
        assertEquals(SyncActivity.Failed("reset", false), SyncActivity.state.value)
    }
}
