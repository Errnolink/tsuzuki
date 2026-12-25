package dev.errnolink.tsuzuki.ui.browse

import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.ScrollableDefaults
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PageSize
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import dev.errnolink.tsuzuki.designsystem.M3Motion
import dev.errnolink.tsuzuki.designsystem.Skeleton
import dev.errnolink.tsuzuki.designsystem.SkeletonClock
import dev.errnolink.tsuzuki.designsystem.TsuzukiCorners
import dev.errnolink.tsuzuki.designsystem.TsuzukiSpacing
import dev.errnolink.tsuzuki.designsystem.TsuzukiText
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.designsystem.coverShape
import dev.errnolink.tsuzuki.ui.details.descriptionStory
import dev.errnolink.tsuzuki.ui.motion.MangaHero
import dev.errnolink.tsuzuki.ui.shell.CoverTile
import dev.errnolink.tsuzuki.ui.shell.fitsWide
import dev.errnolink.tsuzuki.ui.shell.isLowScreen
import dev.errnolink.tsuzuki.ui.shell.pageTitleHeight
import dev.errnolink.tsuzuki.ui.shell.statusBarTopInset
import kotlinx.coroutines.launch
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.asMangaCover
import kotlin.math.abs

/** Titles in the stack; the shelf below goes on with the rest. */
internal const val CoverStackSize = 8

/** Where a cover of the stack is drawn. Lengths are parts of the front cover's width. */
internal data class StackPlace(
    /** Distance of the cover's right edge from the right edge of the front cover's place. */
    val right: Float,
    val scale: Float,
    /** How much of the shade behind the front cover lies on it. */
    val shade: Float,
    val alpha: Float,
)

/**
 * The place of a cover [distance] covers behind the front one: 0 is the front, whole and unshaded;
 * the next ones look out from behind it on the right, each smaller and darker; below 0 it has gone
 * off to the left at its full size, as fast as the finger.
 */
internal fun stackPlace(distance: Float): StackPlace = if (distance <= 0f) {
    StackPlace(right = distance, scale = 1f, shade = 0f, alpha = 1f)
} else {
    StackPlace(
        right = StackStep * distance,
        scale = 1f - 0.1f * distance.coerceAtMost(3f),
        shade = (0.3f * distance).coerceAtMost(0.6f),
        alpha = (3f - distance).coerceIn(0f, 1f),
    )
}

private const val StackStep = 0.385f

private class StackSize(val width: Dp, val height: Dp)

@Composable
private fun stackSize(room: Dp): StackSize {
    // On a short or wide screen the height decides.
    val height = minOf(room * 0.62f * 1.5f, LocalConfiguration.current.screenHeightDp.dp * 0.56f)
    if (!fitsWide()) return StackSize(height / 1.5f, height)
    val width = wideStackWidth(room, height)
    return StackSize(width, width * 1.5f)
}

/** The front cover, the part of the two behind it that shows, and the words beside them. */
internal fun wideStackWidth(room: Dp, height: Dp): Dp =
    minOf(height / 1.5f, WideStackMax, (room - WideWordsMin - TsuzukiSpacing.gutter * 4) / StackReach)

/** Where the words beside a stack of this width begin. */
private fun wordsStart(width: Dp): Dp = TsuzukiSpacing.gutter * 3 + width * StackReach

/** The right edge of the last cover that is wholly there, in front covers. */
private const val StackReach = 1f + StackStep * 2
private val WideStackMax = 240.dp
private val WideWordsMin = 200.dp
private val WideWordsMax = 600.dp

/**
 * The covers on top of Browse and the words of the front one. [source] says whose list they are: over the covers,
 * or on a low screen beside them, where the sources below have to stay in view.
 */
