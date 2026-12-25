package dev.errnolink.tsuzuki.ui.shell

import androidx.activity.compose.LocalActivity
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorProducer
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.node.LayoutAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import dev.errnolink.tsuzuki.designsystem.GlassBand
import dev.errnolink.tsuzuki.designsystem.GlassContext
import dev.errnolink.tsuzuki.designsystem.TopBarBlurStyle
import dev.errnolink.tsuzuki.designsystem.TsuzukiSize
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.designsystem.bandBlurEnabled
import dev.errnolink.tsuzuki.designsystem.forWords
import kotlinx.coroutines.flow.collectLatest

/** Where the fade over the covers ends, from the top of the screen. */
private val CoverFadeEnd = 115.dp

/** Room the fade keeps under the title when large text or a tall status bar pushes that down. */
private val CoverFadeTail = 26.dp

/** From the end of the row up to the line the title's letters stand on. */
private val TitleFoot = 22.dp

/** Small enough that a cover is still that cover. */
private val CoverFadeBlur = 9.dp

/** White on a white cover reads 3:1 from this much black on. */
internal const val CoverFadeDim = 0.44f

/** From here on the ink is white. Never a mix of the two: every grey between them is lost on a ground half-way as well. */
internal const val CoverInkTurn = 0.8f

/** How much of the page's own colour hides what is behind the title when no covers are. */
private const val PageFadeCover = 0.94f

/** Whole down to the foot of the title, gone at [end]. */
private fun fadeAt(y: Float, titleFoot: Float, end: Float): Float =
    1f - smooth((y - titleFoot) / (end - titleFoot).coerceAtLeast(1f))

private fun smooth(at: Float): Float = at.coerceIn(0f, 1f).let { it * it * (3f - 2f * it) }

/** The black at [y]: [CoverFadeDim] down to the foot of the title and a little more at the clock. */
internal fun coverFadeDim(y: Float, titleFoot: Float, end: Float): Float {
    if (y <= titleFoot) return CoverFadeDim + 0.1f * (1f - y / titleFoot.coerceAtLeast(1f)).coerceIn(0f, 1f)
    return CoverFadeDim * fadeAt(y, titleFoot, end)
}

/**
 * Whether the header takes its ground for covers, from the part of it they fill. The words between
 * two rows of covers leave more than a quarter of it filled, so a gap that passes changes nothing,
 * and between the two limits it stays as it [was].
 */
internal fun coversBehind(filled: Float, was: Boolean): Boolean = filled > if (was) 0.25f else 0.3f

/**
 * The covers of one page and how much of its header they are behind. [page] reads what moves them,
 * so that the header is drawn again when they do; the measuring is part of that draw. Where two pages
 * share the screen, [between] may say more than their covers do.
 */
class CoverGround(private val between: () -> Between = { Between.Measure }, private val page: () -> Any?) {
    enum class Between {
        Measure,

        /** The page that is leaving still fills most of the screen: its ground stays. */
        Stay,

        /** A page at its top fills most of the screen. Its own colour hides the covers of the other as well. */
        Bare,
    }


    private val covers = ArrayList<CoverMarkNode>()
    private var fresh = true

    private var over by mutableStateOf(true)

    /** 1 with covers behind the header, 0 with the bare page; between them only while it changes. */
    var share by mutableFloatStateOf(1f)
        private set

    internal fun add(cover: CoverMarkNode) { covers += cover }

    internal fun remove(cover: CoverMarkNode) { covers -= cover }

    /** Covers count in [height]; they begin to only once they fill the header itself, which is [least] high. */
    internal fun measure(width: Float, height: Float, least: Float = height) {
        page()
        when (between()) {
            Between.Stay -> return
            Between.Bare -> {
                over = false
                if (fresh) {
                    fresh = false
                    share = 0f
                }
                return
            }
            Between.Measure -> Unit
        }
        var filled = 0f
        var inside = 0f
        for (index in covers.indices) {
            val place = covers[index].place?.takeIf { it.isAttached } ?: continue
            val bounds = place.boundsInWindow()
            filled += bounds.width * (minOf(bounds.bottom, height) - maxOf(bounds.top, 0f)).coerceAtLeast(0f)
            inside += bounds.width * (minOf(bounds.bottom, least) - maxOf(bounds.top, 0f)).coerceAtLeast(0f)
        }
        val was = over && !fresh
        over = coversBehind(if (was) filled / (width * height) else inside / (width * least), was)
        if (fresh) {
            fresh = false
            share = if (over) 1f else 0f
        }
    }

    internal fun assumeCovers() {
        over = true
        share = 1f
    }

    /** The header shows nothing now, so its next look needs no change to be seen. */
    internal fun hidden() { fresh = true }

