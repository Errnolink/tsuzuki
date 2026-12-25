package dev.errnolink.tsuzuki.ui.details.covers

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import android.view.View
import android.view.WindowManager
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cafe.adriel.voyager.core.model.rememberScreenModel
import dev.errnolink.tsuzuki.designsystem.KasaneSprings
import dev.errnolink.tsuzuki.designsystem.LocalInsideGlass
import dev.errnolink.tsuzuki.designsystem.LocalOpaqueGlass
import dev.errnolink.tsuzuki.designsystem.M3Motion
import dev.errnolink.tsuzuki.designsystem.SkeletonClock
import dev.errnolink.tsuzuki.designsystem.ToastHostState
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.designsystem.WindowMenuLayer
import dev.errnolink.tsuzuki.designsystem.rememberCoverArrivalState
import dev.errnolink.tsuzuki.mangabaka.covers.BakaSeries
import dev.errnolink.tsuzuki.ui.details.DetailGlassGroup
import dev.errnolink.tsuzuki.ui.shell.ShellToasts
import dev.errnolink.tsuzuki.ui.shell.isLowScreen
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.util.system.openInBrowser
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.roundToInt

/** The title's cover, lifted off its page, and under it all covers MangaDex or MangaBaka has for it. */
@Composable
internal fun Screen.MangaCoverContent(mangaId: Long, onDismissRequest: () -> Unit) {
    val context = LocalContext.current
    val model = rememberScreenModel { CoverModel(mangaId) }
    val state by model.state.collectAsStateWithLifecycle()
    val toasts = remember { ToastHostState() }
    LaunchedEffect(model) { model.messages.collect { toasts.show(context.stringResource(it)) } }
    val choosePicture = rememberCoverPicker(onNone = { model.say(MR.strings.file_picker_error) }) { model.set(context, it) }
    var saving by remember { mutableStateOf<CoverItem?>(null) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        saving?.takeIf { granted }?.let { model.save(context, it) }
        saving = null
    }
    if (state.manga == null) return
    CoverViewer(
        state = state,
        toasts = toasts,
        actions = CoverActions(
            set = { it.artwork?.let(model::set) },
            save = { item ->
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
                    context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
                ) {
                    saving = item
                    permission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                } else {
                    model.save(context, item)
                }
            },
            share = { model.share(context, it) },
            restore = model::restore,
            choosePicture = choosePicture,
            follow = model::follow,
            retry = model::load,
            confirm = model::confirm,
            askAgain = model::askAgain,
            openCredit = { context.openInBrowser(it) },
        ),
        onDismissRequest = onDismissRequest,
    )
}

internal class CoverActions(
    val set: (CoverItem) -> Unit,
    val save: (CoverItem) -> Unit,
    val share: (CoverItem) -> Unit,
    val restore: () -> Unit,
    val choosePicture: () -> Unit,
    val follow: () -> Unit,
    val retry: () -> Unit,
    /** The series the reader takes the title for, null for none of those shown. */
    val confirm: (BakaSeries?) -> Unit = {},
    val askAgain: () -> Unit = {},
    val openCredit: (String) -> Unit = {},
)

/** A cover on its way from its place in the grid up to where the lifted one is, which [leaves] meanwhile. */
private class TileFlight(val item: CoverItem, val from: Rect, val leaves: CoverItem?, val leavesAt: Rect) { val progress = Animatable(0f) }

