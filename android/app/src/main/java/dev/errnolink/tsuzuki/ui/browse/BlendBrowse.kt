package dev.errnolink.tsuzuki.ui.browse

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.roundToIntRect
import androidx.compose.ui.unit.sp
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import dev.errnolink.tsuzuki.designsystem.ChevronDown
import dev.errnolink.tsuzuki.designsystem.DetentSheet
import dev.errnolink.tsuzuki.designsystem.GlassMaterial
import dev.errnolink.tsuzuki.designsystem.GroupedRow
import dev.errnolink.tsuzuki.designsystem.Layers
import dev.errnolink.tsuzuki.designsystem.LayoutGrid
import dev.errnolink.tsuzuki.designsystem.List
import dev.errnolink.tsuzuki.designsystem.PillButton
import dev.errnolink.tsuzuki.designsystem.Pin
import dev.errnolink.tsuzuki.designsystem.PinFilled
import dev.errnolink.tsuzuki.designsystem.PlainIconButton
import dev.errnolink.tsuzuki.designsystem.Plus
import dev.errnolink.tsuzuki.designsystem.PullDownMenu
import dev.errnolink.tsuzuki.designsystem.PullDownMenuItem
import dev.errnolink.tsuzuki.designsystem.PullDownSectionDivider
import dev.errnolink.tsuzuki.designsystem.SheetKind
import dev.errnolink.tsuzuki.designsystem.ToastHostState
import dev.errnolink.tsuzuki.designsystem.TopBarSearch
import dev.errnolink.tsuzuki.designsystem.TsuzukiIcons
import dev.errnolink.tsuzuki.designsystem.TsuzukiSpacing
import dev.errnolink.tsuzuki.designsystem.TsuzukiText
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.designsystem.groupRowShape
import dev.errnolink.tsuzuki.mangadex.MangaDexDestination
import dev.errnolink.tsuzuki.mangadex.openMangaDexDestination
import dev.errnolink.tsuzuki.preference.TsuzukiPreferences
import dev.errnolink.tsuzuki.ui.motion.openTitle
import dev.errnolink.tsuzuki.ui.shell.FeedSectionSkeleton
import dev.errnolink.tsuzuki.ui.shell.ShellEmpty
import dev.errnolink.tsuzuki.ui.shell.ShellError
import dev.errnolink.tsuzuki.ui.shell.ShellList
import dev.errnolink.tsuzuki.ui.shell.ShellRefresh
import dev.errnolink.tsuzuki.ui.shell.pageTitleHeight
import dev.errnolink.tsuzuki.ui.shell.sourceWords
import dev.errnolink.tsuzuki.ui.shell.statusBarTopInset
import dev.errnolink.tsuzuki.ui.library.FilterSectionLabel
import dev.errnolink.tsuzuki.ui.library.listColumns
import dev.errnolink.tsuzuki.ui.shell.ShellTopAction
import dev.errnolink.tsuzuki.ui.shell.fitsWide
import dev.errnolink.tsuzuki.ui.shell.isLowScreen
import dev.errnolink.tsuzuki.ui.shell.tabPageWidth
import dev.icerock.moko.resources.StringResource
import eu.kanade.domain.source.model.icon
import eu.kanade.domain.source.model.installedExtension
import eu.kanade.presentation.browse.FeedItemUI
import eu.kanade.tachiyomi.extension.model.Extension
import eu.kanade.tachiyomi.source.ConfigurableSource
import eu.kanade.tachiyomi.ui.browse.extension.details.ExtensionDetailsScreen
import eu.kanade.tachiyomi.ui.browse.extension.details.SourcePreferencesScreen
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceScreen
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceScreenModel.Listing
import eu.kanade.tachiyomi.util.system.LocaleHelper
import exh.source.MANGADEX_IDS
import exh.source.anyIs
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import tachiyomi.source.local.isLocal
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import tachiyomi.domain.source.model.Source as DomainSource

