package dev.errnolink.tsuzuki.ui.details.covers

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import coil3.request.ImageRequest
import coil3.request.crossfade
import dev.errnolink.tsuzuki.designsystem.LocalBookEdge
import dev.errnolink.tsuzuki.designsystem.RefreshCw
import dev.errnolink.tsuzuki.designsystem.TsuzukiIcons
import dev.errnolink.tsuzuki.designsystem.TsuzukiText
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.designsystem.bookEdge
import dev.errnolink.tsuzuki.designsystem.coverShape
import kotlinx.coroutines.launch
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.asMangaCover
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import kotlin.math.abs
import kotlin.math.roundToInt

/** How tall the lifted cover and all that belongs to it is, by how far the page of covers is [up]. */
private fun androidx.compose.ui.unit.Density.headerHeight(places: CoverPlaces, up: Float, words: Int): Float {
    val foot = places.slotAt(up).bottom
    return if (places.beside) maxOf(foot + 12.dp.toPx(), places.smallTop + words + 12.dp.toPx()) else foot + UnderCover.toPx() + words + 20.dp.toPx()
}

/**
 * The lifted cover with its neighbours at its sides, its name and its buttons. It is the head of the page of covers,
 * so the finger that carries the covers up and the one that scrolls them are the same.
 *
 * @param startPad what the page keeps free at the left; the covers slide across the whole width all the same.
 */
