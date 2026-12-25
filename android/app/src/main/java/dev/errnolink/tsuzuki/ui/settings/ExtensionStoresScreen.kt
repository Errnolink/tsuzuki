package dev.errnolink.tsuzuki.ui.settings

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.designsystem.PillButton
import dev.errnolink.tsuzuki.designsystem.Plus
import dev.errnolink.tsuzuki.designsystem.RefreshCw
import dev.errnolink.tsuzuki.designsystem.TsuzukiIcons
import dev.errnolink.tsuzuki.ui.shell.ShellTopAction
import dev.errnolink.tsuzuki.ui.shell.ShellEmpty
import eu.kanade.presentation.more.settings.screen.browse.ExtensionStoreScreenState
import eu.kanade.presentation.theme.TachiyomiPreviewTheme
import kotlinx.collections.immutable.persistentListOf
import mihon.domain.extension.model.ExtensionStore
import mihon.domain.extension.model.KOMIKKU_SIGNATURE
import mihon.domain.extension.model.REPO_SIGNATURE
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource

@Composable
fun ExtensionStoresScreen(
    state: ExtensionStoreScreenState.Success,
    onClickCreate: () -> Unit,
    onCopy: (ExtensionStore) -> Unit,
    onOpenWebsite: (ExtensionStore) -> Unit,
    onOpenDiscord: (ExtensionStore) -> Unit,
    onClickApprove: (ExtensionStore) -> Unit,
    onClickDelete: (ExtensionStore) -> Unit,
    // KMK -->
    onClickEnable: (ExtensionStore) -> Unit,
    onClickDisable: (ExtensionStore) -> Unit,
    // KMK <--
    onClickRefresh: () -> Unit,
    navigateUp: () -> Unit,
) {
    val lazyListState = rememberLazyListState()
    val emptyLabel = stringResource(MR.strings.extensionStoresScreen_emptyLabel)
    SettingsScaffold(
        title = stringResource(MR.strings.extensionStores),
        navigateUp = navigateUp,
        actions = listOf(
            ShellTopAction("Refresh repositories", TsuzukiIcons.RefreshCw, onClickRefresh),
            ShellTopAction("Add repository", TsuzukiIcons.Plus, onClickCreate),
        ),
        // Built by a plain call, not a composable-site lambda literal: the compiler's lambda
        // memoization can otherwise hand the lazy provider a reused lambda whose captured state
        // no longer matches what this body composed, and the list then renders a frozen snapshot
        // (the row that existed before the dialog changed the stores) until the screen is
        // re-entered. A fresh instance per composition forces the lazy provider to rebuild.
        content = storesContent(
            state = state,
            emptyLabel = emptyLabel,
            onClickCreate = onClickCreate,
            onCopy = onCopy,
            onOpenWebsite = onOpenWebsite,
            onOpenDiscord = onOpenDiscord,
            onClickApprove = onClickApprove,
            onClickDelete = onClickDelete,
            onClickEnable = onClickEnable,
            onClickDisable = onClickDisable,
        ),
    )
}

private fun storesContent(
    state: ExtensionStoreScreenState.Success,
    emptyLabel: String,
    onClickCreate: () -> Unit,
    onCopy: (ExtensionStore) -> Unit,
    onOpenWebsite: (ExtensionStore) -> Unit,
    onOpenDiscord: (ExtensionStore) -> Unit,
    onClickApprove: (ExtensionStore) -> Unit,
    onClickDelete: (ExtensionStore) -> Unit,
    onClickEnable: (ExtensionStore) -> Unit,
    onClickDisable: (ExtensionStore) -> Unit,
): LazyListScope.() -> Unit = {
    if (state.isEmpty) {
        item(key = "extension-stores-empty") {
            ShellEmpty("Add your catalogs", emptyLabel) {
                PillButton("Add repository", onClickCreate)
            }
        }
    } else {
        item(key = "extension-stores-list") {
            ExtensionStoresList(
                repos = state.stores,
                onCopy = onCopy,
                onOpenWebsite = onOpenWebsite,
                onOpenDiscord = onOpenDiscord,
                onClickApprove = onClickApprove,
                onClickDelete = onClickDelete,
                onClickEnable = onClickEnable,
                onClickDisable = onClickDisable,
                disabledRepos = state.disabledRepos,
            )
        }
    }
}

// KMK -->
@PreviewLightDark
@Composable
private fun ExtensionStoresScreenPreview() {
    val state = ExtensionStoreScreenState.Success(
        stores = persistentListOf(
            ExtensionStore("https://komikku", "Komikku", "", KOMIKKU_SIGNATURE, ExtensionStore.Contact("", ""), false, null),
            ExtensionStore("https://repo", "Repo", "", REPO_SIGNATURE, ExtensionStore.Contact("", ""), false, null),
            ExtensionStore("https://other", "Other", "", "key2", ExtensionStore.Contact("", ""), true, null),
        ),
        disabledRepos = setOf("https://repo"),
    )
    TachiyomiPreviewTheme {
        Surface {
            ExtensionStoresScreen(
                state = state,
                onClickCreate = { },
                onCopy = { },
                onOpenWebsite = { },
                onOpenDiscord = { },
                onClickApprove = { },
                onClickDelete = { },
                onClickEnable = { },
                onClickDisable = { },
                onClickRefresh = { },
                navigateUp = { },
            )
        }
    }
}

@PreviewLightDark
@Composable
private fun ExtensionStoresScreenEmptyPreview() {
    val state = ExtensionStoreScreenState.Success(stores = persistentListOf())
    TachiyomiPreviewTheme {
        Surface {
            ExtensionStoresScreen(
                state = state,
                onClickCreate = { },
                onCopy = { },
                onOpenWebsite = { },
                onOpenDiscord = { },
                onClickApprove = { },
                onClickDelete = { },
                onClickEnable = { },
                onClickDisable = { },
                onClickRefresh = { },
                navigateUp = { },
            )
        }
    }
}
// KMK <--
