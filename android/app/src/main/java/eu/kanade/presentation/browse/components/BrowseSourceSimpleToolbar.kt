package eu.kanade.presentation.browse.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.ViewModule
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults.rememberTooltipPositionProvider
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.designsystem.MaterialSymbols
import dev.errnolink.tsuzuki.designsystem.PullDownMenu
import dev.errnolink.tsuzuki.designsystem.PullDownMenuItem
import dev.errnolink.tsuzuki.designsystem.menuMorphSource
import dev.errnolink.tsuzuki.designsystem.rememberMenuMorphSource
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.AppBarActions
import kotlinx.collections.immutable.persistentListOf
import tachiyomi.domain.library.model.LibraryDisplayMode
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.i18n.stringResource

@Composable
fun BrowseSourceSimpleToolbar(
    navigateUp: () -> Unit,
    title: String,
    displayMode: LibraryDisplayMode?,
    onDisplayModeChange: (LibraryDisplayMode) -> Unit,
    scrollBehavior: TopAppBarScrollBehavior,
    // KMK -->
    toggleSelectionMode: (() -> Unit)?,
    isRunning: Boolean,
    // KMK <--
) {
    AppBar(
        navigateUp = navigateUp,
        title = title,
        actions = {
            var selectingDisplayMode by remember { mutableStateOf(false) }
            displayMode?.let { mode ->
                DisplayModeButton(
                    mode = mode,
                    open = selectingDisplayMode,
                    onOpenChange = { selectingDisplayMode = it },
                    onDisplayModeChange = onDisplayModeChange,
                )
            }
            // KMK -->
            toggleSelectionMode?.let { AppBarActions(persistentListOf(bulkSelectionButton(isRunning, it))) }
            // KMK <--
        },
        scrollBehavior = scrollBehavior,
    )
}

@Composable
private fun DisplayModeButton(
    mode: LibraryDisplayMode,
    open: Boolean,
    onOpenChange: (Boolean) -> Unit,
    onDisplayModeChange: (LibraryDisplayMode) -> Unit,
) {
    val label = stringResource(MR.strings.action_display_mode)
    val source = rememberMenuMorphSource(borderless = true)
    Box(Modifier.menuMorphSource(source)) {
        TooltipBox(
            positionProvider = rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
            tooltip = { PlainTooltip { Text(label) } },
            state = rememberTooltipState(),
            focusable = false,
        ) {
            IconButton(onClick = { onOpenChange(true) }) {
                Icon(
                    imageVector = if (mode == LibraryDisplayMode.List) Icons.AutoMirrored.Filled.ViewList else Icons.Filled.ViewModule,
                    contentDescription = label,
                )
            }
        }
        PullDownMenu(expanded = open, onDismissRequest = { onOpenChange(false) }, paneTitle = label, morphSource = source) {
            listOf(
                LibraryDisplayMode.ComfortableGrid to MR.strings.action_display_comfortable_grid,
                LibraryDisplayMode.ComfortableGridPanorama to KMR.strings.action_display_comfortable_grid_panorama,
                LibraryDisplayMode.CompactGrid to MR.strings.action_display_grid,
                LibraryDisplayMode.List to MR.strings.action_display_list,
            ).forEach { (choice, name) ->
                val on = choice == mode
                // The tick stands where other menus have their icons, as in the Feed's menu.
                PullDownMenuItem(
                    text = stringResource(name),
                    modifier = Modifier.heightIn(min = 48.dp).semantics { role = Role.RadioButton; selected = on },
                    iconContent = { if (on) Icon(MaterialSymbols.Check, null) },
                    onClick = {
                        onOpenChange(false)
                        onDisplayModeChange(choice)
                    },
                )
            }
        }
    }
}