@Composable
internal fun LiftedCover(
    manga: Manga,
    items: List<CoverItem>,
    shown: CoverItem,
    pager: PagerState,
    state: CoverState,
    actions: CoverActions,
    places: CoverPlaces,
    ratios: Map<String, Float>,
    startPad: Float,
    up: () -> Float,
    /** Whether the cover on view is drawn elsewhere at the moment. */
    away: () -> Boolean,
    onRise: (Float) -> Unit,
    onRatio: (String, Float) -> Unit,
    onOutside: () -> Unit,
    onZoom: () -> Unit,
    onAll: (() -> Unit)?,
    corner: (@Composable () -> Unit)?,
) {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val close = stringResource(MR.strings.tsuzuki_close_cover)
    val all = stringResource(MR.strings.tsuzuki_all_covers)
    val name = shown.artwork?.let { coverName(it) }
    // Titles without other covers have one that needs no name. For the others its line is kept until it is known.
    val label = name ?: if (state.news == CoverNews.Ready && items.size > 1) stringResource(MR.strings.tsuzuki_current_cover) else ""
    val spoken = name ?: stringResource(MR.strings.tsuzuki_cover)
    Layout(
        content = {
            Box(Modifier.fillMaxSize().clickable(null, null, role = Role.Button, onClick = onOutside).semantics { contentDescription = close })
            val side = with(density) { ((places.strip.endInclusive - places.strip.start - places.slot.width) / 2f).coerceAtLeast(0f).toDp() }
            HorizontalPager(
                state = pager,
                modifier = if (places.beside) Modifier.fadesTowards(end = places.strip.start < places.words.start) else Modifier,
                contentPadding = PaddingValues(horizontal = side),
                pageSpacing = 8.dp,
                key = { items.getOrNull(it)?.key ?: it },
            ) { page ->
                items.getOrNull(page)?.let { item ->
                    val current = item.key == shown.key
                    val itsName = item.artwork?.let { coverName(it) } ?: stringResource(MR.strings.tsuzuki_cover)
                    val zoom = stringResource(MR.strings.tsuzuki_zoom_cover)
                    Box(
                        Modifier.fillMaxSize().graphicsLayer {
                            val off = abs(pager.getOffsetDistanceInPages(page)).coerceIn(0f, 1f)
                            alpha = if (current && away()) 0f else 1f - off * up()
                            // Each cover gets smaller in its own place, so those at the sides stay at the sides.
                            val scale = places.scale(up())
                            transformOrigin = TransformOrigin(0.5f, 0f)
                            scaleX = scale * (1f - Recede * off)
                            scaleY = scaleX
                            translationY = size.height * scale * Recede * off / 2f
                        },
                        Alignment.BottomCenter,
                    ) {
                        CoverPicture(
                            manga,
                            item,
                            state.custom,
                            places,
                            LiftedShadow,
                            Modifier
                                .whole { ratios[item.key] ?: SampleRatio }
                                .twoFingers(onZoom, enabled = current)
                                .clickable(null, null, onClickLabel = if (current) zoom else null, role = Role.Image) {
                                    if (current) onZoom() else scope.launch { pager.animateScrollToPage(page) }
                                }
                                .semantics {
                                    contentDescription = itsName
                                    if (current && onAll != null) customActions = listOf(CustomAccessibilityAction(all) { onAll(); true })
                                },
                        ) { onRatio(item.key, it) }
                    }
                }
            }
            Box(Modifier.fillMaxWidth(), Alignment.Center) {
                if (state.linked != false) {
                    TsuzukiText(
                        label,
                        Modifier.graphicsLayer { alpha = (1f - 2.4f * abs(pager.currentPageOffsetFraction)).coerceIn(0f, 1f) }
                            .semantics { if (label.isNotEmpty()) heading() },
                        TsuzukiTheme.typography.headline.copy(textAlign = TextAlign.Center),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Box(Modifier.fillMaxWidth()) {
                // Which buttons there are is known once it is known whether MangaDex has the title.
                if (state.linked != null) CoverButtonRow(buttons(shown, state, actions, spoken), enabled = !state.busy)
            }
            Box { corner?.invoke() }
        },
    ) { measurables, constraints ->
        val part = up().coerceIn(0f, 1f)
        val wordsWidth = (places.words.endInclusive - places.words.start).roundToInt()
        val nameLine = measurables[2].measure(Constraints(maxWidth = wordsWidth))
        val row = measurables[3].measure(Constraints(minWidth = wordsWidth, maxWidth = wordsWidth, minHeight = 48.dp.roundToPx()))
        val gap = if (nameLine.height > 0) 12.dp.roundToPx() else 0
        val words = nameLine.height + gap + row.height
        onRise(headerHeight(places, 0f, words) - headerHeight(places, 1f, words))
        val height = headerHeight(places, part, words).roundToInt()
        val stripWidth = (places.strip.endInclusive - places.strip.start).roundToInt()
        val outside = measurables[0].measure(Constraints.fixed(constraints.maxWidth, height))
        val covers = measurables[1].measure(Constraints.fixed(stripWidth, places.slot.height.roundToInt()))
        val filter = measurables[4].measure(Constraints())
        layout(constraints.maxWidth, height) {
            val shift = -startPad.roundToInt()
            outside.place(0, 0)
            covers.place(places.strip.start.roundToInt() + shift, places.top(part).roundToInt())
            val slot = places.slotAt(part)
            val from = if (places.beside) (slot.center.y - words / 2f).coerceAtLeast(places.smallTop).roundToInt() else (slot.bottom + UnderCover.toPx()).roundToInt()
            nameLine.place(places.words.start.roundToInt() + shift, from)
            row.place(places.words.start.roundToInt() + shift, from + nameLine.height + gap)
            filter.placeRelativeWithLayer(constraints.maxWidth - filter.width, places.smallTop.roundToInt() - 8.dp.roundToPx()) { alpha = part }
        }
    }
}

@Composable
private fun buttons(shown: CoverItem, state: CoverState, actions: CoverActions, name: String): List<CoverButton> = buildList {
    if (state.settable) add(CoverButton("set", stringResource(MR.strings.set_as_cover), CoverSymbols.Check, on = shown.current) { actions.set(shown) })
    add(CoverButton("save", stringResource(MR.strings.action_save), CoverSymbols.Save) { actions.save(shown) })
    add(CoverButton("share", stringResource(MR.strings.action_share), CoverSymbols.Share) { actions.share(shown) })
    if (state.editable) add(CoverButton("own", stringResource(MR.strings.tsuzuki_choose_image), CoverSymbols.AddPhoto, onClick = actions.choosePicture))
    if (state.changed && state.editable) add(CoverButton("original", stringResource(MR.strings.tsuzuki_original_cover), CoverSymbols.Original, onClick = actions.restore))
}

/** As large as the room allows at this [ratio], whole. */
private fun Modifier.whole(ratio: () -> Float) = layout { measurable, constraints ->
    val width = minOf(constraints.maxWidth.toFloat(), constraints.maxHeight * ratio())
    val placed = measurable.measure(Constraints.fixed(width.roundToInt().coerceAtLeast(1), (width / ratio()).roundToInt().coerceAtLeast(1)))
    layout(placed.width, placed.height) { placed.place(0, 0) }
}

/** Lets the covers fade out at the right [end], or at the left one, instead of cutting them in the middle of the window. */
private fun Modifier.fadesTowards(end: Boolean) = drawWithContent {
    val reach = 40.dp.toPx()
    val fade = 48.dp.toPx() / size.width
    // Wider than the covers, so that their shadows are whole.
    drawContext.canvas.saveLayer(Rect(0f, -reach, size.width, size.height + reach), Paint())
    drawContent()
    val brush = if (end) Brush.horizontalGradient(1f - fade to Color.Black, 1f to Color.Transparent) else Brush.horizontalGradient(0f to Color.Transparent, fade to Color.Black)
    drawRect(brush, Offset(0f, -reach), Size(size.width, size.height + reach * 2f), blendMode = BlendMode.DstIn)
    drawContext.canvas.restore()
}

/** Two fingers on the cover want to look closer. */
private fun Modifier.twoFingers(onTwo: () -> Unit, enabled: Boolean) = if (!enabled) this else pointerInput(onTwo) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        do {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (event.changes.count { it.pressed } > 1) {
                event.changes.forEach { it.consume() }
                onTwo()
                break
            }
        } while (event.changes.any { it.pressed })
    }
}

/**
 * One cover with its corners and its shadow. The small picture is there at once and the sharp one comes over it, in
 * one size for every place the cover is drawn in, so that it stays sharp from one to the next.
 */
@Composable
internal fun CoverPicture(
    manga: Manga,
    item: CoverItem,
    custom: Boolean,
    places: CoverPlaces,
    shadow: Dp,
    modifier: Modifier = Modifier,
    shape: Shape = coverShape(),
    onSmall: () -> Unit = {},
    onRatio: (Float) -> Unit = {},
) {
    val context = LocalContext.current
    val sharp = remember(item.key, item.own(custom), manga.coverLastModified, manga.thumbnailUrl, places.slot.size) {
        ImageRequest.Builder(context).data(if (item.own(custom)) manga else item.artwork!!.largeUrl).size(places.slot.width.roundToInt(), places.slot.height.roundToInt()).crossfade(false).build()
    }
    val measured: (AsyncImagePainter.State.Success) -> Unit = { it.result.image.run { if (width > 0 && height > 0) onRatio(width.toFloat() / height) } }
    val edge = if (LocalBookEdge.current) Modifier.bookEdge() else Modifier
    var attempt by remember(item.key) { mutableIntStateOf(0) }
    var smallFailed by remember(item.key, attempt) { mutableStateOf(false) }
    var sharpFailed by remember(item.key, attempt) { mutableStateOf(false) }
    Box(modifier.shadow(shadow, shape).clip(shape).background(TsuzukiTheme.colors.elevated).then(edge)) {
        key(attempt) {
            AsyncImage(
                if (item.current) manga.asMangaCover() else item.artwork!!.thumbnailUrl,
                null,
                Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
                onSuccess = { measured(it); onSmall() },
                onError = { smallFailed = true; onSmall() },
            )
            AsyncImage(
                sharp,
                null,
                Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
                onSuccess = { sharpFailed = false; measured(it) },
                onError = { sharpFailed = true },
            )
        }
        if (smallFailed && sharpFailed) CoverRetry { attempt++ }
    }
}

/** In the middle of a cover that could not be loaded: it says so, and asks for it again. */
@Composable
internal fun BoxScope.CoverRetry(onRetry: () -> Unit) {
    val label = stringResource(MR.strings.tsuzuki_retry_cover)
    Box(
        Modifier.align(Alignment.Center).size(48.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onRetry).semantics { contentDescription = label },
        Alignment.Center,
    ) {
        Icon(TsuzukiIcons.RefreshCw, null, Modifier.size(24.dp), tint = TsuzukiTheme.colors.secondary)
    }
}

/** The title's own cover may be a file of the reader's, which only the title knows. */
internal fun CoverItem.own(custom: Boolean) = artwork == null || (current && custom)
internal fun CoverItem.picture(manga: Manga, custom: Boolean): Any = if (own(custom)) manga else artwork!!.url

internal const val SampleRatio = 2f / 3f
internal val LiftedShadow = 10.dp

private val UnderCover = 16.dp

/** How much smaller the covers at the sides are. */
private const val Recede = 0.1f
