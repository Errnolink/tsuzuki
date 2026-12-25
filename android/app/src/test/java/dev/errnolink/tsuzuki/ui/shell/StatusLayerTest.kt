package dev.errnolink.tsuzuki.ui.shell

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class StatusLayerTest {

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a two hundred millisecond run never shows`() = runTest {
        val running = MutableStateFlow(false)
        val seen = mutableListOf<Boolean>()
        val collector = launch { running.steadily().collect { seen.add(it) } }
        runCurrent()
        running.value = true
        advanceTimeBy(200)
        running.value = false
        advanceTimeBy(1000)
        runCurrent()
        assertTrue(seen.none { it })
        collector.cancel()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a four hundred millisecond run shows from three hundred to nine hundred`() = runTest {
        val running = MutableStateFlow(false)
        val seen = mutableListOf<Boolean>()
        val collector = launch { running.steadily().collect { seen.add(it) } }
        runCurrent()
        running.value = true
        advanceTimeBy(299)
        runCurrent()
        assertFalse(seen.isNotEmpty())
        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf(true), seen)
        advanceTimeBy(100)
        running.value = false
        runCurrent()
        assertEquals(listOf(true), seen)
        advanceTimeBy(499)
        runCurrent()
        assertEquals(listOf(true), seen)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf(true, false), seen)
        collector.cancel()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a five second run hides immediately when it stops`() = runTest {
        val running = MutableStateFlow(false)
        val seen = mutableListOf<Boolean>()
        val collector = launch { running.steadily().collect { seen.add(it) } }
        runCurrent()
        running.value = true
        advanceTimeBy(3000)
        runCurrent()
        assertEquals(listOf(true), seen)
        running.value = false
        runCurrent()
        assertEquals(listOf(true, false), seen)
        collector.cancel()
    }
}