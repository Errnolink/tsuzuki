package dev.errnolink.tsuzuki.ui.details

import dev.errnolink.tsuzuki.ui.shell.SelectionBar
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.absolutePadding
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Dp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.designsystem.Banner
import dev.errnolink.tsuzuki.designsystem.Download
import dev.errnolink.tsuzuki.designsystem.Ellipsis
import dev.errnolink.tsuzuki.designsystem.KasaneSprings
import dev.errnolink.tsuzuki.designsystem.LocalMenuMorphSource
import dev.errnolink.tsuzuki.designsystem.LocalWindowWidthClass
import dev.errnolink.tsuzuki.designsystem.M3Motion
import dev.errnolink.tsuzuki.designsystem.MaterialSymbols
import dev.errnolink.tsuzuki.designsystem.MenuMorphSource
import dev.errnolink.tsuzuki.designsystem.MenuSymbols
import dev.errnolink.tsuzuki.designsystem.ProgressMark
import dev.errnolink.tsuzuki.designsystem.PullDownAction
import dev.errnolink.tsuzuki.designsystem.PullDownConfirmSheet
import dev.errnolink.tsuzuki.designsystem.PullDownMenu
import dev.errnolink.tsuzuki.designsystem.PullDownMenuItem
import dev.errnolink.tsuzuki.designsystem.PullDownSectionDivider
import dev.errnolink.tsuzuki.designsystem.RefreshCw
import dev.errnolink.tsuzuki.designsystem.SegmentedControl
import dev.errnolink.tsuzuki.designsystem.SlidersHorizontal
import dev.errnolink.tsuzuki.designsystem.ToastAction
import dev.errnolink.tsuzuki.designsystem.ToastHostState
import dev.errnolink.tsuzuki.designsystem.TsuzukiIcons
import dev.errnolink.tsuzuki.designsystem.TsuzukiSpacing
import dev.errnolink.tsuzuki.designsystem.TsuzukiText
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.designsystem.coversLendAccent
import dev.errnolink.tsuzuki.designsystem.WindowWidthClass
import dev.errnolink.tsuzuki.designsystem.expressiveCoverColors
import dev.errnolink.tsuzuki.designsystem.glassSource
import dev.errnolink.tsuzuki.designsystem.groupRowShape
import dev.errnolink.tsuzuki.designsystem.menuMorphSource
import dev.errnolink.tsuzuki.designsystem.rememberGlassContext
import dev.errnolink.tsuzuki.designsystem.rememberMenuMorphSource
import dev.errnolink.tsuzuki.mangadex.UnlinkTracker
import dev.errnolink.tsuzuki.mangadex.MangaDexChapterMenu
import dev.errnolink.tsuzuki.mangadex.MangaDexRatingSheet
import dev.errnolink.tsuzuki.mangadex.MangaDexSimilarGrid
import dev.errnolink.tsuzuki.mangadex.rememberMangaDexChapterPresentation
import dev.errnolink.tsuzuki.reader.readerOrigin
import dev.errnolink.tsuzuki.ui.details.gallery.GalleryFacts
import dev.errnolink.tsuzuki.ui.details.gallery.GalleryPageActions
import dev.errnolink.tsuzuki.ui.details.gallery.hasFacts
import eu.kanade.tachiyomi.source.online.all.EHentai
import exh.metadata.metadata.EHentaiSearchMetadata
import dev.errnolink.tsuzuki.ui.details.gallery.GalleryPagesRow
import dev.errnolink.tsuzuki.ui.details.gallery.rememberGalleryPages
import dev.errnolink.tsuzuki.ui.motion.LocalNavigationProgress
import dev.errnolink.tsuzuki.ui.motion.ZoomReveal
import dev.errnolink.tsuzuki.ui.motion.heroDismissDrag
import dev.errnolink.tsuzuki.ui.motion.heroReveal
import dev.errnolink.tsuzuki.ui.shell.DeclareShellTop
import dev.errnolink.tsuzuki.ui.shell.clearOfSides
import dev.errnolink.tsuzuki.ui.shell.fitsWide
import dev.errnolink.tsuzuki.ui.shell.isLowScreen
import dev.errnolink.tsuzuki.ui.shell.ShellActionSheet
import dev.errnolink.tsuzuki.ui.shell.ShellSheetAction
import dev.errnolink.tsuzuki.ui.shell.ShellToasts
import dev.errnolink.tsuzuki.ui.shell.ShellTopAction
import dev.errnolink.tsuzuki.ui.shell.rememberPageTotals
import eu.kanade.domain.manga.model.downloadedFilter
import eu.kanade.presentation.manga.DownloadAction
import eu.kanade.presentation.manga.components.ChapterDownloadAction
import eu.kanade.presentation.manga.components.SearchMetadataChips
import eu.kanade.presentation.util.formatChapterNumber
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.getNameForMangaInfo
import eu.kanade.tachiyomi.source.isIncognitoModeEnabled
import eu.kanade.tachiyomi.source.online.MetadataSource
import eu.kanade.tachiyomi.source.online.all.MangaDex
import eu.kanade.tachiyomi.ui.manga.ChapterList
import eu.kanade.tachiyomi.ui.manga.MangaScreenModel
import eu.kanade.tachiyomi.util.system.copyToClipboard
import eu.kanade.tachiyomi.util.system.openInBrowser
import eu.kanade.tachiyomi.util.system.toast
import exh.md.handlers.AutoAddTrackers
import exh.source.MERGED_SOURCE_ID
import exh.source.getMainSource
import exh.source.isEhBasedManga
import java.time.Instant
import tachiyomi.core.common.preference.TriState
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.model.StubSource
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import tachiyomi.source.local.isLocal
import tachiyomi.core.common.util.lang.launchNonCancellable
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

