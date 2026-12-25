package dev.errnolink.tsuzuki.ui.shell

import androidx.compose.material3.SnackbarData
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import dev.errnolink.tsuzuki.designsystem.ToastAction
import dev.errnolink.tsuzuki.designsystem.ToastHandle
import dev.errnolink.tsuzuki.designsystem.ToastHost
import dev.errnolink.tsuzuki.designsystem.ToastHostState

/**
 * The shell's toast slot: the Kasane stacked glass pill with swipe-to-dismiss, the promise morph
 * and pause-while-reading timers. Screens post through [ToastHostState]; the old
 * [androidx.compose.material3.SnackbarHostState] plumbing is gone.
 */
@Composable
fun ShellToasts(state: ToastHostState?, modifier: Modifier = Modifier) {
    if (state == null) return
    ToastHost(state, modifier, glass = LocalShellGlass.current)
}

internal fun relaySnackbarData(
    data: SnackbarData,
    toastHostState: ToastHostState,
): ToastHandle = toastHostState.show(
    message = data.visuals.message,
    action = data.visuals.actionLabel?.let { label -> ToastAction(label) { data.performAction() } },
    onDismiss = { data.dismiss() },
)

/**
 * Relays Material [SnackbarHostState] prompts into Kasane [ToastHostState] while keeping
 * [SnackbarData] live until the user either clicks the toast action or dismisses/expires the toast.
 */
@Composable
fun RelaySnackbarToToasts(
    snackbarHostState: SnackbarHostState,
    toastHostState: ToastHostState,
) {
    LaunchedEffect(snackbarHostState, toastHostState) {
        snapshotFlow { snackbarHostState.currentSnackbarData }.collect { data ->
            data ?: return@collect
            relaySnackbarData(data, toastHostState)
        }
    }
}
