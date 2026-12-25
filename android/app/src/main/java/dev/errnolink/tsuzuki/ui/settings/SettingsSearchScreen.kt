package dev.errnolink.tsuzuki.ui.settings

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import cafe.adriel.voyager.core.screen.Screen as VoyagerScreen
import dev.errnolink.tsuzuki.designsystem.GroupedRow
import dev.errnolink.tsuzuki.designsystem.InsetGroupedList
import dev.errnolink.tsuzuki.designsystem.LocalNavigationMotion
import dev.errnolink.tsuzuki.designsystem.M3Motion
import dev.errnolink.tsuzuki.designsystem.MorphingSearchIcon
import dev.errnolink.tsuzuki.designsystem.Search
import dev.errnolink.tsuzuki.designsystem.TopBarSearch
import dev.errnolink.tsuzuki.designsystem.TsuzukiIcons
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.designsystem.rememberTopBarSearch
import dev.errnolink.tsuzuki.ui.shell.ShellEmpty
import dev.errnolink.tsuzuki.ui.shell.ShellTopAction
import eu.kanade.presentation.more.settings.Preference
import eu.kanade.presentation.more.settings.screen.SearchableSettings
import eu.kanade.presentation.util.Screen
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

/** Settings with the search open already. */
class TsuzukiSettingsSearchScreen : Screen() {
    @Composable
    override fun Content() = SettingsHome(this, startsSearching = true)
}

/** What was typed on the page of settings, and the settings it finds. */
@Stable
internal class SettingsSearch(val field: TopBarSearch, val query: String, index: State<List<SettingsData>>) {
    val results: List<SearchResultItem>? by derivedStateOf {
        // The list stays until there is something to look through.
        index.value.takeIf { query.isNotBlank() && it.isNotEmpty() }?.let { findSettings(query.trim(), it) }
    }

    /** A page opens over this one: it is to come back as it was left. */
    fun leave() = field.state.rest()

    /** A field without words has nothing to come back to: it closes once its page is out of sight. */
    @Composable
    fun CloseUnused(covered: Boolean) {
        val moving = LocalNavigationMotion.current
        LaunchedEffect(covered, moving) {
            if (!covered || moving || query.isNotBlank() || !field.state.expanded) return@LaunchedEffect
            // The page sets off a frame or two after it was asked to.
            repeat(3) { withFrameNanos { } }
            field.state.shut()
        }
    }
}

@Composable
internal fun rememberSettingsSearch(startsOpen: Boolean = false): SettingsSearch {
    var query by rememberSaveable { mutableStateOf("") }
    val index = remember { mutableStateOf(emptyList<SettingsData>()) }
    val field = rememberTopBarSearch(
        query = query,
        onQueryChange = { query = it },
        placeholder = stringResource(MR.strings.action_search_settings),
        onClose = { query = "" },
        replacesHeader = true,
    )
    var started by rememberSaveable { mutableStateOf(!startsOpen) }
    LaunchedEffect(Unit) {
        if (!started) field.state.expand()
        started = true
    }
    // Reading every page's settings takes a moment, and the field is on its way until then.
    val landed by remember(field.state) { derivedStateOf { field.state.flown > 0.999f } }
    if (field.state.expanded && (landed || query.isNotBlank())) SettingsIndex(index)
    return remember(field.state, query, field.placeholder) { SettingsSearch(field, query, index) }
}