@Composable
fun MangaScreen(
    state: MangaScreenModel.State.Success,
    toasts: ToastHostState,
    nextUpdate: Instant?,
    isTabletUi: Boolean,
    chapterSwipeStartAction: LibraryPreferences.ChapterSwipeAction,
    chapterSwipeEndAction: LibraryPreferences.ChapterSwipeAction,
    navigateUp: () -> Unit,
    onChapterClicked: (Chapter) -> Unit,
    onDownloadChapter: ((List<ChapterList.Item>, ChapterDownloadAction) -> Unit)?,
    onAddToLibraryClicked: () -> Unit,
    onWebViewClicked: (() -> Unit)?,
    onWebViewLongClicked: (() -> Unit)?,
    onTrackingClicked: () -> Unit,
    onTagSearch: (String) -> Unit,
    onFilterButtonClicked: () -> Unit,
    chapterSettingsMenu: @Composable () -> Unit = {},
    onRefresh: () -> Unit,
    onContinueReading: () -> Unit,
    continueChapter: Chapter?,
    onSearch: (query: String, global: Boolean) -> Unit,
    onCoverClicked: () -> Unit,
    onShareClicked: (() -> Unit)?,
    onDownloadActionClicked: ((DownloadAction) -> Unit)?,
    onEditFetchIntervalClicked: (() -> Unit)?,
    onMigrateClicked: (() -> Unit)?,
    onMetadataViewerClicked: () -> Unit,
    onEditInfoClicked: () -> Unit,
    onRecommendClicked: () -> Unit,
    onMergedSettingsClicked: () -> Unit,
    onMergeClicked: () -> Unit,
    onMergeWithAnotherClicked: () -> Unit,
    onMultiBookmarkClicked: (List<Chapter>, bookmarked: Boolean) -> Unit,
    onMultiMarkAsReadClicked: (List<Chapter>, markAsRead: Boolean) -> Unit,
    onMarkPreviousAsReadClicked: (Chapter) -> Unit,
    onMultiDeleteClicked: (List<Chapter>) -> Unit,
    onChapterSwipe: (ChapterList.Item, LibraryPreferences.ChapterSwipeAction) -> Unit,
    onChapterSelected: (ChapterList.Item, Boolean, Boolean) -> Unit,
    onAllChapterSelected: (Boolean) -> Unit,
    onInvertSelection: () -> Unit,
    getMangaState: @Composable (Manga) -> State<Manga>,
    onClickSourceSettingsClicked: (() -> Unit)?,
    onClearManga: () -> Unit,
    onOpenMangaFolder: (() -> Unit)?,
    onRelatedMangasScreenClick: () -> Unit,
    onRelatedMangaClick: (Manga) -> Unit,
    onRelatedMangaLongClick: (Manga) -> Unit,
    librarySearch: (query: String) -> Unit,
    onSourceClick: () -> Unit,
    coverRatio: MutableFloatState,
    onPaletteClicked: (() -> Unit)? = null,
    onDownloadAllClicked: (() -> Unit)? = null,
    onRemoveDownloadsClicked: (() -> Unit)? = null,
    downloadQueueCount: Int = 0,
    onOpenDownloadQueue: (() -> Unit)? = null,
    /** Null leaves out the pages of a gallery. */
    galleryPageActions: GalleryPageActions? = null,
) {
    val headerListState = rememberLazyListState()
    val bodyListState = rememberLazyListState()
    val twoPane = LocalWindowWidthClass.current == WindowWidthClass.Expanded
    val glass = rememberGlassContext()
    val context = LocalContext.current
    val linkedToPattern = stringResource(MR.strings.tsuzuki_linked_to)
    val undoLabel = stringResource(MR.strings.action_undo)
    val undoScope = rememberCoroutineScope()
    LaunchedEffect(state.manga.id, toasts) {
        AutoAddTrackers.events.collect { event ->
            if (event.mangaId != state.manga.id) return@collect
            toasts.show(
                linkedToPattern.format(event.trackerName),
                action = ToastAction(undoLabel) {
                    // Also when the reader leaves the page at once
                    undoScope.launchNonCancellable { UnlinkTracker().await(event.mangaId, event.trackerId) }
                },
            )
        }
    }
    val dex = rememberMangaDexChapterPresentation(state.manga.id, remember(state.chapters) { state.chapters.map { it.chapter } })
    val chapterPageTotals = rememberPageTotals()
    val chapters = remember(state.processedChapters, dex) { state.processedChapters.filter { dex.isVisible(it.chapter) } }
    val chapterListItems = if (chapters.size == state.processedChapters.size) state.chapterListItems else chapters
    // DET-05: the chapter list keeps the structure it opened with until the stack flight
    // settles — data landing mid-flight never re-lays the page out under the zoom (skeleton
    // rows stay skeletons; a seeded open with its rows final keeps them). Released once, never
    // re-held, so the page leaving again cannot flash skeletons over its rows (back layers
    // read a settled progress by the DET-04 rule in StackTransition).
    val navProgress = LocalNavigationProgress.current
    val flightSettled by remember(state.manga.id) {
        derivedStateOf { navProgress() >= 0.88f }
    }
    var bodyReleased by remember(state.manga.id) { mutableStateOf(!state.chaptersPending) }
    LaunchedEffect(state.manga.id, flightSettled) {
        if (flightSettled) bodyReleased = true
    }
    var preferredGroup by rememberSaveable(state.manga.id) { mutableStateOf(PreferredGroups.get(state.manga.id)) }
    var groupSheetVisible by rememberSaveable(state.manga.id) { mutableStateOf(false) }
    val chapterModelsKey = remember(chapterListItems) { chapterListItems.map { (it as? ChapterList.Item)?.chapter ?: it } }
    val chapterRows = remember(chapterModelsKey, preferredGroup) { groupChapterRows(chapterListItems, preferredGroup) }
    val hasGroupChoice = remember(chapterRows) { chapterRows.any { it is ChapterRowEntry.Group && it.alternates.isNotEmpty() } }
    var openGroups by rememberSaveable(
        state.manga.id,
        stateSaver = listSaver<Set<String>, String>(save = { it.toList() }, restore = { it.toSet() }),
    ) { mutableStateOf(emptySet()) }
    val visibleRows = remember(chapterRows, openGroups) { chapterRows.expanded(openGroups) }
    val rowShapes = remember(visibleRows) {
        BooleanArray(visibleRows.size * 2).apply {
            for (i in visibleRows.indices) {
                this[i * 2] = i == 0 || visibleRows[i - 1] is ChapterRowEntry.Gap
                this[i * 2 + 1] = i == visibleRows.lastIndex || visibleRows[i + 1] is ChapterRowEntry.Gap
            }
        }
    }
    val chapterCount = remember(chapterRows) { chapterRows.count { it is ChapterRowEntry.Group } }
    val visibleContinueChapter = remember(continueChapter, dex, chapters) {
        continueChapter?.takeIf(dex::isVisible)
            ?: chapters.asReversed().firstOrNull { !it.chapter.read && dex.accessMessage(it.chapter) == null }?.chapter
    }
    val unavailablePromptDecision = remember(chapters, dex) {
        unavailableStartPrompt(chapters.map {
            ContinueChapterFact(
                number = it.chapter.chapterNumber,
                read = it.chapter.read,
                readable = dex.accessMessage(it.chapter) == null,
            )
        })
    }
    val unavailableFirst = remember(chapters, dex, unavailablePromptDecision) {
        unavailablePromptDecision?.let { decision ->
            chapters.firstOrNull { it.chapter.chapterNumber == decision.unavailable }?.chapter
        }
    }
    val readableAfterUnavailable = remember(chapters, dex, unavailablePromptDecision) {
        unavailablePromptDecision?.let { decision ->
            chapters.firstOrNull { it.chapter.chapterNumber == decision.readable }
        }
    }
    val selected = remember(state.chapters) { state.chapters.filter { it.selected } }
    val selectedIds = remember(selected) { selected.mapTo(HashSet()) { it.id } }
    val heroTitle = remember { HeroTitleAnchor() }
    val scrolledUnderChrome by remember(headerListState, bodyListState) {
        derivedStateOf {
            dev.errnolink.tsuzuki.ui.shell.scrolledUnder(headerListState.firstVisibleItemIndex, headerListState.firstVisibleItemScrollOffset, 0f) ||
                dev.errnolink.tsuzuki.ui.shell.scrolledUnder(bodyListState.firstVisibleItemIndex, bodyListState.firstVisibleItemScrollOffset, 0f)
        }
    }
    val collapsed by remember(headerListState) {
        derivedStateOf {
            val hero = headerListState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == "hero" }
            dev.errnolink.tsuzuki.designsystem.headerScrolledAway(
                hero?.offset,
                heroTitle.titleBottomInHero ?: hero?.size ?: 0,
                headerListState.firstVisibleItemIndex,
                0,
            )
        }
    }
    val motion = TsuzukiTheme.motion
    var aboutVisible by rememberSaveable(state.manga.id) { mutableStateOf(false) }
    var notesVisible by rememberSaveable(state.manga.id) { mutableStateOf(false) }
    var wholeActions by remember { mutableIntStateOf(Int.MAX_VALUE) }
    var ratingSheetVisible by rememberSaveable(state.manga.id) { mutableStateOf(false) }
    var detailsTab by rememberSaveable(state.manga.id) { mutableIntStateOf(0) }
    var clearConfirmVisible by rememberSaveable(state.manga.id) { mutableStateOf(false) }
    val statusBarInset = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val top = statusBarInset + dev.errnolink.tsuzuki.designsystem.TsuzukiTopBar.bodyHeightDp.dp
    val isMdTitle = remember(state.source.id, state.manga.source) {
        state.source.getMainSource<MetadataSource<*, *>>() is MangaDex || state.manga.source == MERGED_SOURCE_ID
    }
    var heroCoverReady by remember(state.manga.id, state.manga.coverLastModified, state.manga.thumbnailUrl) { mutableStateOf(false) }
    val glow = rememberDetailsGlow(state.manga, heroCoverReady)
    val wide = fitsWide()
    val headerCentered = twoPane && !wide || currentDetailsHeader() == dev.errnolink.tsuzuki.preference.DetailsHeader.CENTERED
    // One wide pane leaves an empty field beside the cover, so the actions and the story stand there.
    val besideFoot = wide && !twoPane && !headerCentered
    val pageWidth = LocalConfiguration.current.screenWidthDp.dp
    val startPane = if (wide) besidePaneWidth(pageWidth) else DetailsStartPaneWidth
    val filterLabels = activeFilterLabels()
    val activeFilters = remember(
        state.manga.downloadedFilter,
        state.manga.unreadFilter,
        state.manga.bookmarkedFilter,
        state.scanlatorFilterActive,
        dex.selected,
        chapters.size,
        state.processedChapters.size,
        filterLabels,
    ) {
        buildList {
            when (state.manga.downloadedFilter) {
                TriState.ENABLED_IS -> add(filterLabels.downloadedOnly)
                TriState.ENABLED_NOT -> add(filterLabels.notDownloaded)
                TriState.DISABLED -> Unit
            }
            when (state.manga.unreadFilter) {
                TriState.ENABLED_IS -> add(filterLabels.unreadOnly)
                TriState.ENABLED_NOT -> add(filterLabels.readOnly)
                TriState.DISABLED -> Unit
            }
            when (state.manga.bookmarkedFilter) {
                TriState.ENABLED_IS -> add(filterLabels.bookmarkedOnly)
                TriState.ENABLED_NOT -> add(filterLabels.notBookmarked)
                TriState.DISABLED -> Unit
            }
            if (state.scanlatorFilterActive) add(filterLabels.scanlatorFilter)
            if (dex.selected.isNotEmpty()) add(dex.selected.joinToString { it.uppercase() })
            if (chapters.size != state.processedChapters.size) add(filterLabels.mangadexFilters)
        }.joinToString(" · ")
    }

    // A group that made every chapter tells no two of them apart.
    val oneGroup = remember(chapters) { chapters.distinctBy { it.chapter.scanlator }.size <= 1 }
    val words = continueWords()
    val dateFormatter = rememberChapterDateFormatter()
    val density = LocalDensity.current
    val bottomInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    var barHeight by remember { mutableStateOf(0.dp) }
    val bottom = bottomInset + if (selected.isEmpty()) {
        24.dp
    } else {
        ((barHeight - bottomInset).coerceAtLeast(0.dp) + 16.dp).coerceAtLeast(88.dp)
    }
    val startOverChapter = if (visibleContinueChapter == null && activeFilters.isEmpty()) chapters.lastOrNull()?.chapter else null
    // T2 (round 11): the tapped tile already knows the next chapter (the library row's continue
    // target) and the cover's dominant colour, so the Continue button is right on the page's first
    // frame instead of arriving as `Continue` and popping to `Continue · Ch. N` ~250 ms later.
    val heroTapSeed = remember(state.manga.id) { dev.errnolink.tsuzuki.ui.motion.MangaHero.tapSeed(state.manga.id) }
    val seededContinueLabel = remember(heroTapSeed, words) { heroTapSeed?.let { continueSeedLabel(it, words) } }
    val chaptersKnown = !state.chaptersPending
    // N12: the last values this page resolved make the second open instant, and before anything is
    // known the button shows no label at all — never a `Continue` that swaps to `Start reading`.
    val rememberedTitle = remember(state.manga.id) { TitlePageMemory.recall(state.manga.id) }
    val nextUpdateText = nextUpdate?.let { stringResource(MR.strings.tsuzuki_next_update, dateFormatter.format(it.toEpochMilli())) }
    val continueLabel: String? = when {
        chaptersKnown -> when {
            visibleContinueChapter == null && activeFilters.isNotEmpty() -> stringResource(MR.strings.tsuzuki_no_matching_chapters)
            visibleContinueChapter == null && startOverChapter != null ->
                stringResource(MR.strings.tsuzuki_start_over) + startOverChapter.takeIf { it.chapterNumber.isFinite() && it.isRecognizedNumber }
                    ?.let { " · " + words.chapterPattern.format(formatChapterNumber(it.chapterNumber)) }.orEmpty()
            visibleContinueChapter == null -> stringResource(MR.strings.tsuzuki_no_unread_chapters)
            visibleContinueChapter.lastPageRead > 0 || state.chapters.any { it.chapter.read } ->
                continueChapterLabel(visibleContinueChapter, words)
            else -> stringResource(MR.strings.tsuzuki_start_reading) +
                continueChapterLabel(visibleContinueChapter, words).removePrefix(words.continueWord)
        }
        seededContinueLabel != null -> seededContinueLabel
        rememberedTitle?.continueLabel != null -> rememberedTitle.continueLabel
        else -> null
    }
    val continueEnabled = if (chaptersKnown) {
        visibleContinueChapter != null || startOverChapter != null
    } else {
        seededContinueLabel != null || rememberedTitle?.continueEnabled == true
    }
    LaunchedEffect(chaptersKnown, chapterCount, continueLabel, continueEnabled, state.isRefreshingData) {
        if (chaptersKnown && (chapterCount > 0 || !state.isRefreshingData)) {
            TitlePageMemory.remember(state.manga.id, chapterCount, continueLabel, continueEnabled)
        }
    }
    var queuedContinue by remember(state.manga.id) { mutableStateOf(false) }
    var unavailablePrompt by remember(state.manga.id) { mutableStateOf(false) }
    // The count the page shows while its own chapter data is still loading: the cached one, else
    // none — the header and metadata reserve the slot instead of guessing (N12).
    val displayChapterCount = when {
        chaptersKnown -> chapterCount
        rememberedTitle?.chapterCount != null -> rememberedTitle.chapterCount
        else -> null
    }

    // DET-11: derive CTA, thumb, and links from one seed & tonal scheme.
    val themeColors = TsuzukiTheme.colors
    val pageSeed = remember(state.manga.id, glow.accent.value) {
        dev.errnolink.tsuzuki.ui.motion.MangaHero.cardColor(state.manga.id)
            ?: dev.errnolink.tsuzuki.ui.motion.MangaHero.peekCardColor(state.manga.id)
            ?: glow.accent.value
    }
    val lendAccent = coversLendAccent()
    val coverColors = pageSeed?.takeIf { lendAccent }?.let { remember(it, themeColors.isDark) { expressiveCoverColors(it, themeColors.isDark) } }
    val pendingActionColor = if (themeColors.isDark) themeColors.selectedFill else themeColors.secondary
    val actionColor = androidx.compose.animation.animateColorAsState(
        targetValue = coverColors?.let { ContinueActionColor.forCover(it.accent, themeColors.accent) } ?: if (lendAccent) pendingActionColor else themeColors.accent,
        animationSpec = if (TsuzukiTheme.motion.reduced) androidx.compose.animation.core.snap() else tween(M3Motion.Short4),
        label = "continueActionColor",
    )
    val unreadCount = remember(chapterRows) {
        chapterRows.count { it is ChapterRowEntry.Group && !it.primary.chapter.read && it.alternates.none { alt -> alt.chapter.read } }
    }
    val runContinue: () -> Unit = {
        val chapter = visibleContinueChapter ?: startOverChapter
        chapter?.let {
            val downloaded = chapters.firstOrNull { entry -> entry.id == it.id }?.isDownloaded == true
            val message = if (downloaded) null else dex.accessMessage(it)
            if (message != null) context.toast(message)
            else if (it == continueChapter) onContinueReading()
            else onChapterClicked(it)
        }
    }
    val openContinue: () -> Unit = {
        if (chaptersKnown) {
            if (unavailableFirst != null && readableAfterUnavailable != null) unavailablePrompt = true else runContinue()
        } else queuedContinue = true
    }
    LaunchedEffect(chaptersKnown) {
        // a tap on the seeded (still loading) button runs as soon as the chapters are in
        if (chaptersKnown && queuedContinue) {
            queuedContinue = false
            runContinue()
        }
    }
    val searchMetadataChips = remember(state.meta, state.manga.genre) { SearchMetadataChips(state.meta, state.source.id, state.manga.genre) }
    val hasTags = searchMetadataChips != null || !state.manga.genre.isNullOrEmpty()
    val expandSuggestions by remember { Injekt.get<eu.kanade.domain.ui.UiPreferences>().expandRelatedMangas() }.collectAsState()
    val menuWords = titleMenuWords()
    val suggestionsEnabled by remember { Injekt.get<eu.kanade.domain.source.service.SourcePreferences>().relatedMangas() }.collectAsState()
    val canSuggest = suggestionsEnabled && state.source !is StubSource && state.manga.source != MERGED_SOURCE_ID
    val mergedActive = state.manga.source == MERGED_SOURCE_ID || state.mergedData != null
    val menuRows = remember(
        canSuggest,
        state.source,
        state.manga.source,
        state.manga.favorite,
        state.showMergeWithAnother,
        state.meta,
        nextUpdateText,
        onPaletteClicked,
        onMergedSettingsClicked,
        onMergeWithAnotherClicked,
        onRefresh,
        onEditInfoClicked,
        onEditFetchIntervalClicked,
        onRelatedMangasScreenClick,
        onRecommendClicked,
        onMetadataViewerClicked,
        onWebViewClicked,
        onWebViewLongClicked,
        onClickSourceSettingsClicked,
        onMigrateClicked,
        onOpenMangaFolder,
        onClearManga,
        hasGroupChoice,
        preferredGroup,
        menuWords,
        hasTags,
        wholeActions,
        onMergeClicked,
        mergedActive,
    ) {
        buildList {
            val titleOptions = buildList {
                if (state.manga.favorite) add(detailMenuAction(menuWords.editTitleInformation, MenuSymbols.Edit, onClick = onEditInfoClicked))
                onEditFetchIntervalClicked?.let { add(detailMenuAction(menuWords.updateSchedule, MenuSymbols.Calendar, subtitle = nextUpdateText, onClick = it)) }
                if (hasGroupChoice) {
                    add(detailMenuAction(menuWords.preferredGroup, MenuSymbols.Group, subtitle = preferredGroup ?: menuWords.automatic, onClick = { groupSheetVisible = true }))
                }
                onOpenMangaFolder?.let { add(detailMenuAction(menuWords.openDownloadFolder, MenuSymbols.Folder, onClick = it)) }
                if (mergedActive) {
                    add(detailMenuAction(menuWords.sourcesAndMergeSettings, MenuSymbols.Link, onClick = onMergedSettingsClicked))
                }
                if (state.showMergeWithAnother) {
                    add(detailMenuAction(menuWords.mergeWithAnotherTitle, MenuSymbols.Link, onClick = onMergeWithAnotherClicked))
                }
                onClickSourceSettingsClicked?.let { add(detailMenuAction(menuWords.sourceSettings, MaterialSymbols.Settings, group = 1, onClick = it)) }
                if (state.meta != null) add(detailMenuAction(menuWords.sourceMetadata, MenuSymbols.Info, group = 1, onClick = onMetadataViewerClicked))
                if (BuildConfig.DEBUG) {
                    onPaletteClicked?.let { add(detailMenuAction(menuWords.palette, MenuSymbols.Palette, group = 1, onClick = it)) }
                }
            }
            // Edit categories and Remove from library are in the menu of the Library button, which always has a place beside Continue.
            add(TitleMenuRow(detailMenuAction(menuWords.notes, MenuSymbols.Notes, group = 0, onClick = { notesVisible = true })))
            if (titleOptions.isNotEmpty()) {
                add(TitleMenuRow(PullDownAction(label = menuWords.titleOptions, icon = MenuSymbols.Options, group = 0, submenu = titleOptions, onClick = {})))
            }
            onMigrateClicked?.let { add(TitleMenuRow(detailMenuAction(menuWords.migrate, MenuSymbols.Migrate, group = 0, onClick = it), opensPage = true)) }
            // Only while it finds no whole place beside Continue.
            if (wholeActions <= MergeAction) {
                add(TitleMenuRow(detailMenuAction(if (mergedActive) menuWords.sources else menuWords.merge, MenuSymbols.Link, group = 0, onClick = onMergeClicked)))
            }
            // Without a synopsis nothing on the page leads to the tags.
            if (hasTags && state.manga.description.isNullOrBlank()) {
                add(TitleMenuRow(detailMenuAction(menuWords.tags, MenuSymbols.Label, group = 1, onClick = { aboutVisible = true })))
            }
            if (canSuggest) {
                add(TitleMenuRow(detailMenuAction(menuWords.relatedTitles, MenuSymbols.Related, group = 1, onClick = onRelatedMangasScreenClick), opensPage = true))
            }
            add(TitleMenuRow(detailMenuAction(menuWords.recommendations, MenuSymbols.Recommend, group = 1, onClick = onRecommendClicked), opensPage = true))
            onWebViewClicked?.let { add(TitleMenuRow(detailMenuAction(menuWords.openInBrowser, MenuSymbols.Globe, group = 2, onClick = it))) }
            onWebViewLongClicked?.let { add(TitleMenuRow(detailMenuAction(menuWords.copyLink, MenuSymbols.Copy, group = 2, onClick = it))) }
            add(TitleMenuRow(detailMenuAction(menuWords.clearTitleData, MenuSymbols.Clear, group = 3, destructive = true, onClick = { clearConfirmVisible = true })))
        }
    }
    // The top row keeps an action while its words are the same, so the rows are read when they are drawn.
    val currentMenuRows by rememberUpdatedState(menuRows)
    BackHandler(selected.isNotEmpty()) { onAllChapterSelected(false) }
    BackHandler(enabled = aboutVisible || ratingSheetVisible) { aboutVisible = false; ratingSheetVisible = false }
    val detailsActionRow: @Composable (Modifier) -> Unit = { modifier ->
        DetailsActionRow(
            edgeInset = if (besideFoot) 0.dp else EdgeInset,
            mangaId = state.manga.id,
            mangaTitle = state.manga.title,
            sourceId = state.source.id,
            continueLabel = continueLabel,
            continueEnabled = continueEnabled,
            actionColor = { if (chaptersKnown || pageSeed != null || !lendAccent) actionColor.value else pendingActionColor },
            onContinueClick = openContinue,
            inLibrary = state.manga.favorite,
            onAddToLibrary = onAddToLibraryClicked,
            hasLoggedInTrackers = state.hasLoggedInTrackers,
            onOpenTrackingSettings = onTrackingClicked,
            trackingCount = state.trackingCount,
            mergedActive = mergedActive,
            onMergeClick = onMergeClicked,
            notesEditor = { onDone -> DetailsNotesEditor(manga = state.manga, onDone = onDone) },
            onRemoveFromLibrary = onAddToLibraryClicked,
            onWholeActions = { wholeActions = it },
            modifier = modifier,
        )
    }
    // With two panes the related titles stand beside the chapters, so they are never in the way.
    val relatedLast = !twoPane
    val relatedItems: LazyListScope.() -> Unit = {
        val related = state.relatedMangasSorted
        if (canSuggest && expandSuggestions && !related.isNullOrEmpty()) {
            item("related") {
                dev.errnolink.tsuzuki.designsystem.SectionHeader(
                    menuWords.relatedTitles,
                    Modifier.fillMaxWidth().clickable(onClick = onRelatedMangasScreenClick)
                        .padding(start = TsuzukiTheme.spacing.gutter, end = TsuzukiTheme.spacing.gutter, top = 22.dp, bottom = 6.dp),
                    titleStyle = TsuzukiTheme.typography.callout.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold),
                    titleColor = TsuzukiTheme.colors.text,
                    onAction = onRelatedMangasScreenClick,
                    actionChevron = true,
                )
                RelatedTitlesRow(
                    related = related,
                    getManga = getMangaState,
                    onMangaClick = onRelatedMangaClick,
                    onMangaLongClick = onRelatedMangaLongClick,
                    paneWidth = startPane.takeIf { wide && twoPane && !isLowScreen() },
                )
            }
        }
    }
    val galleryPages = if (galleryPageActions == null) null else rememberGalleryPages(state.source, remember(state.chapters) { state.chapters.map { it.chapter } })
    // The row is away when the pages could not be had, so what brings it back is the reader's own pull
    LaunchedEffect(galleryPages, state.isRefreshingData) {
        if (!state.isRefreshingData && galleryPages?.failure != null) galleryPages.load()
    }
    val showsPages = galleryPages != null && galleryPages.failure == null && bodyReleased && !state.chaptersPending
    val galleryFacts = (state.meta as? EHentaiSearchMetadata)?.takeIf { state.source is EHentai && !state.chaptersPending && it.hasFacts }
    val showsSynopsis = !state.manga.description.isNullOrBlank()
    val heroGlow: @Composable Modifier.(Dp) -> Modifier = { topInset ->
        detailsHeroGlow(
            glow = glow,
            topInset = topInset,
            isDark = TsuzukiTheme.colors.isDark,
            backgroundColor = TsuzukiTheme.colors.background,
            strength = if (dev.errnolink.tsuzuki.ui.motion.MangaHero.cardColor(state.manga.id) != null) CardGlowStrength else 1f,
        )
    }
    val headerItems = 1 + (if (!headerCentered && !besideFoot) 1 else 0) + (if (showsSynopsis && !besideFoot) 1 else 0) +
        (if (galleryFacts != null) 1 else 0) + (if (showsPages) 1 else 0) +
        if (!relatedLast && canSuggest && expandSuggestions && !state.relatedMangasSorted.isNullOrEmpty()) 1 else 0
    KeepChapterPlace(state.manga.id, DetailsPlace(twoPane, besideFoot, headerItems), headerListState, bodyListState)
    val detailsHeaderItems: LazyListScope.() -> Unit = {
        item("hero") {
            Box(
                heroTitle.hero(Modifier)
                    .fillMaxWidth()
                    // Two panes and a cutout would cut the light, so a wide page wears it as a whole.
                    .then(if (wide) Modifier else Modifier.heroGlow(top)),
            ) {
                androidx.compose.runtime.CompositionLocalProvider(LocalHeroTitleAnchor provides heroTitle) {
                    Box(Modifier.heroReveal(state.manga.id, ZoomReveal.Header)) {
                        if (headerCentered) {
                            MangaInfoHeaderApple(
                                appBarPadding = 0.dp,
                                manga = state.manga,
                                accent = glow.accent.value.takeIf { lendAccent && dev.errnolink.tsuzuki.ui.motion.MangaHero.cardColor(state.manga.id) == null },
                                sourceName = state.source.getNameForMangaInfo(state.mergedData?.sources),
                                sourceLanguage = state.source.lang.uppercase(),
                                isStubSource = state.source is StubSource,
                                isSourceIncognito = state.source.isIncognitoModeEnabled(),
                                onCoverClick = onCoverClicked,
                                doSearch = onSearch,
                                librarySearch = librarySearch,
                                onSourceClick = onSourceClick,
                                coverRatio = coverRatio,
                                onCoverLoaded = { heroCoverReady = true },
                                chapterCount = displayChapterCount,
                                mergedSourceCount = state.mergedData?.sources?.count { it.id != MERGED_SOURCE_ID } ?: 0,
                                actionRow = { detailsActionRow(Modifier) },
                            )
                        } else {
                            MangaInfoBox(
                                isTabletUi = isTabletUi, appBarPadding = 0.dp, manga = state.manga,
                                sourceName = state.source.getNameForMangaInfo(state.mergedData?.sources),
                                isStubSource = state.source is StubSource,
                                isSourceIncognito = state.source.isIncognitoModeEnabled(),
                                onCoverClick = onCoverClicked, doSearch = onSearch, librarySearch = librarySearch,
                                onSourceClick = onSourceClick, coverRatio = coverRatio,
                                showMangaDexRating = isMdTitle,
                                mergedSourceCount = state.mergedData?.sources?.count { it.id != MERGED_SOURCE_ID } ?: 0,
                                onRatingClick = { ratingSheetVisible = true },
                                onCoverLoaded = { heroCoverReady = true },
                                paneWidth = startPane.takeIf { wide && twoPane },
                                story = if (!besideFoot || !showsSynopsis) null else {
                                    { SynopsisPreview(state.manga, { aboutVisible = true }, hasTags, lines = Int.MAX_VALUE) }
                                },
                                foot = if (!besideFoot) null else {
                                    { detailsActionRow(Modifier) }
                                },
                            )
                        }
                    }
                }
            }
        }
        if (!headerCentered && !besideFoot) {
            item("actions") {
                detailsActionRow(
                    Modifier
                        .heroReveal(state.manga.id, ZoomReveal.Actions)
                        .padding(top = 16.dp),
                )
            }
        }
        if (showsSynopsis && !besideFoot) item("synopsis") {
            SynopsisPreview(
                manga = state.manga,
                onOpenAbout = { aboutVisible = true },
                hasTags = hasTags,
                // Without covers below it the pane is the story's.
                lines = if (!wide || !twoPane || isLowScreen()) 2 else if (canSuggest && expandSuggestions && !state.relatedMangasSorted.isNullOrEmpty()) 5 else 12,
                modifier = Modifier
                    .heroReveal(state.manga.id, ZoomReveal.Actions)
                    .padding(start = TsuzukiTheme.spacing.gutter, end = TsuzukiTheme.spacing.gutter, top = 14.dp),
            )
        }
        if (galleryFacts != null) item("gallery-facts") {
            GalleryFacts(
                galleryFacts,
                galleryPageActions?.onUploader,
                Modifier.padding(start = TsuzukiTheme.spacing.gutter, end = TsuzukiTheme.spacing.gutter, top = 16.dp),
            )
        }
        if (showsPages) item("gallery-pages") { GalleryPagesRow(galleryPages!!, galleryPageActions!!, state.isRefreshingData) }
        if (!relatedLast) relatedItems()
    }
    val detailsBodyItems: LazyListScope.() -> Unit = {
        if (isMdTitle) {
            item("segmented") {
                SegmentedControl(
                    options = listOf(stringResource(MR.strings.chapters), stringResource(MR.strings.tsuzuki_similar)),
                    selectedIndex = detailsTab,
                    onSelect = { detailsTab = it },
                    modifier = Modifier
                        .heroReveal(state.manga.id, ZoomReveal.Body)
                        .fillMaxWidth()
                        .padding(horizontal = TsuzukiTheme.spacing.gutter, vertical = 12.dp),
                )
            }
        }
        if (detailsTab == 1 && isMdTitle) {
            item("similar") {
                Box(
                    Modifier
                        .animateItem(
                            fadeInSpec = if (motion.reduced) snap() else tween(M3Motion.Medium1, delayMillis = M3Motion.Short2, easing = M3Motion.Standard),
                            placementSpec = null,
                            fadeOutSpec = if (motion.reduced) snap() else tween(M3Motion.Short2, easing = M3Motion.Standard),
                        )
                        .fillParentMaxHeight(),
                ) {
                    MangaDexSimilarGrid(mangaId = state.manga.id, modifier = Modifier.fillMaxSize())
                }
            }
        } else {
            item(key = "chapters-header") {
                ChapterHeaderRow(
                    count = displayChapterCount,
                    summary = activeFilters,
                    checking = state.isRefreshingData && !state.chaptersPending,
                    onRefresh = onRefresh.takeIf { !state.isRefreshingData },
                    onDownloadActionClicked = onDownloadActionClicked,
                    onDownloadAllClicked = onDownloadAllClicked,
                    onRemoveDownloadsClicked = onRemoveDownloadsClicked,
                    downloadQueueCount = downloadQueueCount,
                    onOpenDownloadQueue = onOpenDownloadQueue,
                    onFilterClick = onFilterButtonClicked,
                    chapterSettingsMenu = chapterSettingsMenu,
                    modifier = Modifier
                        .heroReveal(state.manga.id, ZoomReveal.Body)
                        .animateItem(
                            fadeInSpec = if (motion.reduced) snap() else tween(M3Motion.Medium1, delayMillis = M3Motion.Short2, easing = M3Motion.Standard),
                            placementSpec = null,
                            fadeOutSpec = if (motion.reduced) snap() else tween(M3Motion.Short2, easing = M3Motion.Standard),
                        )
                        .padding(start = TsuzukiSpacing.gutter, end = TsuzukiSpacing.gutter, top = 10.dp, bottom = 8.dp),
                )
            }
            // DET-05 / zoom guide: the list area stays empty while the zoom moves; skeleton rows
            // only once it settled with chapters still loading, and real rows fade in after it.
            if (state.chaptersPending && bodyReleased) {
                items(count = 6, key = { "chapter-skeleton-$it" }) { index ->
                    DetailChapterRowSkeleton(index, Modifier.padding(horizontal = TsuzukiSpacing.gutter))
                }
            }
            // DET-05: the empty banner and the real rows arrive only once the flight settled.
            if (bodyReleased && chapters.isEmpty() && !state.chaptersPending) {
                item("empty") {
                    Banner(
                        when {
                            state.isRefreshingData || !state.manga.initialized -> stringResource(MR.strings.tsuzuki_loading_chapters)
                            activeFilters.isNotEmpty() -> stringResource(MR.strings.tsuzuki_no_chapters_match, activeFilters)
                            else -> stringResource(MR.strings.tsuzuki_no_chapters_found_refresh)
                        },
                        Modifier.padding(20.dp),
                        actionLabel = if (activeFilters.isNotEmpty()) stringResource(MR.strings.action_filter) else stringResource(MR.strings.action_webview_refresh),
                        onAction = if (activeFilters.isNotEmpty()) onFilterButtonClicked else onRefresh,
                    )
                }
            }
            if (bodyReleased) itemsIndexed(
                visibleRows,
                key = { _, row -> row.key },
                contentType = { _, row -> row !is ChapterRowEntry.Gap },
            ) { index, row ->
                val item = when (row) {
                    is ChapterRowEntry.Gap -> null
                    is ChapterRowEntry.Group -> row.primary
                    is ChapterRowEntry.Alternate -> row.item
                }
                if (row is ChapterRowEntry.Gap || item == null) {
                    TsuzukiText(
                        pluralStringResource(MR.plurals.missing_chapters, (row as ChapterRowEntry.Gap).missing.count, (row as ChapterRowEntry.Gap).missing.count),
                        Modifier.padding(horizontal = 36.dp, vertical = 12.dp),
                        TsuzukiTheme.typography.footnote,
                        TsuzukiTheme.colors.secondary,
                    )
                } else {
                    val haptics = TsuzukiTheme.haptics
                    val child = state.mergedData?.manga?.get(item.chapter.mangaId)
                    val roundedTop = rowShapes.getOrElse(index * 2) { true }
                    val roundedBottom = rowShapes.getOrElse(index * 2 + 1) { true }
                    val group = row as? ChapterRowEntry.Group
                    val alternates = group?.alternates?.size ?: 0
                    val groupOpen = group != null && group.key in openGroups
                    MangaChapterListItem(
                        modifier = Modifier
                            .animateItem(
                                fadeInSpec = if (motion.reduced) snap() else tween(dev.errnolink.tsuzuki.designsystem.M3Motion.Short3, easing = dev.errnolink.tsuzuki.designsystem.M3Motion.Standard),
                                placementSpec = if (motion.reduced) snap() else KasaneSprings.tab(),
                                fadeOutSpec = if (motion.reduced) snap() else tween(dev.errnolink.tsuzuki.designsystem.M3Motion.Short3, easing = dev.errnolink.tsuzuki.designsystem.M3Motion.Standard),
                            )
                            // One inset grouped container: 16 dp side margins, 20 dp continuous
                            // corners on the first and last rows of each run.
                            .padding(horizontal = TsuzukiSpacing.gutter)
                            .then(if (!twoPane) Modifier.readerOrigin() else Modifier),
                        shape = groupRowShape(roundedTop, roundedBottom),
                        numbered = ChapterLabel.splitNumber(item.chapter.name, item.chapter.chapterNumber, state.manga.displayMode == Manga.CHAPTER_DISPLAY_NUMBER),
                        title = chapterRowTitle(item.chapter.name, item.chapter.chapterNumber, state.manga.displayMode == Manga.CHAPTER_DISPLAY_NUMBER, chapterRowStrings()),
                        date = item.chapter.dateUpload.takeIf { it > 0 }?.let { if (state.manga.isEhBasedManga()) dateFormatter.formatVersion(it) else dateFormatter.format(it) },
                        lastPageRead = item.chapter.lastPageRead.takeIf { it > 0 && (!item.chapter.read || state.alwaysShowReadingProgress) },
                        pageTotal = chapterPageTotals[item.chapter.id],
                        scanlator = item.chapter.scanlator.takeUnless { oneGroup },
                        otherGroups = if (groupOpen) 0 else alternates,
                        unavailable = dex.unavailable(item.chapter),
                        languageLabel = dex.languageLabel(item.chapter),
                        sourceName = item.sourceName ?: child?.let { manga -> state.mergedData.sources.firstOrNull { it.id == manga.source }?.name ?: stringResource(MR.strings.tsuzuki_source_fallback, manga.source) },
                        read = item.chapter.read, bookmark = item.chapter.bookmark, selected = item.id in selectedIds,
                        selectionMode = selected.isNotEmpty(),
                        downloadIndicatorEnabled = selected.isEmpty() && !(child ?: state.manga).isLocal(),
                        downloadStateProvider = { item.downloadState }, downloadProgressProvider = { item.downloadProgress },
                        chapterSwipeStartAction = chapterSwipeStartAction, chapterSwipeEndAction = chapterSwipeEndAction,
                        onLongClick = { haptics.lift(); onChapterSelected(item, item.id !in selectedIds, true) },
                        onClick = {
                            if (selected.isNotEmpty()) onChapterSelected(item, item.id !in selectedIds, false)
                            else {
                                val message = if (item.isDownloaded) null else dex.accessMessage(item.chapter)
                                if (message != null) context.toast(message) else onChapterClicked(item.chapter)
                            }
                        },
                        onDownloadClick = onDownloadChapter?.let { action -> { action(listOf(item), it) } },
                        onChapterSwipe = { onChapterSwipe(item, it) },
                        nested = row is ChapterRowEntry.Alternate,
                        actions = {
                            if (group != null && alternates > 0 && selected.isEmpty()) {
                                ChapterGroupToggle(
                                    open = groupOpen,
                                    alternates = alternates,
                                    onToggle = { openGroups = if (groupOpen) openGroups - group.key else openGroups + group.key },
                                )
                            }
                            val source = child?.let { manga -> state.mergedData.sources.firstOrNull { it.id == manga.source } } ?: state.source
                            if (selected.isEmpty() && source.getMainSource<MetadataSource<*, *>>() is MangaDex) {
                                MangaDexChapterMenu(item.chapter)
                            }
                        },
                    )
                }
            }
        }
    }
    val selection = if (selected.isEmpty()) null else chapterSelection(
        selected = selected,
        onRead = { read -> onMultiMarkAsReadClicked(selected.map { it.chapter }, read) },
        onBookmark = { bookmark -> onMultiBookmarkClicked(selected.map { it.chapter }, bookmark) },
        onPrevious = { onMarkPreviousAsReadClicked(selected.single().chapter) },
        onDownload = onDownloadChapter?.let { action -> { action(selected, ChapterDownloadAction.START) } },
        onDelete = { onMultiDeleteClicked(selected.map { it.chapter }) },
        onSelectAll = { onAllChapterSelected(true) },
        onInvert = onInvertSelection,
        onEnd = { onAllChapterSelected(false) },
    )
    DeclareShellTop(
        title = state.manga.title,
        glass = glass,
        navigateUp = navigateUp,
        actions = buildList {
            onShareClicked?.let { add(ShellTopAction(stringResource(MR.strings.action_share), TsuzukiIcons.Share, it)) }
            add(
                ShellTopAction(
                    stringResource(MR.strings.tsuzuki_more_title_actions),
                    TsuzukiIcons.Ellipsis,
                    {},
                    menuTitle = state.manga.title,
                    menu = menuRows.map { it.action },
                    menuRows = { dismiss -> TitleMenuRows(currentMenuRows, dismiss) },
                    menuWidth = titleMenuWidth(),
                ),
            )
        },
        inlineTitle = { if (collapsed) 1f else 0f },
        selection = selection,
        scrolledUnder = scrolledUnderChrome,
        tint = pageSeed,
    )
    val dismissListState = if (twoPane) bodyListState else headerListState
    DetailsCardTheme(state.manga.id) {
    val chaptersWidth = (if (twoPane) pageWidth - startPane else pageWidth) - TsuzukiSpacing.gutter * 2
    CompositionLocalProvider(
        dev.errnolink.tsuzuki.designsystem.LocalGlassContext provides glass,
        LocalWideChapterRows provides (wide && chaptersWidth >= WideChapterRow * LocalDensity.current.fontScale.coerceAtMost(1.25f)),
    ) {
    Box(Modifier.fillMaxSize().background(TsuzukiTheme.colors.background)) {
        // The glow lies behind both panes, so the glass sees the whole page at once and not each pane by itself.
        Box(Modifier.fillMaxSize().then(if (wide) Modifier.glassSource(glass).heroGlow(0.dp) else Modifier).clearOfSides().heroDismissDrag { !dismissListState.canScrollBackward && selected.isEmpty() }) {
            if (twoPane) {
                DetailsTwoPane(
                    headerState = headerListState,
                    bodyState = bodyListState,
                    glass = glass.takeUnless { wide },
                    contentPadding = PaddingValues(top = top, bottom = bottom),
                    startWidth = startPane,
                    header = detailsHeaderItems,
                    body = detailsBodyItems,
                )
            } else {
                LazyColumn(
                    flingBehavior = dev.errnolink.tsuzuki.designsystem.tsuzukiFlingBehavior(),
                    state = headerListState,
                    modifier = Modifier.fillMaxSize().then(if (wide) Modifier else Modifier.glassSource(glass)),
                    contentPadding = PaddingValues(top = top, bottom = bottom),
                ) {
                    detailsHeaderItems()
                    detailsBodyItems()
                    if (relatedLast && bodyReleased && !state.chaptersPending && !(isMdTitle && detailsTab == 1)) relatedItems()
                }
            }
        }
        // Beside the title's own column it stands under the chapters it is about, and covers no button of the title.
        Box(
            Modifier.align(Alignment.BottomEnd).then(if (twoPane) Modifier.width(pageWidth - startPane) else Modifier.fillMaxWidth()),
            contentAlignment = Alignment.BottomCenter,
        ) {
            SelectionBar(selection, glass, onHeight = { barHeight = it })
        }
        ShellToasts(
            toasts,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = bottom),
        )
    }
    }
    // The page's own sheets ride the same cover scheme as the page beneath them (U1: one accent
    // per screen — their links, chips and checkmarks follow the cover accent, not the app's blue).
    DetailsAboutSheet(
        visible = aboutVisible,
        manga = state.manga,
        searchMetadataChips = searchMetadataChips,
        showMangaDexSection = isMdTitle,
        mangaId = state.manga.id,
        onDismissRequest = { aboutVisible = false },
        onTagSearch = onTagSearch,
        onCopyTagToClipboard = { context.copyToClipboard(it, it) },
        doSearch = onSearch,
    )
    MangaDexRatingSheet(
        mangaId = state.manga.id,
        visible = ratingSheetVisible,
        onDismissRequest = { ratingSheetVisible = false },
    )
    // From the menu the card has no button to pour out of, so it opens from its own middle.
    dev.errnolink.tsuzuki.designsystem.LiquidCard(
        visible = notesVisible,
        source = dev.errnolink.tsuzuki.designsystem.rememberMenuMorphSource(borderless = true),
        onDismissRequest = { notesVisible = false },
    ) {
        DetailsNotesEditor(manga = state.manga, onDone = { notesVisible = false })
    }
    PullDownConfirmSheet(
        visible = clearConfirmVisible,
        title = stringResource(MR.strings.tsuzuki_clear_data_title),
        message = stringResource(MR.strings.tsuzuki_clear_data_message),
        confirmLabel = stringResource(MR.strings.tsuzuki_clear),
        onConfirm = onClearManga,
        onDismissRequest = { clearConfirmVisible = false },
    )
    if (unavailablePrompt && unavailableFirst != null && readableAfterUnavailable != null) {
        DetailDialog(
            title = stringResource(MR.strings.tsuzuki_unavailable_chapter_title, formatChapterNumber(unavailableFirst.chapterNumber)),
            onDismissRequest = { unavailablePrompt = false },
            confirmLabel = stringResource(MR.strings.tsuzuki_start_from_chapter, formatChapterNumber(readableAfterUnavailable.chapter.chapterNumber)),
            onConfirm = {
                unavailablePrompt = false
                onChapterClicked(readableAfterUnavailable.chapter)
            },
        ) {
            TsuzukiText(stringResource(MR.strings.tsuzuki_unavailable_chapter_message, formatChapterNumber(readableAfterUnavailable.chapter.chapterNumber)))
        }
    }
    val automaticCurrentLabel = stringResource(MR.strings.tsuzuki_automatic_current)
    val automaticLabel = stringResource(MR.strings.zoom_start_automatic)
    val currentSuffix = stringResource(MR.strings.tsuzuki_current_suffix)
    val groupChoices = remember(chapterListItems) { scanlatorGroups(chapterListItems) }
    ShellActionSheet(
        visible = groupSheetVisible,
        title = stringResource(MR.strings.tsuzuki_open_chapters_from),
        actions = buildList {
            add(
                ShellSheetAction(if (preferredGroup == null) automaticCurrentLabel else automaticLabel) {
                    PreferredGroups.set(state.manga.id, null)
                    preferredGroup = null
                },
            )
            groupChoices.forEach { group ->
                val current = group.name.equals(preferredGroup, ignoreCase = true)
                add(
                    ShellSheetAction(
                        group.name + " · " + pluralStringResource(MR.plurals.manga_num_chapters, group.chapters, group.chapters) +
                            if (current) currentSuffix else "",
                    ) {
                        PreferredGroups.set(state.manga.id, group.name)
                        preferredGroup = group.name
                    },
                )
            }
        },
        onDismissRequest = { groupSheetVisible = false },
    )
    }
}

