package dev.errnolink.tsuzuki.ui.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.core.screen.Screen as VoyagerScreen
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.Navigator
import cafe.adriel.voyager.navigator.NavigatorDisposeBehavior
import cafe.adriel.voyager.navigator.currentOrThrow
import dev.errnolink.tsuzuki.ui.motion.TsuzukiScreenTransition
import dev.errnolink.tsuzuki.ui.shell.LocalShellTopActive
import dev.errnolink.tsuzuki.ui.shell.rememberSettingsListWidth
import dev.errnolink.tsuzuki.ui.shell.rememberSettingsUsesTwoPane
import eu.kanade.presentation.more.settings.screen.SearchableSettings
import eu.kanade.presentation.util.LocalBackPress
import eu.kanade.tachiyomi.ui.setting.SettingsScreen
import exh.source.ExhPreferences
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

internal val SettingsEndPaneMaxWidth = 720.dp
private val SettingsPaneGap = 24.dp

@Composable
internal fun SettingsHost(destination: Int?) {
    val parentNavigator = LocalNavigator.currentOrThrow
    val root = settingsDestinationRoot(destination)
    val sourceEnabled by remember { Injekt.get<ExhPreferences>().isHentaiEnabled() }.collectAsState()
    val sections = remember(sourceEnabled) { visibleSettingsSections() }
    var categoryKey by rememberSaveable { mutableStateOf(root?.key ?: sections.first().screen.key) }
    var openedTwoPane by rememberSaveable { mutableStateOf(false) }
    // The section in view and what is open on top of it. One pane and two take it from each other when the window folds or turns.
    var pages by rememberSaveable { mutableStateOf<ArrayList<VoyagerScreen>>(ArrayList(listOfNotNull(root))) }
    val onPages: (List<VoyagerScreen>) -> Unit = { open ->
        val rest = open.dropWhile { it.key == TsuzukiSettingsMainScreen.key }
        if (rest.map { it.key } != pages.map { it.key }) pages = ArrayList(rest)
    }
    val twoPane = rememberSettingsUsesTwoPane()
    // A stack of an earlier fold is still in the saved state. Under a new name the layout starts from [pages], not from there.
    val stack = rememberSaveable { arrayOf<java.io.Serializable>(twoPane, java.util.UUID.randomUUID().toString()) }
    if (stack[0] != twoPane) {
        stack[0] = twoPane
        stack[1] = java.util.UUID.randomUUID().toString()
    }
    val navKey = "settings-host-${stack[1]}"
    if (twoPane) {
        SideEffect { openedTwoPane = true }
        CompositionLocalProvider(LocalSettingsInPanes provides true) {
            SettingsTwoPane(sections, categoryKey, navKey, pages, onPages) { categoryKey = it }
        }
    } else {
        val start = remember {
            when {
                !openedTwoPane -> listOf(root ?: TsuzukiSettingsMainScreen)
                // Opened on one page only: Back leaves it, as if it had never been wide.
                root != null && pages.firstOrNull()?.key == root.key -> pages.toList()
                else -> listOf(TsuzukiSettingsMainScreen) + pages.ifEmpty { sections.filter { it.screen.key == categoryKey }.map { it.screen } }
            }
        }
        Navigator(
            screens = start,
            key = navKey,
            disposeBehavior = NavigatorDisposeBehavior(disposeNestedNavigators = true, disposeSteps = true),
            content = { navigator ->
                val topKey = navigator.lastItem.key
                val open = navigator.items
                SideEffect {
                    if (sections.any { it.screen.key == topKey }) categoryKey = topKey
                    onPages(open)
                }
                val pop: () -> Unit = {
                    if (navigator.canPop) {
                        navigator.pop()
                    } else {
                        parentNavigator.pop()
                    }
                }
                CompositionLocalProvider(LocalBackPress provides pop) {
                    TsuzukiScreenTransition(navigator = navigator)
                }
            },
        )
    }
}

private fun settingsDestinationRoot(destination: Int?): VoyagerScreen? = when (destination) {
    SettingsScreen.Destination.About.id -> TsuzukiAboutScreen
    SettingsScreen.Destination.DataAndStorage.id -> TsuzukiSettingsDataScreen
    SettingsScreen.Destination.Tracking.id -> TsuzukiSettingsTrackingScreen
    else -> null
}

@Composable
private fun SettingsTwoPane(
    sections: List<SettingsSectionSpec>,
    selectedKey: String,
    navKey: String,
    pages: List<VoyagerScreen>,
    onPages: (List<VoyagerScreen>) -> Unit,
    onSelect: (String) -> Unit,
) {
    val parentNavigator = LocalNavigator.currentOrThrow
    val backPress = LocalBackPress.current
    val selected = sections.firstOrNull { it.screen.key == selectedKey }?.screen ?: sections.first().screen
    var nested by remember { mutableStateOf<Navigator?>(null) }

    Row(Modifier.fillMaxSize()) {
        Box(Modifier.width(rememberSettingsListWidth())) {
            SettingsSearchScaffold(
                search = rememberSettingsSearch(),
                pane = rememberSettingsListWidth(),
                navigateUp = {
                    val stack = nested
                    if (stack?.canPop == true) {
                        stack.pop()
                    } else {
                        backPress?.invoke() ?: parentNavigator.pop()
                    }
                },
                selected = selected,
                onSelect = { spec -> onSelect(spec.screen.key) },
                onResult = { screen ->
                    if (screen.key == selected.key) {
                        // The page is there already: back to its first level, then to the row. popUntilRoot would leave the settings.
                        nested?.popAll()
                        SettingsHighlight.askAgain()
                    } else {
                        onSelect(screen.key)
                    }
                },
            )
        }
        Spacer(Modifier.width(SettingsPaneGap))
        Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.TopStart) {
            Navigator(screens = remember { pages.takeIf { it.firstOrNull()?.key == selected.key } ?: listOf(selected) }, key = navKey) { navigator ->
                val open = navigator.items
                SideEffect {
                    nested = navigator
                    onPages(open)
                }
                val nestedPop: (() -> Unit)? = if (navigator.canPop) navigator::pop else null
                CompositionLocalProvider(
                    LocalBackPress provides nestedPop,
                    LocalShellTopActive provides navigator.canPop,
                ) {
                    TsuzukiScreenTransition(navigator = navigator, modifier = Modifier.widthIn(max = SettingsEndPaneMaxWidth))
                }
            }
        }
    }

    LaunchedEffect(selected, nested) {
        val stack = nested ?: return@LaunchedEffect
        if (stack.items.firstOrNull()?.key != selected.key) stack.replaceAll(selected)
    }
}

private fun visibleSettingsSections(): List<SettingsSectionSpec> =
    iaSections.filter { it.screen !is SearchableSettings || it.screen.isEnabled() }
