package dev.errnolink.tsuzuki.reader

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore

class FlooredIntPreferenceTest {
    private val store = InMemoryPreferenceStore()

    @Test
    fun `a stored zero still launches one worker`() {
        val stored = store.getInt("eh_reader_threads", 2)
        stored.set(0)
        assertEquals(1, FlooredIntPreference(stored, 1).get())
    }

    @Test
    fun `the default and usable stored values pass through`() {
        val stored = store.getInt("eh_reader_threads", 2)
        assertEquals(2, FlooredIntPreference(stored, 1).get())
        stored.set(4)
        assertEquals(4, FlooredIntPreference(stored, 1).get())
    }

    @Test
    fun `change listeners see the same floored value as readers`() = runTest {
        val stored = store.getInt("eh_reader_threads", 2)
        stored.set(0)
        assertEquals(1, FlooredIntPreference(stored, 1).changes().first())
        stored.set(3)
        assertEquals(3, FlooredIntPreference(stored, 1).changes().first())
    }

    @Test
    fun `a zero write is stored as the floor`() {
        val stored = store.getInt("eh_reader_threads", 2)
        val floored = FlooredIntPreference(stored, 1)
        floored.set(0)
        assertEquals(1, stored.get())
        floored.set(3)
        assertEquals(3, stored.get())
    }
}