/** How the page is laid out, and how many items stand before the chapters. */
internal data class DetailsPlace(val twoPane: Boolean, val besideFoot: Boolean, val headerItems: Int)

/** The chapter that is first on the list, by its place among the chapters; 0 and less is above them. */
internal fun chapterAt(place: DetailsPlace, header: Int, body: Int): Int = if (place.twoPane) body else header - place.headerItems

/** Chapters have a list of their own in two panes and share one in a single pane: the place among them goes along. */
@Composable
private fun KeepChapterPlace(mangaId: Long, place: DetailsPlace, header: LazyListState, body: LazyListState) {
    var last by rememberSaveable(
        mangaId,
        stateSaver = listSaver<DetailsPlace, Any>(
            save = { listOf(it.twoPane, it.besideFoot, it.headerItems) },
            restore = { DetailsPlace(it[0] as Boolean, it[1] as Boolean, it[2] as Int) },
        ),
    ) { mutableStateOf(place) }
    // Before the first layout, which would cut an index the other list does not have.
    SideEffect {
        if (last.twoPane != place.twoPane || last.besideFoot != place.besideFoot) {
            val chapter = chapterAt(last, header.firstVisibleItemIndex, body.firstVisibleItemIndex)
            val offset = (if (last.twoPane) body else header).firstVisibleItemScrollOffset
            when {
                place.twoPane -> {
                    body.requestScrollToItem(chapter.coerceAtLeast(0), if (chapter > 0) offset else 0)
                    if (chapter >= 0) header.requestScrollToItem(0)
                }
                chapter > 0 -> header.requestScrollToItem(place.headerItems + chapter, offset)
            }
        }
        last = place
    }
}

