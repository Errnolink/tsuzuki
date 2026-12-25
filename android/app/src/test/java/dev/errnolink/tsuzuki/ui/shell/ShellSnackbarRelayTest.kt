package dev.errnolink.tsuzuki.ui.shell

import androidx.compose.material3.SnackbarData
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarVisuals
import dev.errnolink.tsuzuki.designsystem.ToastHostState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ShellSnackbarRelayTest {

    private class RecordingSnackbarData(
        private val message: String,
        private val actionLabel: String?,
        val events: MutableList<String>,
    ) : SnackbarData {
        override val visuals: SnackbarVisuals = object : SnackbarVisuals {
            override val actionLabel: String? = this@RecordingSnackbarData.actionLabel
            override val duration: SnackbarDuration = SnackbarDuration.Short
            override val message: String = this@RecordingSnackbarData.message
            override val withDismissAction: Boolean = true
        }

        override fun dismiss() {
            events += "dismiss"
        }

        override fun performAction() {
            events += "performAction"
        }
    }

    @Test
    fun `relay keeps SnackbarData live until toast action or dismiss`() {
        val events = mutableListOf<String>()
        val toasts = ToastHostState()
        val data = RecordingSnackbarData("Add to library?", "Add", events)

        val handle = relaySnackbarData(data, toasts)
        // Previously MangaScreen called data.dismiss() immediately before toasts.show(), breaking "Add".
        assertEquals(emptyList<String>(), events)

        handle.performAction()
        // Calling dismiss again after performAction must not double-invoke SnackbarData.dismiss().
        handle.dismiss()
        assertEquals(listOf("performAction", "dismiss"), events)
    }

    @Test
    fun `dismissing relayed toast without tapping action resolves snackbar as dismissed`() {
        val events = mutableListOf<String>()
        val toasts = ToastHostState()
        val data = RecordingSnackbarData("Add to library?", "Add", events)

        val handle = relaySnackbarData(data, toasts)
        toasts.dismiss(handle.id)

        assertEquals(listOf("dismiss"), events)
    }
}
