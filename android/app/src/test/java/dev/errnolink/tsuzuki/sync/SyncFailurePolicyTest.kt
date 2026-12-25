package dev.errnolink.tsuzuki.sync

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException

class SyncFailurePolicyTest {
    @AfterEach fun clear() = SyncActivity.idle()

    @Test
    fun `manual failures notify and identify the initiator, background failures never notify`() = runTest {
        val notices = mutableListOf<String?>()
        val gate = HubGate { 0L }
        val health = SyncHealth(testSyncPreferences())
        for (e in listOf(IOException("connection refused"), IllegalStateException("HTTP 401"))) {
            SyncFailurePolicy.report(e, false, null, gate, health) { notices.add(it) }
            assertEquals(SyncActivity.Failed(e.message!!, false), SyncActivity.state.value)
            SyncFailurePolicy.report(e, true, null, gate, health) { notices.add(it) }
            assertEquals(SyncActivity.Failed(e.message!!, true), SyncActivity.state.value)
        }
        assertEquals(listOf("connection refused", "HTTP 401"), notices)
    }

    @Test
    fun `a partial automatic restore is immediately failed even on first contact and remains silent`() = runTest {
        val seen = HubContact("wifi", "local", "id", "instance", 30L, true, 10_000L)
        SyncActivity.start(false)
        SyncFailurePolicy.report(SyncRestoreFailure(IOException("restore failed")), false, seen, HubGate { 0 }, SyncHealth(testSyncPreferences())) {
            error("automatic restore posted a notification")
        }
        assertEquals(SyncActivity.Failed("restore failed", false), SyncActivity.state.value)
    }

    @Test
    fun `manual and background completion preserve their origin and timestamp`() {
        for (manual in listOf(true, false)) {
            val start = System.currentTimeMillis()
            SyncActivity.start(manual)
            assertEquals(SyncActivity.Working(manual), SyncActivity.state.value)
            SyncActivity.done(manual)
            val done = SyncActivity.state.value as SyncActivity.Done
            assertEquals(manual, done.userStarted)
            assertTrue(done.at >= start)
        }
    }
}
