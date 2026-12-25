package dev.errnolink.tsuzuki.reader

import eu.kanade.tachiyomi.data.sync.models.SyncTriggerOptions
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ReaderSyncEventTest {
    @Test
    fun `leaving and backgrounding can be enabled independently`() {
        val pauseOnly = SyncTriggerOptions(syncOnReaderExit = false)
        val exitOnly = SyncTriggerOptions(syncOnReaderPause = false)
        assertTrue(ReaderSyncEvent.Pause.shouldSync(pauseOnly, false))
        assertFalse(ReaderSyncEvent.Exit.shouldSync(pauseOnly, false))
        assertFalse(ReaderSyncEvent.Pause.shouldSync(exitOnly, false))
        assertTrue(ReaderSyncEvent.Exit.shouldSync(exitOnly, false))
    }

    @Test
    fun `pending page change still drains with both lifecycle triggers off`() {
        val neither = SyncTriggerOptions(syncOnReaderPause = false, syncOnReaderExit = false)
        for (event in ReaderSyncEvent.entries) {
            assertFalse(event.shouldSync(neither, false))
            assertTrue(event.shouldSync(neither, true))
        }
    }
}
