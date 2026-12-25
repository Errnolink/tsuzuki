package dev.errnolink.tsuzuki.ui.shell

import android.util.LruCache
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridScope
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.compose.rememberConstraintsSizeResolver
import coil3.decode.DataSource
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.size.Precision
import coil3.toBitmap
import dev.errnolink.tsuzuki.data.library.PageTotals
import dev.errnolink.tsuzuki.designsystem.BookOpen
import dev.errnolink.tsuzuki.designsystem.CoverArrivalState
import dev.errnolink.tsuzuki.designsystem.CoverImage
import dev.errnolink.tsuzuki.designsystem.DetentSheet
import dev.errnolink.tsuzuki.designsystem.EmptyState
import dev.errnolink.tsuzuki.designsystem.GlassContext
import dev.errnolink.tsuzuki.designsystem.IconButton
import dev.errnolink.tsuzuki.designsystem.LargeTitleScaffold
import dev.errnolink.tsuzuki.designsystem.PillButton
import dev.errnolink.tsuzuki.designsystem.ProgressMark
import dev.errnolink.tsuzuki.designsystem.ToastHostState
import dev.errnolink.tsuzuki.designsystem.TopBarSearch
import dev.errnolink.tsuzuki.designsystem.TriangleAlert
import dev.errnolink.tsuzuki.designsystem.TsuzukiIcons
import dev.errnolink.tsuzuki.designsystem.TsuzukiLayout
import dev.errnolink.tsuzuki.designsystem.TsuzukiText
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.designsystem.floatingNavigationScroll
import dev.errnolink.tsuzuki.designsystem.glassSource
import dev.errnolink.tsuzuki.designsystem.rememberCoverArrivalState
import dev.errnolink.tsuzuki.designsystem.rememberGlassContext
import dev.errnolink.tsuzuki.designsystem.tsuzukiFlingBehavior
import dev.errnolink.tsuzuki.ui.library.heroTapSeed
import dev.errnolink.tsuzuki.ui.motion.mangaHeroSource
import eu.kanade.tachiyomi.ui.home.HomeScreen
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaCover
import tachiyomi.domain.manga.model.asMangaCover
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

val LocalShellBottomPadding = staticCompositionLocalOf { 0.dp }
val LocalShellGlass = staticCompositionLocalOf<GlassContext?> { null }
val LocalShellArrivals = staticCompositionLocalOf<CoverArrivalState?> { null }
private val coverRatios = LruCache<String, Float>(1024)

class ShellSheetAction(val label: String, val destructive: Boolean = false, val onClick: () -> Unit)

@Composable
fun shellBottomPadding(): androidx.compose.ui.unit.Dp = maxOf(
    LocalShellBottomPadding.current,
    WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding(),
)

@Composable
fun ShellAction(label: String, icon: ImageVector, onClick: () -> Unit, active: Boolean = false) {
    IconButton(label, onClick) {
        Icon(icon, null, tint = if (active) TsuzukiTheme.colors.accent else TsuzukiTheme.colors.text)
    }
}