/** The list of settings, and what a search finds in its place. */
@Composable
internal fun SettingsSearchScaffold(
    search: SettingsSearch,
    navigateUp: () -> Unit,
    selected: VoyagerScreen?,
    onSelect: (SettingsSectionSpec) -> Unit,
    onResult: (VoyagerScreen) -> Unit,
    pane: Dp? = null,
) {
    val focus = LocalFocusManager.current
    val results = search.results
    val found = results != null
    // Each keeps its own place: the list is where it was when the words are gone.
    val listState = rememberLazyListState()
    val resultState = rememberLazyListState()
    val state = if (found) resultState else listState
    LaunchedEffect(search.query) { resultState.scrollToItem(0) }
    LaunchedEffect(state.isScrollInProgress) {
        if (state.isScrollInProgress && search.field.state.expanded) focus.clearFocus()
    }
    val reduced = TsuzukiTheme.motion.reduced
    val first = remember { booleanArrayOf(true) }
    val arrival = remember(found) { Animatable(if (first[0] || reduced) 1f else 0f) }
    LaunchedEffect(arrival) {
        first[0] = false
        arrival.animateTo(1f, tween(M3Motion.Short4, easing = M3Motion.Standard))
    }
    val arriving = Modifier.graphicsLayer { alpha = arrival.value }
    // Large text has no title above the list whose room the field could leave to it.
    val titled = settingsLargeTitles()
    val underField = Modifier.layout { measurable, constraints ->
        val placeable = measurable.measure(constraints)
        val room = if (titled) 0 else (12.dp.toPx() * search.field.state.flown).roundToInt()
        layout(placeable.width, placeable.height + room) { placeable.place(0, room) }
    }
    val button = remember { FocusRequester() }
    val open = search.field.state::expand
    SettingsScaffold(
        title = stringResource(MR.strings.label_settings),
        navigateUp = navigateUp,
        state = state,
        search = search.field,
        pane = pane,
        onTitleClick = open,
        actions = listOf(
            ShellTopAction(
                stringResource(MR.strings.action_search),
                TsuzukiIcons.Search,
                open,
                content = { MorphingSearchIcon(search.field.state, button, Modifier.fillMaxSize()) },
                focus = button,
            ),
        ),
    ) {
        when {
            results == null -> settingsCategoryItems(selected, arriving, underField, onSelect)
            results.isEmpty() -> item("settings-no-results") {
                Box(arriving) {
                    ShellEmpty(
                        stringResource(MR.strings.tsuzuki_no_matching_settings),
                        stringResource(MR.strings.tsuzuki_no_matching_settings_desc),
                    )
                }
            }
            else -> item("settings-results") {
                InsetGroupedList(arriving.then(underField)) {
                    results.forEach { result ->
                        val section = result.section
                        GroupedRow(
                            title = result.title,
                            titleMarks = result.marks,
                            subtitle = result.sectionTitle,
                            chevron = true,
                            titleStyle = settingsTitleStyle(),
                            subtitleStyle = settingsSubtitleStyle(),
                            leading = section?.let { { SettingsSectionBadgeCurrent(it.icon(), it.tone) } },
                            onClick = {
                                focus.clearFocus()
                                SearchableSettings.highlightKey = result.highlightKey
                                onResult(result.route)
                            },
                        )
                    }
                }
            }
        }
    }
}

/**
 * Builds the search index in its own recomposition scope: it reruns when a preference it reads
 * changes, never on a keystroke (each screen's `getPreferences()` subscribes to dozens of prefs).
 */
@Composable
private fun SettingsIndex(into: MutableState<List<SettingsData>>) {
    val index = getIndex()
    SideEffect { into.value = index }
}

/** The settings that say [words] in their title or their line below it, in the order of their pages. */
internal fun findSettings(words: String, index: List<SettingsData>): List<SearchResultItem> = index.flatMap { page ->
    page.contents
        .filter { it.enabled && it.title.isNotBlank() }
        .flatMap { p ->
            when (p) {
                is Preference.PreferenceGroup -> p.preferenceItems.filter { it.enabled && it.title.isNotBlank() }
                is Preference.PreferenceItem<*, *> -> listOf(p)
            }
        }
        .filterNot { it is Preference.PreferenceItem.InfoPreference }
        .filter { it.title.contains(words, true) || it.subtitle?.contains(words, true) == true }
        .map { p ->
            SearchResultItem(
                route = page.route,
                title = p.title,
                marks = placesOf(words, p.title),
                sectionTitle = page.title,
                highlightKey = p.storeKey() ?: p.title,
            )
        }
}

internal fun placesOf(words: String, text: String): List<IntRange> =
    if (words.isEmpty()) emptyList() else generateSequence(text.indexOf(words, ignoreCase = true)) { text.indexOf(words, it + words.length, ignoreCase = true) }
        .takeWhile { it >= 0 }
        .map { it until it + words.length }
        .toList()

@Composable
@NonRestartableComposable
private fun getIndex() = settingScreens
    // SY -->
    .filter(SearchableSettings::isEnabled)
    // SY <--
    .map { screen ->
        SettingsData(
            title = settingsDisplayTitleRes(screen)?.let { stringResource(it) }
                ?: screen.displayName
                ?: stringResource(screen.getTitleRes()),
            route = screen,
            contents = screen.getPreferences(),
        )
    }

private val settingScreens = listOf(
    TsuzukiSettingsAppearanceScreen,
    TsuzukiSettingsLibraryScreen,
    TsuzukiSettingsEhScreen,
    TsuzukiSettingsMangadexScreen,
    TsuzukiSettingsReaderScreen,
    TsuzukiSettingsDownloadScreen,
    TsuzukiSettingsDataScreen,
    TsuzukiSettingsBrowseScreen,
    TsuzukiSettingsTrackingScreen,
    TsuzukiSettingsSecurityScreen,
    TsuzukiSettingsAdvancedScreen,
)

internal data class SettingsData(
    val title: String,
    val route: VoyagerScreen,
    val contents: List<Preference>,
)

internal data class SearchResultItem(
    val route: VoyagerScreen,
    val title: String,
    val marks: List<IntRange>,
    val sectionTitle: String,
    val highlightKey: String,
) {
    val section: SettingsSectionSpec? get() = iaSections.firstOrNull { it.screen == route }
}