@Composable
internal fun CoverViewer(state: CoverState, toasts: ToastHostState, actions: CoverActions, onDismissRequest: () -> Unit) {
    val travel = rememberSaveable(saver = listSaver({ listOf(it.step.ordinal) }, { CoverTravel(CoverStep.entries[it[0]]) })) { CoverTravel() }
    var leaving by remember { mutableStateOf(false) }
    var zoom by remember { mutableStateOf<CoverZoom?>(null) }
    var flight by remember { mutableStateOf<TileFlight?>(null) }
    val scope = rememberCoroutineScope()
    val reduced = TsuzukiTheme.motion.reduced
    val opaque = LocalOpaqueGlass.current
    val page = LocalView.current

    fun go(to: CoverStep, velocity: Float = 0f) {
        if (to == CoverStep.Page) leaving = true
        travel.moveTo(to, scope, KasaneSprings.nav(reduced), velocity) {
            if (to == CoverStep.Page) {
                // The page has its cover again before this one goes, so there is no moment without any.
                CoverOrigins.away = null
                scope.launch {
                    repeat(2) { withFrameNanos { } }
                    onDismissRequest()
                }
            }
        }
    }

    fun back() {
        val zoomed = zoom
        when {
            zoomed != null -> zoomed.leaves = true
            leaving -> Unit
            // The cover arrives first; it takes less than half a second.
            flight != null -> scope.launch { snapshotFlow { flight }.first { it == null }; travel.back()?.let { go(it) } }
            else -> travel.back()?.let { go(it) }
        }
    }

    BlurredPage(page, enabled = !opaque) { if (travel.position >= 2f) 0f else travel.position.coerceAtMost(1f) * (1f - travel.pulled) }
    Dialog(::back, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val view = LocalView.current
        SideEffect {
            (view.parent as? DialogWindowProvider)?.window?.run {
                setDimAmount(0f)
                clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                // The cover brings its own way in and out.
                setWindowAnimations(0)
            }
        }
        PredictiveBackHandler(enabled = !leaving) { progress ->
            try {
                progress.collect { if (!reduced && zoom == null && flight == null) travel.peekBack(it.progress) }
                back()
            } catch (e: CancellationException) {
                if (zoom == null && flight == null) go(travel.step)
                throw e
            }
        }
        CompositionLocalProvider(LocalInsideGlass provides false) {
            WindowMenuLayer {
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    CoverStage(
                        state, toasts, actions, travel, constraints,
                        veil = if (opaque || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) VeilAlone else VeilOverBlur,
                        flight = flight,
                        onFlight = { flight = it },
                        zoom = zoom,
                        onZoom = { zoom = it },
                        onBack = ::back,
                        go = ::go,
                    )
                }
            }
        }
    }
}

/** Blurs what lies under the lifted cover, as far as the cover is away from it. */
@Composable
private fun BlurredPage(page: View, enabled: Boolean, amount: () -> Float) {
    if (!enabled || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
    val most = with(LocalDensity.current) { 20.dp.toPx() }
    LaunchedEffect(page, most) {
        // In steps of two pixels, since each one draws the page anew.
        snapshotFlow { (amount() * most / 2f).roundToInt() * 2f }.collect { radius ->
            page.setRenderEffect(if (radius <= 0f) null else RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP))
        }
    }
    DisposableEffect(page) { onDispose { page.setRenderEffect(null) } }
}