@Composable
fun ShellList(
    title: String,
    modifier: Modifier = Modifier,
    state: LazyListState = rememberLazyListState(),
    reselectKey: String? = null,
    toasts: ToastHostState? = null,
    navigateUp: (() -> Unit)? = null,
    actions: List<ShellTopAction> = emptyList(),
    search: TopBarSearch? = null,
    itemSpacing: androidx.compose.ui.unit.Dp = TsuzukiTheme.spacing.section,
    capContent: Boolean = true,
    /** The large title stays in the top row, on the covers that scroll under it. For tab pages without a back button. */
    pinnedTitle: Boolean = false,
    /** Shows the status chip in the top row. */
    status: Boolean = false,
    /** What is being chosen on the page; null while nothing is. */
    selection: SelectionView? = null,
    content: LazyListScope.() -> Unit,
) {
    var barHeight by remember { mutableStateOf(0.dp) }
    val clearance = selectionClearance(selection, barHeight)
    val shellGlass = LocalShellGlass.current
    val glass = shellGlass ?: rememberGlassContext()
    val largeTitles = !pinnedTitle && dev.errnolink.tsuzuki.designsystem.largeTitlesEnabled()
    val collapse = dev.errnolink.tsuzuki.designsystem.rememberLargeTitleCollapse(state, largeTitles)
    val density = LocalDensity.current
    val scrolledUnderProvider = remember(state, density) {
        val rampPx = with(density) { 24.dp.toPx() }
        derivedStateOf {
            scrolledUnderFraction(state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset.toFloat(), rampPx)
        }
    }
    LaunchedEffect(reselectKey, state) {
        HomeScreen.reselectEvents.collect { if (it == reselectKey) state.scrollToItem(0) }
    }
    val pulled = LocalPulledPage.current
    val coverGround = remember(state, pinnedTitle) { if (pinnedTitle) CoverGround { state.layoutInfo } else null }
    DeclareShellTop(
        title = if (pinnedTitle) "" else title,
        glass = glass,
        navigateUp = navigateUp,
        actions = actions,
        search = search,
        inlineTitle = { if (pinnedTitle) 0f else if (largeTitles) collapse.value else 1f },
        edge = !pinnedTitle,
        coverGround = coverGround,
        scrolledUnderFraction = { scrolledUnderProvider.value * pulled.shade() },
        leadingContent = coverGround?.let { ground -> { PageTitle(title, { scrolledUnderProvider.value * ground.share * pulled.shade() }) } },
        leadingKey = if (pinnedTitle) "page-title-$title" else null,
        status = status,
        selection = selection,
    )
    Box(modifier.fillMaxSize()) {
        androidx.compose.runtime.CompositionLocalProvider(LocalCoverGround provides coverGround) { LargeTitleScaffold(
            title,
            state = state,
            glassContext = glass,
            largeTitles = largeTitles,
            collapse = collapse,
            bottomPadding = clearance,
            itemSpacing = itemSpacing,
            capContent = capContent,
            content = content,
        ) }
        SelectionBar(selection, glass, Modifier.align(Alignment.BottomCenter), onHeight = { barHeight = it })
        androidx.compose.runtime.CompositionLocalProvider(LocalShellBottomPadding provides if (selection != null) clearance else LocalShellBottomPadding.current) {
            ShellToasts(toasts, Modifier.align(Alignment.BottomCenter).statusToastPadding())
        }
    }
}

@Composable
fun ShellActionSheet(
    visible: Boolean,
    title: String,
    actions: List<ShellSheetAction>,
    onDismissRequest: () -> Unit,
) {
    if (!visible) return
    DetentSheet(visible = true, title = title, onDismissRequest = onDismissRequest) {
        actions.forEachIndexed { index, action ->
            ShellSheetRow(
                action.label,
                destructive = action.destructive,
                divider = index < actions.lastIndex,
                onClick = { onDismissRequest(); action.onClick() },
            )
        }
    }
}

@Composable
private fun ShellSheetRow(label: String, destructive: Boolean, divider: Boolean, onClick: () -> Unit) {
    val colors = TsuzukiTheme.colors
    Column {
        Row(
            Modifier.fillMaxWidth()
                .clickable(onClick = onClick)
                .heightIn(min = TsuzukiTheme.spacing.touchTarget)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TsuzukiText(label, color = if (destructive) colors.destructive else colors.text)
        }
        if (divider) {
            Spacer(
                Modifier.padding(start = 16.dp).fillMaxWidth()
                    .height(TsuzukiTheme.spacing.hairline)
                    .background(colors.separator),
            )
        }
    }
}

@Composable
fun rememberPageTotals(): Map<Long, Int> =
    remember { PageTotals() }.inProgressTotals().collectAsState(initial = emptyMap()).value