    /** A half-way mix would leave the title grey on grey wherever the scroll stops, so it runs on time. */
    internal suspend fun follow(spec: AnimationSpec<Float>) = snapshotFlow { over }.collectLatest { over ->
        val target = if (over) 1f else 0f
        if (share != target) animate(share, target, animationSpec = spec) { value, _ -> share = value }
    }
}

/** The ground a page's covers report to; null where the header does not care. */
val LocalCoverGround = staticCompositionLocalOf<CoverGround?> { null }

/** Counts this cover on [ground]. */
internal fun Modifier.coverMark(ground: CoverGround?): Modifier = if (ground == null) this else then(CoverMark(ground))

private data class CoverMark(val ground: CoverGround) : ModifierNodeElement<CoverMarkNode>() {
    override fun create() = CoverMarkNode(ground)
    override fun update(node: CoverMarkNode) = node.moveTo(ground)
    override fun InspectorInfo.inspectableProperties() { name = "coverMark" }
}

internal class CoverMarkNode(private var ground: CoverGround) : Modifier.Node(), LayoutAwareModifierNode {
    var place: LayoutCoordinates? = null
        private set

    override fun onAttach() = ground.add(this)

    override fun onDetach() {
        ground.remove(this)
        place = null
    }

    override fun onPlaced(coordinates: LayoutCoordinates) { place = coordinates }

    fun moveTo(other: CoverGround) {
        if (other === ground) return
        ground.remove(this)
        ground = other
        other.add(this)
    }
}

/**
 * The top of a page whose covers run up behind its title, the way a photo gallery does it: a small
 * blur, strongest behind the status bar and gone just below the title, and a little shade for the
 * white title. In the light theme the shade gives way to the page's colour where [ground] has no
 * covers behind the title. The size of [modifier] is the title row; [band] is read in draw.
 */
@Composable
internal fun CoverFade(
    band: () -> Float,
    ground: CoverGround,
    glass: GlassContext?,
    modifier: Modifier = Modifier,
    motionFraction: (() -> Float)? = null,
    /** Where the page begins beside a rail, which has a ground of its own: neither blur nor shade lies on it. */
) {
    val density = LocalDensity.current
    val endPx = with(density) { CoverFadeEnd.toPx() }
    val tailPx = with(density) { CoverFadeTail.toPx() }
    val statusPx = with(density) { statusBarTopInset().toPx() }
    val dark = TsuzukiTheme.colors.isDark
    val pageColor = TsuzukiTheme.colors.background
    val currentBand by rememberUpdatedState(band)
    val active by remember { derivedStateOf { currentBand() > 0.001f } }
    val motion = TsuzukiTheme.motion
    if (!dark) LaunchedEffect(ground, motion) { ground.follow(if (motion.reduced) snap() else tween(motion.chromeFadeMillis)) }
    if (!active) SideEffect { ground.hidden() }
    Box(modifier) {
        val reach = Modifier
            .matchParentSize()
            .layout { measurable, constraints ->
                val height = maxOf(endPx, constraints.maxHeight + tailPx).toInt()
                val placeable = measurable.measure(Constraints.fixed(constraints.maxWidth, height))
                layout(constraints.maxWidth, constraints.maxHeight) { placeable.place(0, 0) }
            }
            .graphicsLayer { alpha = currentBand().coerceIn(0f, 1f) }
        if (bandBlurEnabled(glass)) {
            GlassBand(
                context = glass,
                active = active,
                tintScale = 0f,
                fadeFromPxProvider = { statusPx * 0.6f },
                fadeToPxProvider = { endPx },
                motionFraction = motionFraction,
                blurStyle = TopBarBlurStyle.Progressive,
                blurRadius = CoverFadeBlur,
                modifier = reach,
            )
        }
        if (active) {
            Spacer(
                reach.drawWithCache {
                    // The line the letters stand on; below it the shade has room to end softly.
                    val foot = size.height - tailPx - TitleFoot.toPx()
                    val shade = Brush.verticalGradient(
                        *Array(13) { step ->
                            val at = step / 12f
                            at to Color.Black.copy(alpha = coverFadeDim(at * size.height, foot, size.height))
                        },
                    )
                    if (dark) return@drawWithCache onDrawBehind {
                        ground.assumeCovers()
                        drawRect(shade)
                    }
                    val bare = Brush.verticalGradient(
                        *Array(13) { step ->
                            val at = step / 12f
                            at to pageColor.copy(alpha = PageFadeCover * fadeAt(at * size.height, foot, size.height))
                        },
                    )
                    // The words between two rows grow with the text, and the ground with them.
                    val groundHeight = endPx * density.fontScale.coerceAtLeast(1f)
                    onDrawBehind {
                        ground.measure(size.width, groundHeight, endPx)
                        val covers = ground.share
                        if (covers > 0f) drawRect(shade, alpha = covers)
                        if (covers < 1f) drawRect(bare, alpha = 1f - covers)
                    }
                },
            )
        }
    }
}

