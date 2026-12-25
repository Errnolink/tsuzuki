package dev.errnolink.tsuzuki.ui.shell

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.runtime.Composable
import dev.errnolink.tsuzuki.designsystem.ToastHostState
import eu.kanade.presentation.components.AppBar
import dev.icerock.moko.resources.StringResource
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf

data class TabContent(
    val titleRes: StringResource,
    val badgeNumber: Int? = null,
    val searchEnabled: Boolean = false,
    val searchPlaceholder: String? = null,
    val searchQuery: (() -> String?)? = null,
    val onSearchQueryChange: ((String?) -> Unit)? = null,
    val searchTrailing: (@Composable RowScope.() -> Unit)? = null,
    val actions: ImmutableList<AppBar.AppBarAction> = persistentListOf(),
    val content: @Composable (contentPadding: PaddingValues, toasts: ToastHostState) -> Unit,
)