@Composable
fun ShellScrollEdge(alpha: () -> Float, modifier: Modifier = Modifier) {
    val colors = TsuzukiTheme.colors
    // TOP-02: the alpha is read in draw; the early-out only flips when the edge appears/vanishes.
    val alphaNow = remember(alpha) { derivedStateOf { alpha().coerceIn(0f, 1f) } }
    if (alphaNow.value <= 0.01f) return
    val brush = remember(colors.background) {
        Brush.verticalGradient(
            0f to colors.background,
            0.38f to colors.background,
            0.55f to colors.background.copy(alpha = 0.92f),
            0.72f to colors.background.copy(alpha = 0.65f),
            0.86f to colors.background.copy(alpha = 0.28f),
            1f to Color.Transparent,
        )
    }
    Spacer(
        modifier.drawWithCache {
            onDrawBehind {
                drawRect(brush = brush, alpha = alphaNow.value)
            }
        },
    )
}

/** Float callers (Library's scrim) ride the same implementation. */
@Composable
fun ShellScrollEdge(alpha: Float, modifier: Modifier = Modifier) = ShellScrollEdge({ alpha }, modifier)

@Composable
fun ShellCaption(text: String, modifier: Modifier = Modifier) {
    TsuzukiText(
        text,
        modifier.padding(vertical = TsuzukiTheme.spacing.tiny),
        TsuzukiTheme.typography.footnote,
        TsuzukiTheme.colors.secondary,
    )
}

@Composable
fun ShellEmpty(
    title: String,
    description: String,
    modifier: Modifier = Modifier,
    icon: ImageVector = TsuzukiIcons.BookOpen,
    secondaryActions: List<dev.errnolink.tsuzuki.designsystem.EmptyTextAction> = emptyList(),
    action: (@Composable () -> Unit)? = null,
) {
    EmptyState(title, description, modifier = modifier, icon = {
        Icon(icon, null, Modifier.size(38.dp), tint = TsuzukiTheme.colors.text)
    }, action = action, secondaryActions = secondaryActions)
}

@Composable
fun ShellError(
    title: String,
    description: String,
    onRetry: (() -> Unit)? = null,
    retryLabel: String? = null,
    retryProminent: Boolean = true,
    secondaryActions: List<dev.errnolink.tsuzuki.designsystem.EmptyTextAction> = emptyList(),
) {
    val resolvedRetryLabel = retryLabel ?: stringResource(MR.strings.action_retry)
    EmptyState(
        title,
        description,
        icon = { Icon(TsuzukiIcons.TriangleAlert, null, Modifier.size(36.dp), tint = TsuzukiTheme.colors.text) },
        action = onRetry?.let { retry -> { PillButton(resolvedRetryLabel, retry, prominent = retryProminent) } },
        secondaryActions = secondaryActions,
    )
}