@Composable
internal fun BrowseCoverStack(
    items: List<Manga>,
    /** A new shelf starts at its first cover. */
    shelfKey: Any?,
    light: CoverLight,
    onOpen: (Manga) -> Unit,
    source: (@Composable () -> Unit)? = null,
) = key(shelfKey) {
    val state = rememberPagerState { items.size }
    val front = items[state.currentPage.coerceIn(items.indices)]
    // Another cover in front starts with its story closed.
    var storyOpen by rememberSaveable(front.id) { mutableStateOf(false) }
    val beside = fitsWide() && isLowScreen()
    Column(Modifier.fillMaxWidth().coverLight(MangaHero.peekCardColor(front.id), light)) {
        if (!beside) Box(Modifier.padding(horizontal = TsuzukiSpacing.gutter)) { source?.invoke() }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val room = maxWidth
            val stack = stackSize(room)
            if (fitsWide()) {
                Stack(state, items, stack, room, onOpen)
                // The words lie on the stack: a swipe on them still turns it, and a tap does not reach the cover hidden below.
                val turns = Modifier.scrollable(
                    state,
                    Orientation.Horizontal,
                    reverseDirection = ScrollableDefaults.reverseDirection(LocalLayoutDirection.current, Orientation.Horizontal, reverseScrolling = false),
                    flingBehavior = PagerDefaults.flingBehavior(state),
                )
                val words: @Composable (Dp, Modifier) -> Unit = { height, modifier ->
                    WideWords(
                        front,
                        minOf(WideWordsMax, room - wordsStart(stack.width) - TsuzukiSpacing.gutter),
                        height,
                        storyOpen,
                        { storyOpen = it },
                        { onOpen(front) },
                        // The words leave with their cover and the next ones come in with theirs.
                        modifier.graphicsLayer { alpha = 1f - 2f * abs(state.currentPageOffsetFraction).coerceAtMost(0.5f) },
                    )
                }
                val at = Modifier.padding(start = wordsStart(stack.width), end = TsuzukiSpacing.gutter)
                if (beside && source != null) {
                    // The line stays at the top of the covers, however long the words under it are.
                    Box(at.padding(top = 8.dp, bottom = 20.dp).heightIn(min = stack.height).fillMaxWidth().then(turns)) {
                        source()
                        words(stack.height - TsuzukiSpacing.touchTarget, Modifier.align(Alignment.CenterStart).padding(top = TsuzukiSpacing.touchTarget))
                    }
                } else {
                    words(stack.height, Modifier.align(Alignment.CenterStart).then(at).padding(bottom = 12.dp).then(turns))
                }
            } else Column {
                Stack(state, items, stack, room, onOpen)
                val story = remember(front.description) { browseSynopsis(front.description) }
                // The words leave with their cover and the next ones come in with theirs; the room they take follows them.
                Column(
                    Modifier
                        .fillMaxWidth()
                        // Outside the room that opens and closes, so that no line of a story shows below it.
                        .padding(bottom = 14.dp)
                        .animateWords()
                        .padding(horizontal = TsuzukiSpacing.gutter)
                        .padding(top = 6.dp)
                        .graphicsLayer { alpha = 1f - 2f * abs(state.currentPageOffsetFraction).coerceAtMost(0.5f) },
                ) {
                    // The cover above already says it to a screen reader.
                    TsuzukiText(front.title, Modifier.clearAndSetSemantics { }, TsuzukiTheme.typography.title2, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    // A short story under the name when the source has one; without, nothing and no room kept.
                    if (story.isNotBlank()) {
                        key(front.id) {
                            BrowseSynopsis(
                                story, TsuzukiTheme.typography.footnote, room - TsuzukiSpacing.gutter * 2, closedLines = 3,
                                storyOpen, { storyOpen = it }, { onOpen(front) }, Modifier.padding(top = 4.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

/** The story under a cover in Browse: plain words, and empty when the source has none or only markup. */
internal fun browseSynopsis(description: String?): String = descriptionStory(description.orEmpty())

/** The room of the words follows them, whether another cover came or a story opened. */
@Composable
private fun Modifier.animateWords(): Modifier =
    animateContentSize(if (TsuzukiTheme.motion.reduced) snap() else tween(M3Motion.Medium2, easing = M3Motion.Standard))

/** The words of the front cover where the stack leaves room beside it: the whole name first, then what still fits of the story. */
@Composable
private fun WideWords(
    front: Manga,
    width: Dp,
    height: Dp,
    open: Boolean,
    onOpenChange: (Boolean) -> Unit,
    onOpen: () -> Unit,
    modifier: Modifier,
) {
    val story = remember(front.description) { browseSynopsis(front.description) }
    val type = TsuzukiTheme.typography
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    // A long name in a narrow room gets smaller before it pushes the story out.
    val title = remember(front.title, type, width, density) {
        val steps = listOf(type.title1, type.title2, type.title3)
        val room = Constraints(maxWidth = with(density) { width.roundToPx() })
        steps.firstOrNull { measurer.measure(front.title, it, constraints = room).lineCount <= 4 } ?: steps.last()
    }
    val lines = remember(front.title, title, type, width, height, density) {
        with(density) {
            val name = measurer.measure(front.title, title, maxLines = 6, constraints = Constraints(maxWidth = width.roundToPx(), maxHeight = height.roundToPx()))
            wideStoryLines(height.toPx() - name.size.height - WordsGap.toPx(), type.callout.lineHeight.toPx())
        }
    }
    Column(modifier.animateWords().width(width), verticalArrangement = Arrangement.spacedBy(WordsGap)) {
        TsuzukiText(front.title, Modifier.heightIn(max = height).clearAndSetSemantics { }, title, maxLines = 6, overflow = TextOverflow.Ellipsis)
        if (story.isNotBlank()) {
            key(front.id) { BrowseSynopsis(story, type.callout, width, lines, open, onOpenChange, onOpen, endsInMore = true) }
        }
    }
}

private val WordsGap = 8.dp

/** Lines of a closed story in the [room] under its name. Under a very long name two still show, so that there is something to tap. */
internal fun wideStoryLines(room: Float, line: Float): Int = (room / line).toInt().coerceIn(2, 8)

@Composable
private fun Stack(state: PagerState, items: List<Manga>, stack: StackSize, room: Dp, onOpen: (Manga) -> Unit) {
    val scope = rememberCoroutineScope()
    val reduced = TsuzukiTheme.motion.reduced
    val rtl = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1f else 1f
    val gutter = TsuzukiSpacing.gutter
    HorizontalPager(
        state = state,
        // The end room lets the last cover come to the front as well.
        contentPadding = PaddingValues(start = gutter, end = (room - gutter - stack.width).coerceAtLeast(0.dp), top = 8.dp, bottom = 20.dp),
        pageSize = PageSize.Fixed(stack.width),
        // Far enough that a cover which leaves is off the screen.
        pageSpacing = gutter + 8.dp,
        beyondViewportPageCount = 3,
        key = { items[it].id },
    ) { page ->
        val manga = items[page]
        val current = page == state.currentPage
        val cover = remember(manga) { manga.asMangaCover() }
        var ratio by remember(manga.id) { mutableFloatStateOf(cover.ratio?.takeIf { it.isFinite() && it > 0f } ?: (2f / 3f)) }
        val corner = TsuzukiCorners.cover
        val shape = coverShape()
        Box(
            Modifier
                .zIndex(-page.toFloat())
                .size(stack.width, stack.height)
                .graphicsLayer {
                    val distance = page - state.currentPage - state.currentPageOffsetFraction
                    if (distance <= 0f) return@graphicsLayer
                    val place = stackPlace(distance)
                    val laidOut = distance * (size.width + (gutter + 8.dp).toPx())
                    translationX = rtl * (place.right * size.width + size.width * (1f - place.scale) / 2f - laidOut)
                    scaleX = place.scale
                    scaleY = place.scale
                    alpha = place.alpha
                },
            contentAlignment = Alignment.Center,
        ) {
            CoverTile(
                cover = cover,
                title = manga.title,
                fixedRatio = ratio,
                shape = null,
                coverModifier = Modifier.fillMaxWidth(),
                inLibraryCheck = manga.favorite,
                onImage = { image ->
                    ratio = image.width.toFloat() / image.height
                    MangaHero.prepareCardColor(manga.id, image)
                },
                modifier = Modifier
                    // Whole and at its own shape: a tall cover gets narrower, a wide one lower.
                    .width(minOf(stack.width, stack.height * ratio))
                    .graphicsLayer {
                        shadowElevation = 14.dp.toPx()
                        this.shape = shape
                    }
                    .drawWithContent {
                        drawContent()
                        val shade = stackPlace(page - state.currentPage - state.currentPageOffsetFraction).shade
                        if (shade > 0f) drawRoundRect(Color.Black.copy(alpha = shade), cornerRadius = CornerRadius(corner.toPx()))
                    }
                    .then(
                        if (current) {
                            Modifier.clickable(role = Role.Button) { onOpen(manga) }
                        } else {
                            Modifier
                                .clickable(remember { MutableInteractionSource() }, indication = null) {
                                    scope.launch { if (reduced) state.scrollToPage(page) else state.animateScrollToPage(page) }
                                }
                                .clearAndSetSemantics { }
                        },
                    ),
            )
        }
    }
}

/** The page's top takes the colour of [seed] and is itself again at the foot of the stack. It scrolls away with it. */
@Composable
private fun Modifier.coverLight(seed: Color?, shared: CoverLight): Modifier {
    val colors = TsuzukiTheme.colors
    val light by animateColorAsState(
        if (seed == null) colors.background else lerp(colors.background, seed, if (colors.isDark) 0.62f else 0.34f),
        if (TsuzukiTheme.motion.reduced) snap() else tween(M3Motion.Medium4, easing = M3Motion.Standard),
        label = "Light of the front cover",
    )
    val above = with(LocalDensity.current) { (statusBarTopInset() + pageTitleHeight() + 8.dp).toPx() }
    return drawBehind {
        shared.color = light
        drawLight(light, colors.background, above, 0f, size.width, size.height)
    }
}

/** The colour the front cover gives the page now, for [coverLightSides]. */
internal class CoverLight {
    var color: Color by mutableStateOf(Color.Unspecified)
}

private fun DrawScope.drawLight(light: Color, ground: Color, above: Float, left: Float, width: Float, height: Float) {
    // Pulled down past its top, the page shows more of the same colour.
    drawRect(light, Offset(left, -above - height), Size(width, height + 1f))
    drawRect(
        Brush.verticalGradient(0f to light, 0.35f to light, 1f to ground, startY = -above, endY = height),
        Offset(left, -above),
        Size(width, height + above),
    )
}

/** The same light where a cutout or a bar keeps the list off the edge of the window: the list draws nothing there. */
@Composable
internal fun Modifier.coverLightSides(light: CoverLight, state: LazyListState, stackKey: Any): Modifier {
    if (!fitsWide()) return this
    val ground = TsuzukiTheme.colors.background
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val sides = WindowInsets.safeDrawing
    val left = sides.getLeft(density, direction).toFloat()
    val right = sides.getRight(density, direction).toFloat()
    if (left == 0f && right == 0f) return this
    val above = with(density) { (statusBarTopInset() + pageTitleHeight() + 8.dp).toPx() }
    return drawBehind {
        if (light.color == Color.Unspecified) return@drawBehind
        val info = state.layoutInfo
        val stack = info.visibleItemsInfo.firstOrNull { it.key == stackKey } ?: return@drawBehind
        translate(top = (stack.offset - info.viewportStartOffset).toFloat()) {
            if (left > 0f) drawLight(light.color, ground, above, -left, left, stack.size.toFloat())
            if (right > 0f) drawLight(light.color, ground, above, size.width, right, stack.size.toFloat())
        }
    }
}

/** The room of the covers while they load. [source] says whose list they are when that is known; until then its room waits. */
@Composable
internal fun BrowseCoverStackSkeleton(source: (@Composable () -> Unit)? = null) = BoxWithConstraints(Modifier.fillMaxWidth()) {
    val stack = stackSize(maxWidth)
    val wide = fitsWide()
    val words = wordsStart(stack.width)
    // As with the covers: over them, or on a low screen beside them.
    val beside = wide && isLowScreen()
    val room = if (beside) 0.dp else TsuzukiSpacing.touchTarget
    if (!beside) Box(Modifier.align(Alignment.TopStart).padding(horizontal = TsuzukiSpacing.gutter).heightIn(min = TsuzukiSpacing.touchTarget)) { source?.invoke() }
    SkeletonClock {
        if (wide) {
            Skeleton(Modifier.padding(start = TsuzukiSpacing.gutter, top = room + 8.dp, bottom = 20.dp).size(stack.width, stack.height), shape = coverShape())
            if (beside) Box(Modifier.padding(start = words, end = TsuzukiSpacing.gutter, top = 8.dp)) { source?.invoke() }
            Skeleton(
                // Under the line, wherever that is, as the words are.
                Modifier.align(Alignment.CenterStart).padding(start = words, top = TsuzukiSpacing.touchTarget, bottom = 12.dp).width(stack.width)
                    .height(with(LocalDensity.current) { TsuzukiTheme.typography.title1.lineHeight.toDp() }),
                shape = coverShape(),
            )
        } else Column(Modifier.padding(start = TsuzukiSpacing.gutter, end = TsuzukiSpacing.gutter, top = room + 8.dp, bottom = 14.dp)) {
            Skeleton(Modifier.size(stack.width, stack.height), shape = coverShape())
            // The name, then a short story: the room the words of a cover with a story take.
            val type = TsuzukiTheme.typography
            Skeleton(Modifier.padding(top = 6.dp).width(stack.width * 0.6f).height(with(LocalDensity.current) { (type.title2.lineHeight * 2).toDp() }), shape = coverShape())
            Skeleton(Modifier.padding(top = 4.dp).fillMaxWidth(0.9f).height(with(LocalDensity.current) { (type.footnote.lineHeight * 3).toDp() }), shape = coverShape())
        }
    }
}
