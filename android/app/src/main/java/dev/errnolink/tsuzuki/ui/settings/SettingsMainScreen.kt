package dev.errnolink.tsuzuki.ui.settings
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import cafe.adriel.voyager.core.screen.Screen as VoyagerScreen
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import dev.errnolink.tsuzuki.designsystem.ArrowLeftRight
import dev.errnolink.tsuzuki.designsystem.BookOpen
import dev.errnolink.tsuzuki.designsystem.Compass
import dev.errnolink.tsuzuki.designsystem.Download
import dev.errnolink.tsuzuki.designsystem.EyeOff
import dev.errnolink.tsuzuki.designsystem.Gear
import dev.errnolink.tsuzuki.designsystem.GroupedRow
import dev.errnolink.tsuzuki.designsystem.Image
import dev.errnolink.tsuzuki.designsystem.Info
import dev.errnolink.tsuzuki.designsystem.InsetGroupedList
import dev.errnolink.tsuzuki.designsystem.Palette
import dev.errnolink.tsuzuki.designsystem.TrendingUp
import dev.errnolink.tsuzuki.designsystem.TsuzukiIcons
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.icerock.moko.resources.StringResource
import eu.kanade.presentation.more.settings.screen.SearchableSettings
import eu.kanade.presentation.util.LocalBackPress
import eu.kanade.presentation.util.Screen
import exh.assets.EhAssets
import exh.assets.ehassets.MangadexLogo
import tachiyomi.i18n.MR
import tachiyomi.i18n.sy.SYMR
import tachiyomi.presentation.core.i18n.stringResource

object TsuzukiSettingsMainScreen : Screen() {
    @Suppress("unused")
    private fun readResolve(): Any = TsuzukiSettingsMainScreen

    @Composable
    override fun Content() {
        SettingsHome(this)
    }
}

/** The list of settings on a page of its own. Its header is also the search field. */
@Composable
internal fun SettingsHome(page: VoyagerScreen, startsSearching: Boolean = false) {
    val navigator = LocalNavigator.currentOrThrow
    val backPress = LocalBackPress.current
    val search = rememberSettingsSearch(startsSearching)
    search.CloseUnused(covered = navigator.lastItem.key != page.key)
    fun open(screen: VoyagerScreen) {
        search.leave()
        if (navigator.lastItem.key != screen.key) navigator.push(screen)
    }
    SettingsSearchScaffold(
        search = search,
        navigateUp = { backPress?.invoke() ?: navigator.pop() },
        selected = null,
        onSelect = { open(it.screen) },
        onResult = ::open,
    )
}

internal fun LazyListScope.settingsCategoryItems(
    selected: VoyagerScreen?,
    modifier: Modifier = Modifier,
    /** For the first group only. */
    firstModifier: Modifier = Modifier,
    onSelect: (SettingsSectionSpec) -> Unit,
) {
    var first = true
    iaGroups.forEach { group ->
        val visible = group.filter { spec ->
            spec.screen !is SearchableSettings || spec.screen.isEnabled()
        }
        if (visible.isEmpty()) return@forEach
        val groupModifier = if (first) modifier.then(firstModifier) else modifier
        first = false
        item(key = "settings-main-${visible.first().titleRes.resourceId}") {
            InsetGroupedList(groupModifier) {
                visible.forEach { spec ->
                    GroupedRow(
                        title = spec.titleOverrideRes?.let { stringResource(it) } ?: stringResource(spec.titleRes),
                        subtitle = spec.subtitle(),
                        chevron = true,
                        enabled = true,
                        selected = spec.screen == selected,
                        titleStyle = settingsTitleStyle(),
                        subtitleStyle = settingsSubtitleStyle(),
                        leading = { SettingsSectionBadgeCurrent(spec.icon(), spec.tone) },
                        onClick = { onSelect(spec) },
                    )
                }
            }
        }
    }
}

@Composable
internal fun settingsTitleStyle() =
    TsuzukiTheme.typography.subhead.copy(fontWeight = FontWeight.Medium)

@Composable
internal fun settingsSubtitleStyle() =
    TsuzukiTheme.typography.footnote

internal data class SettingsSectionSpec(
    val titleRes: StringResource,
    val screen: VoyagerScreen,
    val icon: () -> ImageVector,
    val subtitle: @Composable () -> String,
    val titleOverrideRes: StringResource? = null,
    val tone: SettingsTone = SettingsTone.Blue,
)

internal fun settingsDisplayTitleRes(screen: VoyagerScreen): StringResource? = when (screen) {
    TsuzukiSettingsDownloadScreen -> MR.strings.tsuzuki_settings_title_downloads
    TsuzukiSettingsDataScreen -> MR.strings.tsuzuki_settings_title_data
    TsuzukiSettingsBrowseScreen -> MR.strings.tsuzuki_settings_title_browse
    TsuzukiSettingsTrackingScreen -> MR.strings.tsuzuki_settings_title_tracking
    TsuzukiSettingsSecurityScreen -> MR.strings.tsuzuki_settings_title_security
    else -> null
}

