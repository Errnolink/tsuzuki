package dev.errnolink.tsuzuki.designsystem

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier

class ContextMenuAction(
    val label: String,
    val enabled: Boolean = true,
    val icon: (@Composable () -> Unit)? = null,
    val subtitle: String? = null,
    val group: Int = 0,
    val destructive: Boolean = false,
    val selected: Boolean? = null,
    val onClick: () -> Unit,
)

@Composable
fun GlassMenu(
    expanded: Boolean,
    label: String,
    actions: List<ContextMenuAction>,
    onDismissRequest: () -> Unit,
) {
    PullDownMenuSeeded(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        morphSource = LocalMenuMorphSource.current,
        paneTitle = label,
    ) {
        actions.forEachIndexed { index, action ->
            if (index > 0 && actions[index - 1].group != action.group) PullDownSectionDivider()
            PullDownMenuItem(
                text = action.label,
                subtitle = action.subtitle,
                iconContent = action.icon,
                selected = action.selected,
                destructive = action.destructive,
                enabled = action.enabled,
                onClick = {
                    onDismissRequest()
                    action.onClick()
                },
            )
        }
    }
}

/** Opens the [ContextMenu] around a control, so that holding the control does what holding the rest does. */
val LocalContextMenuOpen = staticCompositionLocalOf<(() -> Unit)?> { null }

@Composable
fun ContextMenu(
    label: String,
    actions: List<ContextMenuAction>,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    content: @Composable BoxScope.() -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val labels = LocalTsuzukiComponentLabels.current
    // The menu plays its own pulse as it opens, so nothing is played here, by Android either.
    val open: () -> Unit = remember { { expanded = true } }
    Box(
        modifier.combinedClickable(
            onClick = onClick, onLongClickLabel = labels.showActionsFor(label),
            onLongClick = open, hapticFeedbackEnabled = false,
        ),
    ) {
        CompositionLocalProvider(LocalContextMenuOpen provides open) { content() }
        GlassMenu(expanded, label, actions, onDismissRequest = { expanded = false })
    }
}

