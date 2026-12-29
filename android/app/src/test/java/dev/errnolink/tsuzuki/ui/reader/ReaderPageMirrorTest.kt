package dev.errnolink.tsuzuki.ui.reader

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ReaderPageMirrorTest {

    @Test
    fun `snapshot size scales down by four and rejects empty views`() {
        assertEquals(300 to 480, mirrorSnapshotSize(1200, 1920))
        assertEquals(1 to 1, mirrorSnapshotSize(2, 3))
        assertNull(mirrorSnapshotSize(0, 100))
        assertNull(mirrorSnapshotSize(100, -5))
    }

    @Test
    fun `very tall captures stay bounded and preserve the visible aspect ratio`() {
        val (width, height) = mirrorSnapshotSize(1600, 32000)!!
        assertTrue(height <= 1024)
        assertEquals(20.0, height.toDouble() / width, 0.5)
    }

    private val state = ReaderMirrorSnapshotState<String>()
    private val released = mutableListOf<String>()
    private fun finish(entry: String, success: Boolean = true) = state.complete(entry, success) { released += it }

    @Test
    fun `replacing a snapshot does not recycle pixels held by a recorded frame`() {
        assertTrue(state.request())
        assertFalse(finish("first"))
        assertEquals("first", state.displayed)
        assertTrue(state.request())
        finish("second")
        assertEquals("second", state.displayed)
        assertTrue(released.isEmpty())
    }

    @Test
    fun `failed capture keeps displayed snapshot and recycles candidate`() {
        state.request()
        finish("good")
        assertTrue(state.request())
        finish("bad", success = false)
        assertEquals("good", state.displayed)
        assertEquals(listOf("bad"), released)
    }

    @Test
    fun `disposing during an in-flight capture waits to recycle until callback completes`() {
        state.request()
        finish("old")
        assertTrue(state.request())
        state.dispose()
        assertTrue(released.isEmpty())
        assertNull(state.displayed)
        assertFalse(finish("inFlight"))
        assertNull(state.displayed)
        assertEquals(listOf("inFlight"), released)
        assertFalse(state.request())
    }

    @Test
    fun `changing page during capture discards the stale page and requests the latest one`() {
        assertTrue(state.request())
        assertFalse(state.request())
        assertFalse(state.request())
        assertTrue(finish("first"))
        assertNull(state.displayed)
        assertEquals(listOf("first"), released)
        assertTrue(state.request())
        assertFalse(finish("last"))
        assertEquals("last", state.displayed)
    }
}
