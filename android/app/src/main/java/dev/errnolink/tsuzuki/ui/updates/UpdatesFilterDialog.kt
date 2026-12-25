package dev.errnolink.tsuzuki.ui.updates

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.designsystem.ChevronLeft
import dev.errnolink.tsuzuki.designsystem.DetentSheet
import dev.errnolink.tsuzuki.designsystem.GroupedRow
import dev.errnolink.tsuzuki.designsystem.SheetKind
import dev.errnolink.tsuzuki.designsystem.TsuzukiIcons
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.ui.shell.ShellFilterRow
import eu.kanade.presentation.category.visualName
import eu.kanade.tachiyomi.ui.updates.UpdatesSettingsScreenModel
import tachiyomi.domain.updates.service.UpdatesPreferences
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState

@Composable
fun UpdatesFilterDialog(onDismissRequest: () -> Unit, screenModel: UpdatesSettingsScreenModel) {
    val downloaded by screenModel.updatesPreferences.filterDownloaded().collectAsState()
    val unread by screenModel.updatesPreferences.filterUnread().collectAsState()
    val started by screenModel.updatesPreferences.filterStarted().collectAsState()
    val bookmarked by screenModel.updatesPreferences.filterBookmarked().collectAsState()
    val excluded by screenModel.updatesPreferences.filterExcludedScanlators().collectAsState()
    val panorama by screenModel.updatesPreferences.usePanoramaCover().collectAsState()
    val categoryFilter = remember { UpdatesCategoryFilter(screenModel.updatesPreferences) }
    val categories by categoryFilter.categories.collectAsState(emptyList())
    val choice by categoryFilter.choice.collectAsState(UpdatesCategoryChoice(emptySet(), emptySet()))
    var choosingCategories by rememberSaveable { mutableStateOf(false) }
    val filterTitle = stringResource(MR.strings.action_filter)
    val categoriesTitle = stringResource(MR.strings.categories)
    DetentSheet(true, if (choosingCategories) categoriesTitle else filterTitle, onDismissRequest, kind = SheetKind.Picker) {
        BackHandler(choosingCategories) { choosingCategories = false }
        if (choosingCategories) {
            GroupedRow(
                title = filterTitle,
                onClick = { choosingCategories = false },
                leading = { Icon(TsuzukiIcons.ChevronLeft, null, Modifier.size(18.dp), tint = TsuzukiTheme.colors.secondary) },
            )
            categories.forEach { category ->
                ShellFilterRow(category.visualName, choice.state(category.id)) { categoryFilter.save(choice.cycled(category.id)) }
            }
            return@DetentSheet
        }
        ShellFilterRow(stringResource(MR.strings.label_downloaded), downloaded) {
            screenModel.toggleFilter(UpdatesPreferences::filterDownloaded)
        }
        ShellFilterRow(stringResource(MR.strings.action_filter_unread), unread) {
            screenModel.toggleFilter(UpdatesPreferences::filterUnread)
        }
        ShellFilterRow(stringResource(MR.strings.label_started), started) {
            screenModel.toggleFilter(UpdatesPreferences::filterStarted)
        }
        ShellFilterRow(stringResource(MR.strings.action_filter_bookmarked), bookmarked) {
            screenModel.toggleFilter(UpdatesPreferences::filterBookmarked)
        }
        // The default category alone leaves nothing to choose between.
        if (categories.size > 1) {
            GroupedRow(
                title = categoriesTitle,
                value = listOfNotNull(
                    choice.include.size.takeIf { it > 0 }?.let { stringResource(MR.strings.tsuzuki_n_only, it) },
                    choice.exclude.size.takeIf { it > 0 }?.let { stringResource(MR.strings.tsuzuki_n_hidden, it) },
                ).joinToString().ifEmpty { stringResource(MR.strings.tsuzuki_any) },
                chevron = true,
                onClick = { choosingCategories = true },
            )
        }
        GroupedRow(
            title = stringResource(MR.strings.action_filter_excluded_scanlators),
            checked = excluded,
            onCheckedChange = { screenModel.toggleSwitch(UpdatesPreferences::filterExcludedScanlators) },
        )
        GroupedRow(
            title = stringResource(KMR.strings.action_panorama_cover),
            checked = panorama,
            onCheckedChange = { screenModel.toggleSwitch(UpdatesPreferences::usePanoramaCover) },
        )
    }
}