internal val iaSections: List<SettingsSectionSpec> = listOf(
    SettingsSectionSpec(
        titleRes = MR.strings.pref_category_appearance,
        screen = TsuzukiSettingsAppearanceScreen,
        tone = SettingsTone.Peach,
        icon = { TsuzukiIcons.Palette },
        subtitle = { stringResource(MR.strings.tsuzuki_settings_sub_appearance) },
    ),
    SettingsSectionSpec(
        titleRes = MR.strings.pref_category_library,
        screen = TsuzukiSettingsLibraryScreen,
        icon = { TsuzukiIcons.Library },
        subtitle = { stringResource(MR.strings.tsuzuki_settings_sub_library) },
    ),
    SettingsSectionSpec(
        titleRes = SYMR.strings.pref_category_eh,
        screen = TsuzukiSettingsEhScreen,
        icon = { TsuzukiIcons.Image },
        subtitle = { stringResource(SYMR.strings.pref_ehentai_summary) },
    ),
    SettingsSectionSpec(
        titleRes = SYMR.strings.pref_category_mangadex,
        screen = TsuzukiSettingsMangadexScreen,
        tone = SettingsTone.Peach,
        icon = { EhAssets.MangadexLogo },
        subtitle = { stringResource(MR.strings.tsuzuki_settings_sub_mangadex) },
    ),
    SettingsSectionSpec(
        titleRes = MR.strings.pref_category_reader,
        screen = TsuzukiSettingsReaderScreen,
        icon = { TsuzukiIcons.BookOpen },
        subtitle = { stringResource(MR.strings.tsuzuki_settings_sub_reader) },
    ),
    SettingsSectionSpec(
        titleRes = MR.strings.pref_category_downloads,
        screen = TsuzukiSettingsDownloadScreen,
        tone = SettingsTone.Green,
        icon = { TsuzukiIcons.Download },
        subtitle = { stringResource(MR.strings.tsuzuki_settings_sub_downloads) },
        titleOverrideRes = MR.strings.tsuzuki_settings_title_downloads,
    ),
    SettingsSectionSpec(
        titleRes = MR.strings.label_data_storage,
        screen = TsuzukiSettingsDataScreen,
        tone = SettingsTone.Green,
        icon = { TsuzukiIcons.ArrowLeftRight },
        subtitle = { stringResource(MR.strings.tsuzuki_settings_sub_data) },
        titleOverrideRes = MR.strings.tsuzuki_settings_title_data,
    ),
    SettingsSectionSpec(
        titleRes = MR.strings.browse,
        screen = TsuzukiSettingsBrowseScreen,
        tone = SettingsTone.Green,
        icon = { TsuzukiIcons.Compass },
        subtitle = { stringResource(MR.strings.tsuzuki_settings_sub_browse) },
        titleOverrideRes = MR.strings.tsuzuki_settings_title_browse,
    ),
    SettingsSectionSpec(
        titleRes = MR.strings.pref_category_tracking,
        screen = TsuzukiSettingsTrackingScreen,
        tone = SettingsTone.Violet,
        icon = { TsuzukiIcons.TrendingUp },
        subtitle = { stringResource(MR.strings.tsuzuki_settings_sub_tracking) },
        titleOverrideRes = MR.strings.tsuzuki_settings_title_tracking,
    ),
    SettingsSectionSpec(
        titleRes = MR.strings.pref_category_security,
        screen = TsuzukiSettingsSecurityScreen,
        tone = SettingsTone.Violet,
        icon = { TsuzukiIcons.EyeOff },
        subtitle = { stringResource(MR.strings.tsuzuki_settings_sub_security) },
        titleOverrideRes = MR.strings.tsuzuki_settings_title_security,
    ),
    SettingsSectionSpec(
        titleRes = MR.strings.pref_category_advanced,
        screen = TsuzukiSettingsAdvancedScreen,
        tone = SettingsTone.Grey,
        icon = { TsuzukiIcons.Gear },
        subtitle = { stringResource(MR.strings.tsuzuki_settings_sub_advanced) },
    ),
    SettingsSectionSpec(
        titleRes = MR.strings.pref_category_about,
        screen = TsuzukiAboutScreen,
        tone = SettingsTone.Grey,
        icon = { TsuzukiIcons.Info },
        subtitle = {
            "${stringResource(MR.strings.app_name)} ${TsuzukiAboutScreen.getVersionName(withBuildDate = false)}"
        },
    ),
)

internal val iaGroups: List<List<SettingsSectionSpec>> = listOf(
    iaSections.subList(0, 5),
    iaSections.subList(5, 8),
    iaSections.subList(8, 10),
    iaSections.subList(10, 12),
)