/** Description preview with a trailing accent "more" that opens the About sheet. */
@Composable
internal fun SynopsisPreview(
    manga: Manga,
    onOpenAbout: () -> Unit,
    hasTags: Boolean,
    modifier: Modifier = Modifier,
    lines: Int = 2,
) {
    val description = manga.description
    if (description.isNullOrBlank()) {
        // Source galleries (E-Hentai) carry tags but no description; without a trigger the
        // About sheet, the only place tag chips render, would be unreachable.
        if (!hasTags) return
        TsuzukiText(
            stringResource(MR.strings.tsuzuki_tags),
            style = TsuzukiTheme.typography.callout,
            color = TsuzukiTheme.colors.accent,
            modifier = modifier.fillMaxWidth().clickable(onClick = onOpenAbout),
        )
        return
    }
    val context = LocalContext.current
    val accent = TsuzukiTheme.colors.accent
    val blocks = remember(description) { parseDescriptionBlocks(description) }
    val annotated = remember(blocks, accent) {
        descriptionAnnotated(blocks, accent) { url -> context.openInBrowser(url) }
    }
    var truncated by remember(description) { mutableStateOf(false) }
    var moreWidthPx by remember { mutableIntStateOf(0) }
    var lastLineTopPx by remember { mutableIntStateOf(-1) }
    // The side where the words end: that of their own script, not that of the app's language.
    var endsLeft by remember(description) { mutableStateOf(false) }
    val showMore = truncated || blocks.size > 1
    Box(modifier.fillMaxWidth().clickable(onClick = onOpenAbout)) {
        androidx.compose.foundation.text.BasicText(
            text = annotated,
            style = TsuzukiTheme.typography.callout.copy(color = TsuzukiTheme.colors.secondary, textDirection = TextDirection.Content),
            maxLines = lines,
            overflow = TextOverflow.Ellipsis,
            inlineContent = remember(accent) { descriptionInlineContent(accent) },
            onTextLayout = { result ->
                truncated = result.hasVisualOverflow
                lastLineTopPx = if (result.lineCount > 0) result.getLineTop(result.lineCount - 1).toInt() else -1
                if (result.lineCount > 0) {
                    endsLeft = result.getParagraphDirection(result.getLineStart(result.lineCount - 1)) == ResolvedTextDirection.Rtl
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithContent {
                    drawContent()
                    if (showMore && moreWidthPx > 0) {
                        val fadeWidth = moreWidthPx + 24.dp.toPx()
                        val fade = fadeWidth.coerceAtMost(size.width)
                        val end = if (endsLeft) 0f else size.width
                        val lineTop = if (lastLineTopPx >= 0) lastLineTopPx.toFloat() else (size.height * 0.5f)
                        drawRect(
                            brush = Brush.horizontalGradient(
                                0f to Color.Black,
                                0.35f to Color.Transparent,
                                1f to Color.Transparent,
                                startX = if (endsLeft) fade else size.width - fade,
                                endX = end,
                            ),
                            topLeft = Offset(if (endsLeft) 0f else size.width - fade, lineTop),
                            size = Size(fade, (size.height - lineTop).coerceAtLeast(0f)),
                            blendMode = BlendMode.DstIn,
                        )
                    }
                },
        )
        if (showMore) {
            TsuzukiText(
                text = stringResource(MR.strings.label_more).lowercase(),
                modifier = Modifier
                    .align(if (endsLeft) AbsoluteAlignment.BottomLeft else AbsoluteAlignment.BottomRight)
                    .onSizeChanged { moreWidthPx = it.width }
                    .then(if (endsLeft) Modifier.absolutePadding(right = 24.dp) else Modifier.absolutePadding(left = 24.dp)),
                style = TsuzukiTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                color = accent,
            )
        }
    }
}

@Composable
private fun ChapterHeaderRow(
    count: Int?,
    summary: String,
    checking: Boolean,
    onRefresh: (() -> Unit)?,
    onDownloadActionClicked: ((DownloadAction) -> Unit)?,
    onDownloadAllClicked: (() -> Unit)?,
    onRemoveDownloadsClicked: (() -> Unit)?,
    downloadQueueCount: Int = 0,
    onOpenDownloadQueue: (() -> Unit)? = null,
    onFilterClick: () -> Unit,
    chapterSettingsMenu: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    var downloadsExpanded by remember { mutableStateOf(false) }
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            // DET-12/C-plural: the real count (pluralised — "1 chapter") cross-fades in a slot
            // reserved at the skeleton's size, so it neither pops nor reflows the row.
            ChapterCountSlot(known = count != null, skeletonWidth = 96.dp, skeletonHeight = 18.dp) {
                if (count != null) {
                    TsuzukiText(
                        pluralStringResource(MR.plurals.manga_num_chapters, count, count),
                        style = TsuzukiTheme.typography.headline,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (checking) {
                Spacer(Modifier.width(8.dp))
                ProgressMark(0f, stringResource(MR.strings.tsuzuki_checking_for_new_chapters), Modifier.size(16.dp))
            }
            if (summary.isNotEmpty()) {
                Spacer(Modifier.width(8.dp))
                TsuzukiText(
                    summary,
                    Modifier.weight(1f, fill = false),
                    TsuzukiTheme.typography.footnote,
                    TsuzukiTheme.colors.secondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (onRefresh != null) {
            // Refresh moved out of the top capsule; it sits beside the download and filter
            // buttons in the chapter header row, the same size and style.
            DetailIcon(stringResource(MR.strings.tsuzuki_check_for_new_chapters), TsuzukiIcons.RefreshCw, onRefresh)
        }
        if (onDownloadActionClicked != null) {
            // The download icon IS the drop: its menu pours from the button and returns into it.
            val downloadsSource = rememberMenuMorphSource(borderless = true)
            Box(Modifier.menuMorphSource(downloadsSource)) {
                DetailIcon(stringResource(MR.strings.tsuzuki_download_chapters), TsuzukiIcons.Download, { downloadsExpanded = true })
                ChapterDownloadsMenu(
                    expanded = downloadsExpanded,
                    onDismissRequest = { downloadsExpanded = false },
                    onDownloadActionClicked = onDownloadActionClicked,
                    onDownloadAllClicked = onDownloadAllClicked,
                    onRemoveDownloadsClicked = onRemoveDownloadsClicked,
                    downloadQueueCount = downloadQueueCount,
                    onOpenDownloadQueue = onOpenDownloadQueue,
                    morphSource = downloadsSource,
                )
            }
        }
        // Same for the filter icon: the chapter settings menu pours from its own button.
        val settingsSource = rememberMenuMorphSource(borderless = true)
        Box(Modifier.menuMorphSource(settingsSource)) {
            DetailIcon(stringResource(MR.strings.tsuzuki_filter_and_sort_chapters), TsuzukiIcons.SlidersHorizontal, onFilterClick)
            CompositionLocalProvider(LocalMenuMorphSource provides settingsSource) {
                chapterSettingsMenu()
            }
        }
    }
}

@Composable
internal fun ChapterDownloadsMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    onDownloadActionClicked: (DownloadAction) -> Unit,
    onDownloadAllClicked: (() -> Unit)?,
    onRemoveDownloadsClicked: (() -> Unit)?,
    downloadQueueCount: Int = 0,
    onOpenDownloadQueue: (() -> Unit)? = null,
    morphSource: MenuMorphSource? = LocalMenuMorphSource.current,
) {
    PullDownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        morphSource = morphSource,
        paneTitle = stringResource(MR.strings.tsuzuki_download_chapters),
    ) {
        if (onOpenDownloadQueue != null) {
            val queueLabel = if (downloadQueueCount > 0) {
                "Download queue ($downloadQueueCount)"
            } else {
                "Download queue"
            }
            PullDownMenuItem(queueLabel, icon = MenuSymbols.Download, onClick = {
                onDismissRequest()
                onOpenDownloadQueue()
            })
            PullDownSectionDivider()
        }
        PullDownMenuItem(pluralStringResource(MR.plurals.download_amount, 1, 1), icon = MenuSymbols.Download, onClick = {
            onDismissRequest()
            onDownloadActionClicked(DownloadAction.NEXT_1_CHAPTER)
        })
        PullDownMenuItem(pluralStringResource(MR.plurals.download_amount, 5, 5), icon = MenuSymbols.Download, onClick = {
            onDismissRequest()
            onDownloadActionClicked(DownloadAction.NEXT_5_CHAPTERS)
        })
        PullDownMenuItem(pluralStringResource(MR.plurals.download_amount, 10, 10), icon = MenuSymbols.Download, onClick = {
            onDismissRequest()
            onDownloadActionClicked(DownloadAction.NEXT_10_CHAPTERS)
        })
        PullDownMenuItem(pluralStringResource(MR.plurals.download_amount, 25, 25), icon = MenuSymbols.Download, onClick = {
            onDismissRequest()
            onDownloadActionClicked(DownloadAction.NEXT_25_CHAPTERS)
        })
        PullDownSectionDivider()
        PullDownMenuItem(stringResource(MR.strings.download_unread), icon = MenuSymbols.Download, onClick = {
            onDismissRequest()
            onDownloadActionClicked(DownloadAction.UNREAD_CHAPTERS)
        })
        PullDownMenuItem(stringResource(MR.strings.download_bookmarked), icon = MenuSymbols.Download, onClick = {
            onDismissRequest()
            onDownloadActionClicked(DownloadAction.BOOKMARKED_CHAPTERS)
        })
        if (onDownloadAllClicked != null) {
            PullDownMenuItem(stringResource(MR.strings.tsuzuki_all_chapters), icon = MenuSymbols.Download, onClick = {
                onDismissRequest()
                onDownloadAllClicked()
            })
        }
        if (onRemoveDownloadsClicked != null) {
            PullDownSectionDivider()
            PullDownMenuItem(stringResource(MR.strings.tsuzuki_remove_downloads), icon = MenuSymbols.Delete, destructive = true, onClick = {
                onDismissRequest()
                onRemoveDownloadsClicked()
            })
        }
    }
}

/** The localized labels of the title page's ⋯ menu; resolved once so the remember-built list stays pure. */
@Immutable
private data class TitleMenuWords(
    val sources: String,
    val merge: String,
    val notes: String,
    val migrate: String,
    val openInBrowser: String,
    val copyLink: String,
    val tags: String,
    val relatedTitles: String,
    val recommendations: String,
    val editTitleInformation: String,
    val updateSchedule: String,
    val preferredGroup: String,
    val automatic: String,
    val openDownloadFolder: String,
    val sourcesAndMergeSettings: String,
    val mergeWithAnotherTitle: String,
    val sourceSettings: String,
    val sourceMetadata: String,
    val palette: String,
    val titleOptions: String,
    val clearTitleData: String,
)

@Composable
private fun titleMenuWords(): TitleMenuWords = TitleMenuWords(
    sources = stringResource(MR.strings.label_sources),
    merge = stringResource(MR.strings.tsuzuki_merge),
    notes = stringResource(MR.strings.action_notes),
    migrate = stringResource(MR.strings.action_migrate),
    openInBrowser = stringResource(MR.strings.action_open_in_browser),
    copyLink = stringResource(MR.strings.tsuzuki_copy_link),
    tags = stringResource(MR.strings.tsuzuki_tags),
    relatedTitles = stringResource(MR.strings.tsuzuki_related_titles),
    recommendations = stringResource(MR.strings.tsuzuki_recommendations),
    editTitleInformation = stringResource(MR.strings.tsuzuki_edit_title_information),
    updateSchedule = stringResource(MR.strings.tsuzuki_update_schedule),
    preferredGroup = stringResource(MR.strings.tsuzuki_preferred_group),
    automatic = stringResource(MR.strings.zoom_start_automatic),
    openDownloadFolder = stringResource(MR.strings.tsuzuki_open_download_folder),
    sourcesAndMergeSettings = stringResource(MR.strings.tsuzuki_sources_and_merge_settings),
    mergeWithAnotherTitle = stringResource(MR.strings.tsuzuki_merge_with_another_title),
    sourceSettings = stringResource(MR.strings.source_settings),
    sourceMetadata = stringResource(MR.strings.tsuzuki_source_metadata),
    palette = stringResource(MR.strings.tsuzuki_palette),
    titleOptions = stringResource(MR.strings.tsuzuki_title_options),
    clearTitleData = stringResource(MR.strings.tsuzuki_clear_title_data),
)

/** The localized names of the active chapter filters for the empty-state summary. */
@Immutable
internal data class ActiveFilterLabels(
    val downloadedOnly: String,
    val notDownloaded: String,
    val unreadOnly: String,
    val readOnly: String,
    val bookmarkedOnly: String,
    val notBookmarked: String,
    val scanlatorFilter: String,
    val mangadexFilters: String,
)

@Composable
internal fun activeFilterLabels(): ActiveFilterLabels = ActiveFilterLabels(
    downloadedOnly = stringResource(MR.strings.tsuzuki_filter_downloaded_only),
    notDownloaded = stringResource(MR.strings.tsuzuki_filter_not_downloaded),
    unreadOnly = stringResource(MR.strings.tsuzuki_filter_unread_only),
    readOnly = stringResource(MR.strings.tsuzuki_filter_read_only),
    bookmarkedOnly = stringResource(MR.strings.tsuzuki_filter_bookmarked_only),
    notBookmarked = stringResource(MR.strings.tsuzuki_filter_not_bookmarked),
    scanlatorFilter = stringResource(MR.strings.tsuzuki_scanlator_filter),
    mangadexFilters = stringResource(MR.strings.tsuzuki_mangadex_filters),
)
private fun detailMenuAction(
    label: String,
    icon: ImageVector,
    subtitle: String? = null,
    group: Int = 0,
    destructive: Boolean = false,
    onClick: () -> Unit,
) = PullDownAction(
    label = label,
    icon = icon,
    subtitle = subtitle,
    group = group,
    destructive = destructive,
    onClick = onClick,
)


private const val CardGlowStrength = 0.45f
