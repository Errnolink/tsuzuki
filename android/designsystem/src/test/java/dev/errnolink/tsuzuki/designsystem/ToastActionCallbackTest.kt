package dev.errnolink.tsuzuki.designsystem

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ToastActionCallbackTest {

    @Test
    fun `action executes when invoked and onDismiss notifies at most once`() {
        val events = mutableListOf<String>()
        val state = ToastHostState()
        val handle = state.show(
            message = "Add to library?",
            action = ToastAction("Add") { events += "action" },
            onDismiss = { events += "dismiss" },
        )

        assertTrue(state.isLive(handle.id))
        assertEquals(emptyList<String>(), events)

        assertTrue(handle.performAction())
        // Second dismiss should be ignored without double-invoking onDismiss.
        handle.dismiss()

        assertEquals(listOf("action", "dismiss"), events)
    }
}