@Composable
private fun CoverStage(
    state: CoverState,
    toasts: ToastHostState,
    actions: CoverActions,
    travel: CoverTravel,
    room: Constraints,
    veil: Float,
    flight: TileFlight?,
    onFlight: (TileFlight?) -> Unit,
    zoom: CoverZoom?,
    onZoom: (CoverZoom?) -> Unit,
    onBack: () -> Unit,
    go: (CoverStep, Float) -> Unit,
) {
    val manga = state.manga ?: return
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val scope = rememberCoroutineScope()
    val reduced = TsuzukiTheme.motion.reduced
    val ground = TsuzukiTheme.colors.background
    val low = isLowScreen()
    var added by rememberSaveable { mutableStateOf(emptyList<String>()) }
    val languages = state.languages()
    val items = remember(state, added) { state.items(languages + added) }
    val shelves = remember(state.covers, languages, added) { CoverShelves.shelves(state.covers, languages + added) }
    val others = remember(state.covers, languages) { CoverShelves.others(state.covers, languages) }
    val pager = rememberPagerState { items.size }
    val grid = rememberLazyGridState()
    val arrivals = rememberCoverArrivalState()
    val shown = items.getOrElse(pager.currentPage) { items.first() }

    val safe = WindowInsets.safeDrawing
    val edges = Edges(
        safe.getLeft(density, direction).toFloat(),
        safe.getTop(density).toFloat(),
        safe.getRight(density, direction).toFloat(),
        WindowInsets.safeDrawing.getBottom(density).toFloat(),
    )
    val places = remember(room, edges.left, edges.top, edges.right, edges.bottom, low, direction, density) {
        density.coverPlaces(room.maxWidth.toFloat(), room.maxHeight.toFloat(), edges, low, direction == LayoutDirection.Rtl)
    }
    travel.height = room.maxHeight.toFloat()
    travel.flingSpeed = with(density) { 420.dp.toPx() }
    SideEffect { travel.hasGallery = state.hasMore }

    // A cover that was just set, or found in the list, is the one to look at.
    var lookedAt by rememberSaveable { mutableStateOf<String?>(null) }
    SideEffect {
        if (lookedAt != state.currentKey) {
            items.indexOfFirst { it.current }.takeIf { it >= 0 }?.let(pager::requestScrollToPage)
            lookedAt = state.currentKey
        }
    }

    // Where things are, in px of this window.
    var stageAt by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var corner by remember { mutableStateOf(Offset.Zero) }
    val ratios = remember { mutableStateMapOf<String, Float>() }
    val origin = CoverOrigins.place(manga.id)?.translate(-corner.x, -corner.y)
    fun ratio(item: CoverItem) = ratios[item.key] ?: origin?.takeIf { item.current }?.let { it.width / it.height } ?: SampleRatio
    fun scrolled() = if (grid.firstVisibleItemIndex > 0) Float.MAX_VALUE else grid.firstVisibleItemScrollOffset.toFloat()
    fun up() = (travel.position - 1f).coerceIn(0f, 1f)
    fun liftedAt(item: CoverItem) = fitted(places.slotAt(up()), ratio(item)).translate(0f, -scrolled())

    // The cover sets off once its picture is here, so that its place is never empty before.
    var ready by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        withTimeoutOrNull(PictureWaitMillis) { snapshotFlow { ready }.first { it } }
        CoverOrigins.away = manga.id
        if (travel.position == 0f && travel.step == CoverStep.Page) go(CoverStep.Big, 0f)
    }
    DisposableEffect(manga.id) { onDispose { CoverOrigins.away = null } }

    // Down from all covers, the lifted one is at the top of the grid.
    LaunchedEffect(travel.step) {
        if (travel.step == CoverStep.Big && flight == null && grid.canScrollBackward) if (reduced) grid.scrollToItem(0) else grid.animateScrollToItem(0)
    }

    val busy by rememberUpdatedState(flight != null)
    val nested = remember(travel) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source != NestedScrollSource.UserInput || travel.position >= 2f) return Offset.Zero
                // A cover that is on its way up arrives first.
                if (busy) return available
                // A screen reader may have scrolled the grid without lifting it.
                if (!travel.held && available.y > 0f && grid.canScrollBackward) return Offset.Zero
                if (!travel.held && !travel.grab()) return available
                return Offset(0f, travel.drag(available.y))
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source != NestedScrollSource.UserInput || available.y <= 0f || busy) return Offset.Zero
                if (!travel.held && !travel.grab()) return Offset.Zero
                return Offset(0f, travel.drag(available.y))
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (!travel.held) return Velocity.Zero
                val inPlace = travel.position >= 2f
                go(travel.letGo(available.y), available.y)
                return if (inPlace) Velocity.Zero else available
            }
        }
    }

    // Only what changes with the finger's step is read here; the rest is read where it is drawn.
    val open by remember { derivedStateOf { travel.position > 1.5f } }
    val glides by remember { derivedStateOf { travel.position == 1f || travel.position == 2f } }
    val cornerStands by remember { derivedStateOf { travel.position > 1f } }
    fun flies() = travel.position < 1f || travel.pull > 0f || flight != null
    val veiled = remember { Animatable(1f) }
    fun chrome() = ((travel.position - ChromeFrom) / (1f - ChromeFrom)).coerceIn(0f, 1f) * (1f - travel.pulled * 4f).coerceIn(0f, 1f) * veiled.value

    fun open(item: CoverItem, tile: LayoutCoordinates) {
        val stage = stageAt
        if (flight != null || travel.position < 1f || stage == null || !tile.isAttached) return
        val page = items.indexOfFirst { it.key == item.key }.coerceAtLeast(0)
        val far = grid.firstVisibleItemIndex > 0
        val next = TileFlight(item, stage.localBoundingBoxOf(tile, clipBounds = false), shown.takeIf { !far }, if (far) Rect.Zero else liftedAt(shown))
        onFlight(next)
        scope.launch {
            val arrives = launch { next.progress.animateTo(1f, KasaneSprings.nav(reduced)) }
            if (grid.canScrollBackward) {
                // The way back up is not to be seen: the covers go, and are there again around the one that arrives.
                if (!reduced) veiled.animateTo(0f, tween(M3Motion.Short2))
                pager.scrollToPage(page)
                grid.scrollToItem(0)
                travel.jumpTo(CoverStep.Big)
                if (reduced) veiled.snapTo(1f) else veiled.animateTo(1f, tween(M3Motion.Short4))
            } else {
                pager.requestScrollToPage(page)
                if (travel.step != CoverStep.Big) go(CoverStep.Big, 0f)
            }
            arrives.join()
            snapshotFlow { travel.position }.first { it <= 1f }
            onFlight(null)
        }
    }

    val side = with(density) { 16.dp.toPx() }
    val status = edges.top
    Box(
        Modifier.fillMaxSize()
            .onGloballyPositioned { stageAt = it; corner = it.positionOnScreen() }
            .drawBehind {
                val lifted = travel.position.coerceAtMost(1f) * (1f - travel.pulled * 0.9f)
                drawRect(ground, alpha = lerp(veil * lifted, 1f, up()))
            },
    ) {
        SkeletonClock {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(if (LocalConfiguration.current.smallestScreenWidthDp >= 600) 140.dp else 100.dp),
                state = grid,
                modifier = Modifier.fillMaxSize().nestedScroll(nested)
                    .graphicsLayer { alpha = chrome() }
                    .drawWithContent {
                        drawContent()
                        // Scrolled covers fade out under the clock.
                        val part = (scrolled() / (status + 1f)).coerceIn(0f, 1f) * up()
                        if (part > 0f && status > 0f) drawRect(Brush.verticalGradient(0f to ground, 0.6f to ground.copy(alpha = 0.8f), 1f to ground.copy(alpha = 0f), endY = status * 1.4f), size = Size(size.width, status * 1.4f), alpha = part)
                    },
                contentPadding = with(density) {
                    val left = (edges.left + side).toDp()
                    val right = (edges.right + side).toDp()
                    if (direction == LayoutDirection.Ltr) PaddingValues(left, 0.dp, right, edges.bottom.toDp() + 24.dp) else PaddingValues(right, 0.dp, left, edges.bottom.toDp() + 24.dp)
                },
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                item("lifted", span = { GridItemSpan(maxLineSpan) }) {
                    LiftedCover(
                        manga = manga,
                        items = items,
                        shown = shown,
                        pager = pager,
                        state = state,
                        actions = actions,
                        places = places,
                        ratios = ratios,
                        startPad = edges.left + side,
                        up = ::up,
                        away = { flies() || zoom != null },
                        onRise = { travel.rise = it.coerceAtLeast(1f) },
                        onRatio = { key, value -> ratios[key] = value },
                        onOutside = onBack,
                        onZoom = { if (zoom == null && !flies()) onZoom(CoverZoom(shown, liftedAt(shown))) },
                        onAll = if (state.hasMore && !open) ({ go(CoverStep.Gallery, 0f) }) else null,
                        corner = if (others.isEmpty() || !cornerStands) null else ({ LanguageFilter(others, added, { added = it }) { button -> DetailGlassGroup { button() } } }),
                    )
                }
                coverGrid(CoverGrid(state, manga, shelves, shown.key, flight?.item?.key, arrivals, open, glides, actions, ::open))
            }
        }
        flight?.leaves?.let { left ->
            CoverPicture(
                manga, left, state.custom, places, LiftedShadow,
                Modifier.at { flight.leavesAt }.graphicsLayer { alpha = 1f - flight.progress.value.coerceIn(0f, 1f) },
            )
        }
        // The one cover while it moves. It is always there and only shown then, so that it never has to load first.
        val item = flight?.item ?: shown
        fun flown() = flight?.progress?.value ?: travel.position.coerceIn(0f, 1f)
        fun flyer(): Rect {
            val goal = fitted(places.slot, ratio(item))
            return if (flight != null) {
                lerp(flight.from, goal, flight.progress.value)
            } else {
                lerp(origin ?: goal.scaled(0.92f), goal.pulled(travel.pull, travel.pulled, places.slot.topCenter), travel.position.coerceIn(0f, 1f))
            }
        }
        Box(Modifier.at(::flyer).graphicsLayer { alpha = if (!flies()) 0f else if (flight == null && origin == null) flown() else 1f }) {
            key(item.key) {
                CoverPicture(manga, item, state.custom, places, LiftedShadow, Modifier.fillMaxSize(), onSmall = { ready = true }) { ratios[item.key] = it }
            }
            if (!item.current && flight == null) {
                // Another cover than the title's turns into it on the way back.
                CoverPicture(
                    manga, CoverItem(null, true), state.custom, places, 0.dp,
                    Modifier.fillMaxSize().graphicsLayer { alpha = 1f - flown() },
                )
            }
        }
        zoom?.let {
            ZoomedCover(
                it, manga, state.custom,
                Rect(0f, 0f, room.maxWidth.toFloat(), room.maxHeight.toFloat()),
                it.item.artwork?.let { artwork -> coverName(artwork) } ?: stringResource(MR.strings.tsuzuki_cover),
            ) { onZoom(null) }
        }
        ShellToasts(toasts, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 16.dp))
    }
}