internal const val SourceIconTag = "source-icon"

/** The line over the covers of Browse that says whose list they are. */
internal const val CoverSourceTag = "cover-source"

/** MangaDex, also when it goes by another name. */
internal fun isMangaDex(source: DomainSource): Boolean = source.id in MANGADEX_IDS || source.name.contains("MangaDex", ignoreCase = true)

/** Browse in Blend: a stack of covers, the sources as icons, then rows of covers. */
@Composable
internal fun BlendBrowse(
    state: BrowseHomeState,
    feedItems: List<FeedItemUI>,
    screenModel: BrowseHomeScreenModel,
    search: TopBarSearch,
) {
    val navigator = LocalNavigator.currentOrThrow
    val columns = sourceColumns(tabPageWidth().value.toInt(), LocalDensity.current.fontScale)
    val directory = remember(state.allSources) { BlendSourceDirectory(state.allSources) }
    var showAll by rememberSaveable { mutableStateOf(false) }
    var held by remember { mutableStateOf<DirectoryEntry?>(null) }
    var reviewed by remember { mutableStateOf<Extension.Untrusted?>(null) }
    val open = { source: DomainSource -> navigator.push(BrowseSourceScreen(source.id, Listing.Popular.query)) }
    // With the room for it the options open at the icon that was held, as menus do; a phone has its sheet.
    val wide = fitsWide()
    val options: @Composable (DirectoryEntry) -> Unit = { entry ->
        if (wide && held?.source?.id == entry.source.id) {
            // It opens over icons and covers, whose colours would stand behind the words.
            PullDownMenu(
                expanded = true,
                onDismissRequest = { held = null },
                paneTitle = entry.source.name,
                width = sourceMenuWidth(),
                material = GlassMaterial.Dense,
            ) {
                // The menu lies over the icon, so it says whose it is.
                FilterSectionLabel(entry.source.name)
                sourceOptions(entry, entry.source.id == state.selectedSourceId, screenModel) { screenModel.selectSource(entry.source.id); showAll = false }
                    .forEach { (label, action) -> PullDownMenuItem(stringResource(label), { held = null; action() }) }
            }
        }
    }
    // The page keeps its place while the full list is open.
    val pageState = rememberLazyListState()

    if (showAll) {
        BackHandler { showAll = false }
        BlendAllSources(
            directory = directory,
            columns = columns,
            rowColumns = listColumns(tabPageWidth().value, LocalDensity.current.fontScale),
            search = search,
            onBack = { showAll = false },
            onOpen = open,
            onHold = { held = it },
            options = options,
            onTogglePin = screenModel::togglePin,
        )
    } else {
        val source = state.allSources.firstOrNull { it.source.id == state.selectedSourceId }?.source
        val isMangaDex = source != null && isMangaDex(source)
        val preview = remember(directory, columns) { directory.preview(columns) }
        val stack = remember(state.popularManga) { state.popularManga.take(CoverStackSize) }
        val popular = remember(state.popularManga) { state.popularManga.drop(CoverStackSize) }
        val openManga = { manga: Manga -> openTitle(navigator, manga.id, fromSource = true) }
        val needsSources = !directory.hasOnlineSources && state.untrustedExtensions.isEmpty()
        val addSources = stringResource(MR.strings.tsuzuki_add_sources)
        val allSources = stringResource(MR.strings.tsuzuki_all_sources)
        val covers = stack.isNotEmpty() && !state.isLoadingPopular
        val nothing = !state.isLoadingPopular && !state.isLoadingRecent && state.popularManga.isEmpty() && state.recentManga.isEmpty()
        // His picked source is gone and the covers come from another: said once, until he picks again.
        val toasts = remember { ToastHostState() }
        val gone = stringResource(MR.strings.tsuzuki_source_pick_gone)
        LaunchedEffect(screenModel, toasts) {
            screenModel.coverSourceFallback.collect { toasts.show(gone.format(it.name)) }
        }

        val light = remember { CoverLight() }
        ShellRefresh(
            load = state.pullLoad(source?.name.orEmpty()),
            words = sourceWords(source?.name.orEmpty()),
            list = pageState,
            onRefresh = screenModel::refreshShelves,
            onCancel = screenModel::cancelRefresh.takeIf { state.cancels },
            enabled = source != null && !state.isLoadingSources,
            of = source?.id,
            top = statusBarTopInset() + pageTitleHeight(),
            behind = true,
        ) {
            ShellList(
                title = stringResource(MR.strings.browse),
                modifier = Modifier.coverLightSides(light, pageState, "cover-stack"),
                state = pageState,
                pinnedTitle = true,
                itemSpacing = 0.dp,
                capContent = false,
                search = search,
                toasts = toasts,
                actions = if (directory.size == 0) emptyList() else listOf(ShellTopAction(allSources, TsuzukiIcons.Layers, { showAll = true })),
            ) {
                if (state.isLoadingSources) {
                    item("cover-stack-skeleton") { BrowseCoverStackSkeleton() }
                } else if (source != null) {
                    // While the list loads its room waits under the line; when it will not come, the reason stands there.
                    // Nothing to read from at all is said below, and no source has to be named for that.
                    if (covers || state.isLoadingPopular || !needsSources) {
                        item("cover-stack") {
                            CoverSourcePicker(directory, state.selectedSourceId, { screenModel.selectSource(it.id) }) { line ->
                                when {
                                    covers -> BrowseCoverStack(stack, state.selectedSourceId, light, openManga, line)
                                    state.isLoadingPopular -> BrowseCoverStackSkeleton(line)
                                    else -> Box(Modifier.padding(horizontal = TsuzukiSpacing.gutter)) { line() }
                                }
                            }
                        }
                    }
                    if (!state.isLoadingPopular && stack.isEmpty() && nothing) {
                        if (state.loadError) {
                            item("failed") {
                                ShellError(
                                    title = stringResource(MR.strings.tsuzuki_source_failed, source.name),
                                    description = stringResource(MR.strings.tsuzuki_source_failed_body),
                                    onRetry = screenModel::retryShelves,
                                )
                            }
                        } else if (!needsSources && !isMangaDex) {
                            item("empty") {
                                ShellError(
                                    title = stringResource(MR.strings.tsuzuki_source_empty, source.name),
                                    description = "",
                                    onRetry = screenModel::retryShelves,
                                )
                            }
                        }
                    }
                }

                if (needsSources) {
                    item("no-sources") {
                        ShellEmpty(
                            title = stringResource(MR.strings.tsuzuki_source_none),
                            description = stringResource(MR.strings.tsuzuki_source_none_body),
                            icon = TsuzukiIcons.Layers,
                            action = { PillButton(addSources, { navigator.push(AddSourcesScreen()) }, large = true) },
                        )
                    }
                }
                if (state.untrustedExtensions.isNotEmpty()) {
                    item("untrusted") {
                        UntrustedRow(state.untrustedExtensions) {
                            state.untrustedExtensions.singleOrNull()?.let { reviewed = it } ?: navigator.push(AddSourcesScreen())
                        }
                    }
                }
                if (!needsSources) {
                    item("sources-title") {
                        // A small plus right after the name; its touch area is 48 dp all the same.
                        BrowseSectionHeader(stringResource(MR.strings.label_sources), beside = {
                            PlainIconButton(addSources, { navigator.push(AddSourcesScreen()) }) {
                                Icon(TsuzukiIcons.Plus, null, Modifier.size(20.dp), tint = TsuzukiTheme.colors.text)
                            }
                        })
                    }
                }
                sourceGroup("favourites", MR.strings.tsuzuki_source_favourites.takeIf { directory.headed && preview.favourites.isNotEmpty() }) {
                    sourceGrid("favourites", preview.favourites, columns, open, { held = it }, options)
                }
                sourceGroup("others", MR.strings.tsuzuki_source_others.takeIf { directory.headed && preview.others.isNotEmpty() }) {
                    sourceGrid("others", preview.others, columns, open, { held = it }, options)
                }
                if (!needsSources && preview.size < directory.size) {
                    item("source-actions") {
                        SourceActions(allSources, onAll = { showAll = true })
                    }
                }
                if (source != null) {
                    if (state.isLoadingRecent) {
                        item("recent-skeleton") { FeedSectionSkeleton() }
                    } else if (state.recentManga.isNotEmpty()) {
                        item("recent") {
                            BrowseShelf(
                                title = stringResource(MR.strings.tsuzuki_source_new_on, source.name),
                                onSeeAll = { navigator.push(BrowseSourceScreen(source.id, Listing.Latest.query)) },
                                shelfKey = "recent-${source.id}",
                                items = state.recentManga,
                                onClick = openManga,
                            )
                        }
                    }
                    if (!state.isLoadingPopular && popular.isNotEmpty()) {
                        item("popular") {
                            Column(Modifier.padding(top = GroupGap)) {
                                BrowseShelf(
                                    title = stringResource(MR.strings.tsuzuki_source_popular_on, source.name),
                                    onSeeAll = {
                                        if (isMangaDex) openMangaDexDestination(navigator, MangaDexDestination.Home) else open(source)
                                    },
                                    shelfKey = "popular-${source.id}",
                                    items = popular,
                                    onClick = openManga,
                                )
                            }
                        }
                    }
                }
                savedSearches(feedItems, state.selectedSourceId, onOpen = openManga)
            }
        }
    }

    held?.takeIf { !wide }?.let { entry ->
        SourceOptions(
            entry = entry,
            shownOnBrowse = entry.source.id == state.selectedSourceId,
            screenModel = screenModel,
            onShowOnBrowse = { screenModel.selectSource(entry.source.id); showAll = false },
            onDismiss = { held = null },
        )
    }
    reviewed?.let { extension ->
        UntrustedExtensionSheet(
            onTrust = { screenModel.trustExtension(extension) },
            onUninstall = { screenModel.uninstallExtension(extension) },
            onDismiss = { reviewed = null },
        )
    }
}

