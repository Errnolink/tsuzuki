package dev.errnolink.tsuzuki.ui.settings

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.errnolink.tsuzuki.designsystem.GroupedRow
import dev.errnolink.tsuzuki.designsystem.InsetGroupedList
import dev.icerock.moko.resources.StringResource
import tachiyomi.presentation.core.i18n.stringResource

@Composable
fun SettingsSection(titleRes: StringResource? = null, content: @Composable ColumnScope.() -> Unit) {
    InsetGroupedList(title = titleRes?.let { stringResource(it) }, content = content)
}

@Composable
fun SettingsOptionRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    GroupedRow(label, modifier, checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
}