/** Stands at [place], in px of the parent, read anew for each frame. */
private fun Modifier.at(place: () -> Rect) = layout { measurable, constraints ->
    val at = place()
    val placed = measurable.measure(Constraints.fixed(at.width.roundToInt().coerceAtLeast(1), at.height.roundToInt().coerceAtLeast(1)))
    layout(constraints.maxWidth, constraints.maxHeight) { placed.place(at.left.roundToInt(), at.top.roundToInt()) }
}

/** The part of the flight after which the controls appear, so that they never lie over the title page. */
private const val ChromeFrom = 0.6f
private const val PullShrinks = 0.35f

/** How much of the page's ground lies over the page, with it blurred and without. */
private const val VeilOverBlur = 0.76f
private const val VeilAlone = 0.92f
private const val PictureWaitMillis = 250L

private fun Rect.scaled(by: Float) = Rect(Offset(center.x - width * by / 2f, center.y - height * by / 2f), Size(width * by, height * by))

/** Where the lifted cover is once a finger pulled it down. */
private fun Rect.pulled(pull: Float, part: Float, pivot: Offset): Rect {
    val scale = 1f - part * PullShrinks
    val start = pivot + (topLeft - pivot) * scale + Offset(0f, pull)
    return Rect(start, Size(width * scale, height * scale))
}