@Composable
fun ShellLoading(label: String? = null, modifier: Modifier = Modifier) {
    val resolvedLabel = label ?: stringResource(MR.strings.tsuzuki_loading_ellipsis)
    Row(
        modifier.fillMaxWidth().padding(TsuzukiTheme.spacing.section),
        horizontalArrangement = Arrangement.spacedBy(TsuzukiTheme.spacing.medium, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ProgressMark(0f, resolvedLabel)
        TsuzukiText(resolvedLabel, color = TsuzukiTheme.colors.secondary)
    }
}

@Composable
fun ShellCover(
    cover: MangaCover,
    title: String,
    modifier: Modifier = Modifier,
    fixedRatio: Float? = null,
    hero: Boolean = true,
    tapSeed: dev.errnolink.tsuzuki.ui.motion.HeroTapSeed? = null,
    /** The picture, once it is there. */
    onImage: ((androidx.compose.ui.graphics.ImageBitmap) -> Unit)? = null,
) {
    val key = "${cover.sourceId}:${cover.mangaId}:${cover.url}:${cover.lastModified}"
    val arrivals = LocalShellArrivals.current ?: rememberCoverArrivalState()
    var ratio by remember(key) {
        mutableFloatStateOf(
            cover.ratio?.takeIf { it.isFinite() && it > 0f }
                ?: coverRatios.get(key)
                ?: (2f / 3f),
        )
    }
    var loaded by remember(key) { mutableStateOf(arrivals.hasArrived(key)) }
    var cached by remember(key) { mutableStateOf(arrivals.hasArrived(key)) }
    var failed by remember(key) { mutableStateOf(false) }
    var heroImage by remember(key) { mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }
    val context = LocalContext.current
    val sizeResolver = rememberConstraintsSizeResolver()
    val request = remember(cover, context, sizeResolver) {
        ImageRequest.Builder(context)
            .data(cover)
            .size(sizeResolver)
            .precision(Precision.INEXACT)
            .crossfade(false)
            .build()
    }
    Box((if (hero) modifier.mangaHeroSource(cover.mangaId, heroImage, tapSeed) else modifier).coverMark(LocalCoverGround.current)) {
        CoverImage(key, fixedRatio ?: ratio, loaded, arrivals, cached = cached, label = title, modifier = Modifier.fillMaxWidth()) {
            AsyncImage(
                model = request,
                contentDescription = title,
                modifier = Modifier.fillMaxSize().then(sizeResolver),
                contentScale = ContentScale.Crop,
                onSuccess = {
                    val image = it.result.image
                    if (image.width > 0 && image.height > 0) {
                        ratio = cover.ratio?.takeIf { value -> value.isFinite() && value > 0f }
                            ?: (image.width.toFloat() / image.height)
                        coverRatios.put(key, ratio)
                        cover.ratio = ratio
                    }
                    cached = it.result.dataSource == DataSource.MEMORY_CACHE
                    loaded = true
                    heroImage = it.result.image.toBitmap().asImageBitmap().also { picture -> onImage?.invoke(picture) }
                },
                onError = {
                    failed = true
                    logcat(LogPriority.WARN, it.result.throwable) { "Cover failed for manga ${cover.mangaId} source ${cover.sourceId}: ${cover.url}" }
                },
            )
        }
        if (failed) {
            Icon(
                TsuzukiIcons.BookOpen,
                stringResource(MR.strings.tsuzuki_cover_unavailable),
                Modifier.align(Alignment.Center).size(28.dp),
                tint = TsuzukiTheme.colors.secondary,
            )
        }
    }
}

@Composable
fun ShellMangaTile(
    manga: Manga,
    selected: Boolean,
    selecting: Boolean = selected,
    unread: Long = 0,
    downloads: Long = 0,
    overlays: dev.errnolink.tsuzuki.ui.library.LibraryTileOverlays =
        dev.errnolink.tsuzuki.ui.library.LibraryTileOverlays(unread = unread, downloads = downloads),
    badges: dev.errnolink.tsuzuki.ui.library.LibraryTileBadges = dev.errnolink.tsuzuki.ui.library.LibraryTileBadges(),
    modifier: Modifier = Modifier,
    onResume: (() -> Unit)? = null,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Box {
            ShellCover(manga.asMangaCover(), manga.title, Modifier.fillMaxWidth(), tapSeed = overlays.heroTapSeed())
            dev.errnolink.tsuzuki.ui.library.LibraryTileOverlayStack(
                overlays = overlays,
                badges = badges,
                onResume = onResume,
                modifier = Modifier.matchParentSize(),
            )
            CoverChoice(selecting, selected)
        }
        TsuzukiText(
            manga.title,
            Modifier.padding(bottom = TsuzukiLayout.gridWordsGap),
            style = TsuzukiTheme.typography.footnote.copy(fontWeight = FontWeight.SemiBold),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun ShellBadge(label: String) {
    Box(
        Modifier
            .clip(RoundedCornerShape(7.dp))
            .background(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.58f))
            .padding(horizontal = 6.dp, vertical = 3.dp),
    ) {
        dev.errnolink.tsuzuki.ui.library.BadgeNumberText(
            label,
            TsuzukiTheme.typography.caption2.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold),
            androidx.compose.ui.graphics.Color.White,
        )
    }
}

@Composable
fun ShellMasonry(
    title: String,
    state: LazyStaggeredGridState = rememberLazyStaggeredGridState(),
    reselectKey: String? = null,
    navigateUp: (() -> Unit)? = null,
    actions: List<ShellTopAction> = emptyList(),
    columns: StaggeredGridCells = StaggeredGridCells.Adaptive(140.dp),
    content: LazyStaggeredGridScope.() -> Unit,
) {
    val colors = TsuzukiTheme.colors
    val shellGlass = LocalShellGlass.current
    val glass = shellGlass ?: rememberGlassContext()
    val clearance = shellBottomPadding()
    val density = LocalDensity.current
    val scrolledUnderProvider = remember(state, density) {
        val rampPx = with(density) { 24.dp.toPx() }
        derivedStateOf {
            scrolledUnderFraction(state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset.toFloat(), rampPx)
        }
    }
    LaunchedEffect(reselectKey, state) {
        HomeScreen.reselectEvents.collect { if (it == reselectKey) state.scrollToItem(0) }
    }
    DeclareShellTop(title = title, glass = glass, navigateUp = navigateUp, actions = actions, scrolledUnderFraction = { scrolledUnderProvider.value })
    val topBodyDp = remember { mutableFloatStateOf(dev.errnolink.tsuzuki.designsystem.TsuzukiTopBar.bodyHeightDp) }
    if (dev.errnolink.tsuzuki.designsystem.TsuzukiTopBar.bodyHeightDp > topBodyDp.floatValue) {
        topBodyDp.floatValue = dev.errnolink.tsuzuki.designsystem.TsuzukiTopBar.bodyHeightDp
    }
    androidx.compose.runtime.CompositionLocalProvider(dev.errnolink.tsuzuki.designsystem.LocalGlassContext provides glass) {
    // TOP-01: no statusBarsPadding — tiles scroll under the band and blur (the inset rides the
    // content padding instead, so the grid still starts below the row at rest).
    Box(Modifier.fillMaxSize().background(colors.background)) {
        LazyVerticalStaggeredGrid(
            columns = columns,
            state = state,
            modifier = Modifier.fillMaxSize().floatingNavigationScroll(glass).glassSource(glass),
            horizontalArrangement = Arrangement.spacedBy(TsuzukiTheme.spacing.medium),
            verticalItemSpacing = TsuzukiTheme.spacing.section,
            flingBehavior = tsuzukiFlingBehavior(),
            contentPadding = PaddingValues(
                start = TsuzukiTheme.spacing.gutter,
                end = TsuzukiTheme.spacing.gutter,
                top = statusBarTopInset() + topBodyDp.floatValue.dp + 8.dp,
                bottom = clearance + TsuzukiTheme.spacing.section,
            ),
        ) {
            content()
        }
    }
    }
}

@Composable
fun ShellFilterRow(
    label: String,
    state: tachiyomi.core.common.preference.TriState,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    dev.errnolink.tsuzuki.designsystem.GroupedRow(
        title = label,
        value = when (state) {
            tachiyomi.core.common.preference.TriState.DISABLED -> stringResource(MR.strings.tsuzuki_any)
            tachiyomi.core.common.preference.TriState.ENABLED_IS -> stringResource(MR.strings.tsuzuki_include)
            tachiyomi.core.common.preference.TriState.ENABLED_NOT -> stringResource(MR.strings.tsuzuki_exclude)
        },
        enabled = enabled,
        onClick = onClick,
    )
}