/** The clock and the battery turn white with the title while covers are behind them. */
@Composable
internal fun CoverStatusBar(over: Boolean) {
    val view = LocalView.current
    val dark = TsuzukiTheme.colors.isDark
    val window = LocalActivity.current?.window
    if (!over || dark || window == null) return
    DisposableEffect(window) {
        val bars = WindowCompat.getInsetsController(window, view)
        bars.isAppearanceLightStatusBars = false
        onDispose { bars.isAppearanceLightStatusBars = true }
    }
}

/**
 * The same fade for a page of rows, always in the page's own colour. A row is words, which a small
 * blur leaves readable, so the blur stays whole down to the foot of the title.
 */
@Composable
internal fun PageFade(
    band: () -> Float,
    glass: GlassContext?,
    modifier: Modifier = Modifier,
    motionFraction: (() -> Float)? = null,
) {
    val density = LocalDensity.current
    val endPx = with(density) { CoverFadeEnd.toPx() }
    val tailPx = with(density) { CoverFadeTail.toPx() }
    val titlePx = with(density) { TitleFoot.toPx() }
    val pageColor = TsuzukiTheme.colors.background
    val currentBand by rememberUpdatedState(band)
    val active by remember { derivedStateOf { currentBand() > 0.001f } }
    var height by remember { mutableIntStateOf(0) }
    Box(modifier) {
        val reach = Modifier
            .matchParentSize()
            .layout { measurable, constraints ->
                height = maxOf(endPx, constraints.maxHeight + tailPx).toInt()
                val placeable = measurable.measure(Constraints.fixed(constraints.maxWidth, height))
                layout(constraints.maxWidth, constraints.maxHeight) { placeable.place(0, 0) }
            }
            .graphicsLayer { alpha = currentBand().coerceIn(0f, 1f) }
        if (bandBlurEnabled(glass)) {
            GlassBand(
                context = glass,
                active = active,
                tintScale = 0f,
                fadeFromPxProvider = { height - tailPx - titlePx },
                fadeToPxProvider = { height.toFloat() },
                motionFraction = motionFraction,
                blurStyle = TopBarBlurStyle.Progressive,
                blurRadius = CoverFadeBlur,
                showsPageThrough = false,
                modifier = reach,
            )
        }
        if (active) {
            Spacer(
                reach.drawWithCache {
                    val foot = size.height - tailPx - titlePx
                    val page = Brush.verticalGradient(
                        *Array(13) { step ->
                            val at = step / 12f
                            at to pageColor.copy(alpha = PageFadeCover * fadeAt(at * size.height, foot, size.height))
                        },
                    )
                    onDrawBehind { drawRect(page) }
                },
            )
        }
    }
}

/** Ink that is the page's own, or solid white with a soft shadow while covers are under it. */
class CoverInk internal constructor(val color: ColorProducer, val shadow: Shadow?)

@Composable
fun rememberCoverInk(under: () -> Float): CoverInk {
    val rest = TsuzukiTheme.colors.text
    val current by rememberUpdatedState(under)
    val over by remember { derivedStateOf { current() > CoverInkTurn } }
    val blur = with(LocalDensity.current) { 8.dp.toPx() }
    return remember(rest, over, blur) {
        CoverInk(
            { if (over) Color.White else rest },
            if (over) Shadow(Color.Black.copy(alpha = 0.5f), Offset(0f, blur / 8f), blur) else null,
        )
    }
}

@Composable
internal fun CoverText(text: String, ink: CoverInk, style: TextStyle, modifier: Modifier = Modifier) {
    BasicText(
        text,
        modifier,
        style.forWords(text).copy(shadow = ink.shadow),
        overflow = TextOverflow.Ellipsis,
        softWrap = false,
        maxLines = 1,
        color = ink.color,
    )
}

/** Height of the row a [PageTitle] stands in, without the space above and below it. */
@Composable
fun pageTitleHeight(): Dp = with(LocalDensity.current) {
    maxOf(
        48.dp,
        TsuzukiSize.topRow * fontScale.coerceIn(1f, 1.3f),
        TsuzukiTheme.typography.largeTitle.lineHeight.toDp(),
    )
}

/**
 * The name of a page whose covers scroll under it. It belongs in the leading slot of
 * [DeclareShellTop] with a `coverGround`; [under] is how far covers are under it, 0 to 1.
 */
@Composable
fun PageTitle(text: String, under: () -> Float, modifier: Modifier = Modifier) {
    val pull = headerPullAction()
    Box(modifier.heightIn(min = pageTitleHeight()), contentAlignment = Alignment.CenterStart) {
        CoverText(text, rememberCoverInk(under), TsuzukiTheme.typography.largeTitle, Modifier.semantics { heading(); pull() })
    }
}
