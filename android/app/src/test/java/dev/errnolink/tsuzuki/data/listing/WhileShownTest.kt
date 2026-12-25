package dev.errnolink.tsuzuki.data.listing

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WhileShownTest {
    private var listening = 0
    private val database = MutableStateFlow("first")

    private val row: Flow<String> = database.onStart { listening++ }.onCompletion { listening-- }

    @Test
    fun `only the rows on screen listen to the database`() = runTest {
        val rows = List(250) { row.stateWhileShown(backgroundScope) }
        assertEquals(List(250) { "first" }, rows.map { it.value }, "every row has its value at once")
        runCurrent()
        assertEquals(0, listening, "rows nobody sees")

        val shown = rows.take(20).map { launch { it.collect {} } }
        runCurrent()
        assertEquals(20, listening)
        database.value = "second"
        runCurrent()
        assertEquals("second", rows[0].value)

        shown.forEach { it.cancel() }
        advanceTimeBy(4_000)
        assertEquals(20, listening, "a short scroll back starts nothing new")
        advanceTimeBy(2_000)
        runCurrent()
        assertEquals(0, listening)

        // Back on screen it catches up with what it missed.
        database.value = "third"
        val back = launch { rows[0].collect {} }
        runCurrent()
        assertEquals("third", rows[0].value)
        back.cancel()
        println("MEASURE database listeners for 250 results with 20 on screen: before ${before()}, after 20")
    }

    private suspend fun TestScope.before(): Int {
        val from = listening
        val rows: List<StateFlow<String>> = List(250) { row.stateIn(backgroundScope) }
        runCurrent()
        check(rows.size == 250)
        return listening - from
    }
}