/** The width of a source's menu: wider with large text, so that every row stays one line. */
@Composable
private fun sourceMenuWidth(): Dp = 260.dp * (1f + (LocalDensity.current.fontScale - 1f).coerceIn(0f, 1f) / 2f)

/**
 * [covers] with the line that says whose list they are: a tap opens every source in a menu that grows out of the
 * line; the one shown is marked. A pick replaces the covers, and the line with them, so the menu stands here,
 * where it stays to close, and only takes the place of the line.
 */
@Composable
private fun CoverSourcePicker(
    directory: BlendSourceDirectory,
    selectedId: Long?,
    onPick: (DomainSource) -> Unit,
    covers: @Composable (line: @Composable () -> Unit) -> Unit,
) {
    val source = (directory.favourites + directory.others).firstOrNull { it.source.id == selectedId }?.source
    var expanded by remember { mutableStateOf(false) }
    var page by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var place by remember { mutableStateOf(IntRect.Zero) }
    val menuWidth = sourceMenuWidth()
    Box(Modifier.onPlaced { page = it }) {
        covers {
            if (source != null) {
                CoverSourceLine(
                    source.name,
                    Modifier.onGloballyPositioned { line -> page?.takeIf { it.isAttached }?.let { place = it.localBoundingBoxOf(line).roundToIntRect() } },
                ) { expanded = true }
            }
        }
        Box(
            Modifier.layout { measurable, _ ->
                // Under a long name too it opens where the name begins.
                val width = minOf(place.width, menuWidth.roundToPx())
                val menu = measurable.measure(Constraints.fixed(width, place.height))
                layout(0, 0) { menu.place(if (layoutDirection == LayoutDirection.Rtl) place.right - width else place.left, place.top) }
            },
        ) {
            // It opens over covers, whose colours would stand behind the words.
            PullDownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
                paneTitle = source?.let { stringResource(MR.strings.tsuzuki_browse_covers_from, it.name) },
                width = menuWidth,
                material = GlassMaterial.Dense,
            ) {
                // What a tap does: it changes the covers, it does not open the source. The pane's title says it aloud.
                TsuzukiText(
                    stringResource(MR.strings.tsuzuki_browse_covers_heading),
                    Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 4.dp).clearAndSetSemantics { },
                    TsuzukiTheme.typography.footnote,
                    TsuzukiTheme.colors.secondary,
                )
                val groups = listOf(directory.favourites, directory.others.sortedBy { it.source.isLocal() })
                groups.forEachIndexed { index, entries ->
                    if (index == 1 && groups.first().isNotEmpty() && entries.isNotEmpty()) PullDownSectionDivider()
                    entries.forEach { entry ->
                        PullDownMenuItem(
                            text = entry.source.name,
                            subtitle = if (entry.showLanguage) languageOf(entry.source) else null,
                            // A little over the slot, which is made for line icons.
                            iconContent = { Box(Modifier.requiredSize(28.dp).clearAndSetSemantics { }) { SourceTile(entry.source, 28.dp) } },
                            selected = entry.source.id == selectedId,
                            onClick = { expanded = false; onPick(entry.source) },
                        )
                    }
                }
            }
        }
    }
}

/** Whose list the covers are, in the words of the page's other headings. */
@Composable
private fun CoverSourceLine(source: String, modifier: Modifier, onClick: () -> Unit) {
    // Not the bare name: the icon below says that, and it opens the source.
    val name = stringResource(MR.strings.tsuzuki_browse_covers_from, source)
    Row(
        modifier
            .testTag(CoverSourceTag)
            .heightIn(min = TsuzukiSpacing.touchTarget)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = name }
            .padding(end = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // A long name gives way to the chevron, which says that there is a choice.
        TsuzukiText(
            source, Modifier.weight(1f, fill = false).clearAndSetSemantics { }, BrowseHeadingStyle, TsuzukiTheme.colors.text,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        Icon(TsuzukiIcons.ChevronDown, null, Modifier.size(14.dp), tint = TsuzukiTheme.colors.secondary)
    }
}

/** Every source, as icons or as rows. */
@Composable
private fun BlendAllSources(
    directory: BlendSourceDirectory,
    columns: Int,
    rowColumns: Int,
    search: TopBarSearch,
    onBack: () -> Unit,
    onOpen: (DomainSource) -> Unit,
    onHold: (DirectoryEntry) -> Unit,
    options: @Composable (DirectoryEntry) -> Unit,
    onTogglePin: (DomainSource) -> Unit,
) {
    val navigator = LocalNavigator.currentOrThrow
    val preference = remember { Injekt.get<TsuzukiPreferences>().blendSourceList() }
    val asList by preference.collectAsState()
    ShellList(
        title = stringResource(MR.strings.tsuzuki_all_sources),
        itemSpacing = 0.dp,
        capContent = false,
        navigateUp = onBack,
        search = search,
        actions = listOf(
            ShellTopAction(
                stringResource(if (asList) MR.strings.tsuzuki_source_show_grid else MR.strings.tsuzuki_source_show_list),
                if (asList) TsuzukiIcons.LayoutGrid else TsuzukiIcons.List,
                { preference.set(!asList) },
            ),
            ShellTopAction(stringResource(MR.strings.tsuzuki_add_sources), TsuzukiIcons.Plus, { navigator.push(AddSourcesScreen()) }),
        ),
    ) {
        listOf(
            Triple("favourites", MR.strings.tsuzuki_source_favourites, directory.favourites),
            Triple("others", MR.strings.tsuzuki_source_others, directory.others),
        ).forEach { (key, title, entries) ->
            sourceGroup(key, title.takeIf { directory.headed }) {
                if (asList) sourceRows(key, entries, rowColumns, onOpen, onHold, onTogglePin, options) else sourceGrid(key, entries, columns, onOpen, onHold, options)
            }
        }
    }
}

private val GroupGap = 12.dp

private fun LazyListScope.sourceGroup(key: String, title: StringResource?, content: LazyListScope.() -> Unit) {
    if (title != null) item("$key-title") { BrowseSectionHeader(stringResource(title)) }
    content()
    if (title != null) item("$key-gap") { Spacer(Modifier.height(GroupGap)) }
}

private fun LazyListScope.sourceGrid(
    key: String,
    entries: List<DirectoryEntry>,
    columns: Int,
    onOpen: (DomainSource) -> Unit,
    onHold: (DirectoryEntry) -> Unit,
    options: @Composable (DirectoryEntry) -> Unit,
) {
    items(entries.chunked(columns), key = { "$key-${it.first().source.id}" }, contentType = { "source-icons" }) { row ->
        SourceIconRow(row, columns, onOpen, onHold, options)
    }
}

/**
 * The first icon stands on the page's edge and the last one on the other. Each name is centred under
 * its icon and may use the margin beside it, so it gets more room than the icon has.
 */
@Composable
private fun SourceIconRow(
    row: List<DirectoryEntry>,
    columns: Int,
    onOpen: (DomainSource) -> Unit,
    onHold: (DirectoryEntry) -> Unit,
    options: @Composable (DirectoryEntry) -> Unit,
) {
    // Wide pages have room for larger icons, and under those the names stay on the page's edge instead of reaching for the rail.
    val wide = fitsWide() && !isLowScreen()
    val icon = if (wide || isLargeText(LocalDensity.current.fontScale)) 84.dp else 68.dp
    val gutter = TsuzukiSpacing.gutter
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val step = (maxWidth - gutter * 2 - icon) / (columns - 1)
        val cell = minOf(step, icon + (if (wide) 4.dp else gutter - 4.dp) * 2)
        Row(
            Modifier.padding(start = gutter - (cell - icon) / 2, top = 4.dp, bottom = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(step - cell),
        ) {
            row.forEach { entry ->
                Column(
                    Modifier
                        .width(cell)
                        // Small enough at the foot to leave the first and last letter of a name whole.
                        .clip(RoundedCornerShape(8.dp))
                        .combinedClickable(
                            role = Role.Button,
                            onClick = { onOpen(entry.source) },
                            onLongClickLabel = stringResource(MR.strings.tsuzuki_source_options),
                            onLongClick = { onHold(entry) },
                        )
                        .padding(bottom = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box {
                        SourceTile(entry.source, icon)
                        options(entry)
                    }
                    TsuzukiText(
                        entry.source.name,
                        Modifier.padding(start = 2.dp, end = 2.dp, top = 6.dp),
                        style = TsuzukiTheme.typography.caption1.copy(fontWeight = FontWeight.Medium, textAlign = TextAlign.Center),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (entry.showLanguage) {
                        TsuzukiText(
                            languageOf(entry.source),
                            style = TsuzukiTheme.typography.caption2.copy(textAlign = TextAlign.Center),
                            color = TsuzukiTheme.colors.secondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

private fun LazyListScope.sourceRows(
    key: String,
    entries: List<DirectoryEntry>,
    columns: Int,
    onOpen: (DomainSource) -> Unit,
    onHold: (DirectoryEntry) -> Unit,
    onTogglePin: (DomainSource) -> Unit,
    options: @Composable (DirectoryEntry) -> Unit,
) {
    val rows = entries.chunked(columns)
    itemsIndexed(rows, key = { _, row -> "$key-${row.first().source.id}" }, contentType = { _, _ -> "source-row" }) { index, row ->
        Row(Modifier.padding(horizontal = TsuzukiSpacing.gutter), horizontalArrangement = Arrangement.spacedBy(TsuzukiSpacing.gutter)) {
            row.forEachIndexed { column, entry ->
                // Each column is a group of its own, and a short last row ends the one beside it earlier.
                val last = index * columns + column + columns > entries.lastIndex
                Box(Modifier.weight(1f)) {
                    DirectoryRow(entry, first = index == 0, last = last, onOpen, onHold, onTogglePin, Modifier)
                    options(entry)
                }
            }
            repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

@Composable
private fun DirectoryRow(
    entry: DirectoryEntry,
    first: Boolean,
    last: Boolean,
    onOpen: (DomainSource) -> Unit,
    onHold: (DirectoryEntry) -> Unit,
    onTogglePin: (DomainSource) -> Unit,
    modifier: Modifier,
) {
    val colors = TsuzukiTheme.colors
    val favourite = entry.item.isPinned
    SourceRow(
        title = entry.source.name,
        onClick = { onOpen(entry.source) },
        onLongClick = { onHold(entry) },
        onLongClickLabel = stringResource(MR.strings.tsuzuki_source_options),
        subtitle = if (entry.showLanguage) languageOf(entry.source) else null,
        leading = { SourceTile(entry.source, 44.dp) },
        contentPadding = PaddingValues(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        modifier = modifier
            .clip(groupRowShape(first = first, last = last))
            .background(colors.grouped)
            .heightIn(min = 64.dp),
        trailing = {
            if (entry.item.hasUpdate) BrowseUpdateTag()
            Box(
                Modifier.size(48.dp).clip(CircleShape).clickable(role = Role.Button) { onTogglePin(entry.source) },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (favourite) TsuzukiIcons.PinFilled else TsuzukiIcons.Pin,
                    stringResource(if (favourite) MR.strings.tsuzuki_source_favourite_remove else MR.strings.tsuzuki_source_favourite_add),
                    Modifier.size(20.dp),
                    tint = if (favourite) colors.accent else colors.secondary,
                )
            }
        },
    )
}

@Composable
private fun languageOf(source: DomainSource): String = LocaleHelper.getSourceDisplayName(source.lang, LocalContext.current)

private fun iconCorner(size: Dp): Dp = size * 0.28f

/** One shape and size for every source: its icon on a quiet tile, or its first letter on a colour of its own. */
@Composable
private fun SourceTile(source: DomainSource, size: Dp) {
    val icon = remember(source.id) { source.icon }
    if (icon == null) {
        LetterTile(source.name, size, quiet = source.isLocal())
    } else {
        Image(
            icon,
            null,
            Modifier.testTag(SourceIconTag).size(size).clip(RoundedCornerShape(iconCorner(size))).background(TsuzukiTheme.colors.elevated),
            contentScale = ContentScale.Crop,
        )
    }
}

@Composable
private fun LetterTile(name: String, size: Dp, quiet: Boolean = false) {
    // Twelve hues, dark enough for white letters; the name always picks the same one.
    val color = if (quiet) Color(0xFF5F6470) else Color.hsl((name.hashCode().toUInt() % 12u).toInt() * 30f, 0.5f, 0.36f)
    Box(
        Modifier.testTag(SourceIconTag).size(size).clip(RoundedCornerShape(iconCorner(size))).background(color),
        contentAlignment = Alignment.Center,
    ) {
        // Part of the picture: it follows the tile, not the text size.
        val letter = with(LocalDensity.current) { (size * 0.44f).toSp() }
        TsuzukiText(
            name.firstOrNull { it.isLetterOrDigit() }?.uppercase() ?: "?",
            style = TsuzukiTheme.typography.title1.copy(fontSize = letter, lineHeight = letter * 1.2f, letterSpacing = 0.sp, fontWeight = FontWeight.Bold),
            color = Color.White,
        )
    }
}

@Composable
private fun SourceActions(allSources: String, onAll: () -> Unit) {
    PillButton(
        allSources,
        onAll,
        Modifier.padding(horizontal = TsuzukiSpacing.gutter).padding(top = 4.dp, bottom = 20.dp),
        prominent = false,
    )
}

@Composable
private fun UntrustedRow(extensions: List<Extension.Untrusted>, onReview: () -> Unit) {
    val only = extensions.singleOrNull()
    Row(
        Modifier
            .padding(horizontal = TsuzukiSpacing.gutter)
            .padding(top = 4.dp, bottom = 16.dp)
            .fillMaxWidth()
            .clip(groupRowShape(first = true, last = true))
            .background(TsuzukiTheme.colors.grouped)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        TsuzukiText(
            if (only != null) {
                stringResource(MR.strings.tsuzuki_source_untrusted, only.name)
            } else {
                stringResource(MR.strings.tsuzuki_source_untrusted_many, extensions.size)
            },
            Modifier.weight(1f),
            style = TsuzukiTheme.typography.callout,
        )
        PillButton(stringResource(MR.strings.tsuzuki_source_review), onReview)
    }
}

/** What holding a source offers. */
@Composable
private fun sourceOptions(
    entry: DirectoryEntry,
    shownOnBrowse: Boolean,
    screenModel: BrowseHomeScreenModel,
    onShowOnBrowse: () -> Unit,
): List<Pair<StringResource, () -> Unit>> {
    val navigator = LocalNavigator.currentOrThrow
    val source = entry.source
    val extension = remember(source.id) { source.installedExtension }
    val hasSettings = remember(source.id) { Injekt.get<SourceManager>().get(source.id)?.anyIs<ConfigurableSource>() == true }
    return buildList {
        // The pages MangaDex has besides its listings live in its own source, not on Browse.
        if (isMangaDex(source)) {
            add(MR.strings.tsuzuki_source_mangadex_home to { openMangaDexDestination(navigator, MangaDexDestination.Home) })
            add(MR.strings.tsuzuki_source_mangadex_feed to { openMangaDexDestination(navigator, MangaDexDestination.Feed) })
            add(MR.strings.tsuzuki_source_mangadex_lists to { openMangaDexDestination(navigator, MangaDexDestination.Lists) })
        }
        if (source.supportsLatest) {
            add(MR.strings.latest to { navigator.push(BrowseSourceScreen(source.id, Listing.Latest.query)) })
        }
        val pin = if (entry.item.isPinned) MR.strings.tsuzuki_source_favourite_remove else MR.strings.tsuzuki_source_favourite_add
        add(pin to { screenModel.togglePin(source) })
        if (!shownOnBrowse) add(MR.strings.tsuzuki_source_show_on_browse to onShowOnBrowse)
        if (hasSettings) add(MR.strings.action_settings to { navigator.push(SourcePreferencesScreen(source.id)) })
        if (extension != null) {
            if (entry.item.hasUpdate) add(MR.strings.ext_update to { screenModel.updateExtension(extension) })
            add(MR.strings.label_extension_info to { navigator.push(ExtensionDetailsScreen(extension.pkgName)) })
        }
        if (!source.isLocal()) add(MR.strings.action_disable to { screenModel.toggleDisable(source) })
    }
}

@Composable
private fun SourceOptions(
    entry: DirectoryEntry,
    shownOnBrowse: Boolean,
    screenModel: BrowseHomeScreenModel,
    onShowOnBrowse: () -> Unit,
    onDismiss: () -> Unit,
) {
    val rows = sourceOptions(entry, shownOnBrowse, screenModel, onShowOnBrowse)
    DetentSheet(true, entry.source.name, onDismiss, kind = SheetKind.Picker, material = GlassMaterial.Opaque) {
        rows.forEach { (label, action) ->
            GroupedRow(stringResource(label), onClick = { onDismiss(); action() })
        }
    }
}
