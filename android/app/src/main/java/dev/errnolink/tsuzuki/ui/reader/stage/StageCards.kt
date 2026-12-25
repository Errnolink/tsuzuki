package dev.errnolink.tsuzuki.ui.reader.stage

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.layout.SubcomposeLayoutState
import androidx.compose.ui.layout.SubcomposeSlotReusePolicy
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.util.lerp
import dev.errnolink.tsuzuki.designsystem.GlassContext
import dev.errnolink.tsuzuki.designsystem.GlassMaterial
import dev.errnolink.tsuzuki.designsystem.GlassSurface
import dev.errnolink.tsuzuki.designsystem.LocalTsuzukiColors
import dev.errnolink.tsuzuki.designsystem.MaterialSymbols
import dev.errnolink.tsuzuki.designsystem.TsuzukiCorners
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.ui.reader.CardMargin
import dev.errnolink.tsuzuki.ui.reader.LocalReaderMorphSources
import dev.errnolink.tsuzuki.ui.reader.readerCardPlace
import dev.errnolink.tsuzuki.ui.reader.readerCardsStandBeside
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.util.WeakHashMap
import kotlin.math.roundToInt

/** What the row's buttons open. */
internal enum class StageCard { Chapters, Settings, Light }

@Stable
internal class StageCardContent(val card: StageCard, val onDismiss: () -> Unit, val content: @Composable () -> Unit)

/**
 * The sheet of the stage. It grows out of the button that opens it: [progress] says how far, 0 the button and 1 the
 * sheet, and can turn around at any point.
 */
@Stable
internal class StageCards {
    /** The card that is open, or still on its way back into its button. */
    var card by mutableStateOf<StageCardContent?>(null)
        private set

    /** Where [progress] is heading. */
    var open by mutableStateOf(false)
        private set

    /** Held by a finger, which then says where it is. */
    private var pulled by mutableStateOf(false)
    private var speed = 0f
    private var arrived = false
    val progress = Animatable(0f)

    /** In pixels, from the lower edge of the screen, as last measured. */
    var height by mutableIntStateOf(0)

    /** Where the buttons stand. Written while the row is laid out, which happens before the sheet is. */
    var chaptersAt by mutableStateOf(Rect.Zero)
    var settingsAt by mutableStateOf(Rect.Zero)

    /** How pressed the button of a card looks at the moment, 0 to 1. */
    var firm: (StageCard) -> Float = { 0f }
    fun source(card: StageCard): Rect = if (card == StageCard.Chapters) chaptersAt else settingsAt
    private val source: Rect get() = source(card?.card ?: StageCard.Settings)

    /** The cards the row's buttons open. They are put together while nothing moves, see [BuildAhead]. */
    val ahead = mutableStateListOf<StageCardContent>()

    /** These two change the page, so it moves to where it can be seen beside them. */
    val movesPage: Boolean get() = card.let { it != null && it.card != StageCard.Chapters }

    /** Whether the button of [card] is the one with something open. Light is one of the settings. */
    fun shows(card: StageCard): Boolean = open && (this.card?.card == StageCard.Chapters) == (card == StageCard.Chapters)

    /** [there] when the card was open before the reader was: a turned screen brings it back as it was. */
    fun show(card: StageCardContent, there: Boolean) {
        if (there) arrived = true
        this.card = card
        open = true
    }

    fun hide(card: StageCardContent) {
        if (this.card === card) open = false
    }

    /** A finger moves the sheet by [by] pixels, down being more. */
    fun pull(scope: CoroutineScope, by: Float) {
        pulled = true
        val way = (height - source.height).coerceAtLeast(1f)
        scope.launch(start = CoroutineStart.UNDISPATCHED) { progress.snapTo((progress.value - by / way).coerceIn(0f, 1f)) }
    }

    /** The finger let go, moving at [velocity] pixels a second. */
    fun letGo(velocity: Float, fast: Float) {
        if (!pulled) return
        speed = -velocity / (height - source.height).coerceAtLeast(1f)
        if (velocity > fast || velocity > -fast && progress.value < StaysOpenFrom) card?.onDismiss?.invoke()
        pulled = false
    }

    suspend fun run(reduced: Boolean) = snapshotFlow { open to pulled }.collectLatest { (open, pulled) ->
        if (pulled) return@collectLatest
        val end = if (open) 1f else 0f
        when {
            arrived && open -> progress.snapTo(end)
            reduced -> progress.animateTo(end, tween(FadeMillis))
            else -> {
                // The next frame puts the sheet together and is a long one. A spring that ran through it would come out
                // of it several steps further, so it starts after it.
                if (open && progress.value == 0f) withFrameNanos {}
                progress.animateTo(end, if (open) CardOpening else CardClosing, initialVelocity = speed)
            }
        }
        arrived = false
        speed = 0f
        if (!open) card = null
    }
}

private val CardOpening = spring<Float>(0.9f, 380f)
private val CardClosing = spring<Float>(1f, 620f)
internal const val FadeMillis = 150
private const val StaysOpenFrom = 0.75f
private val DismissSpeed = 700.dp

/**
 * Shows [content] in the stage's sheet while [visible]. The stage draws it, wherever this is called. With [ahead] it is
 * already there when its button is pressed; [version] says when such a sheet has to be put together anew.
 */
@Composable
internal fun InStageCard(
    card: StageCard,
    visible: Boolean,
    onDismissRequest: () -> Unit,
    ahead: Boolean = false,
    version: Any? = null,
    content: @Composable () -> Unit,
) {
    val cards = LocalReaderMorphSources.current?.cards ?: return
    val dismiss by rememberUpdatedState(onDismissRequest)
    val body by rememberUpdatedState(content)
    val shown = remember(cards, card, version) { StageCardContent(card, { dismiss() }) { body() } }
    var there by remember(cards) { mutableStateOf(visible) }
    DisposableEffect(shown, visible) {
        if (visible) cards.show(shown, there) else cards.hide(shown)
        there = false
        onDispose {}
    }
    DisposableEffect(shown) { onDispose { cards.hide(shown) } }
    DisposableEffect(shown, ahead) {
        if (ahead) cards.ahead += shown
        onDispose { cards.ahead -= shown }
    }
}

/** What the content of a card keeps free at its lower end, for the system's own bar. Lists scroll behind it. */
internal val LocalCardInset = compositionLocalOf { 0.dp }

/** What lies under an open card. All of it leads back. */
@Composable
internal fun BoxScope.StageCardShade(cards: StageCards) {
    val card = cards.card ?: return
    Box(
        Modifier
            .matchParentSize()
            // A card that changes the page leaves it as bright as it is.
            .drawBehind { if (!cards.movesPage) drawRect(Color.Black, alpha = CardShade * cards.progress.value.coerceIn(0f, 1f)) }
            .then(if (cards.open) Modifier.pointerInput(card) { detectTapGestures { card.onDismiss() } } else Modifier),
    )
}

/** The open card. It has to come after the row, whose buttons it grows out of. [rest] says that nothing on the stage moves. */
@Composable
internal fun StageCardHost(cards: StageCards, glass: GlassContext?, rest: Boolean) {
    val reduced = TsuzukiTheme.motion.reduced
    val scope = rememberCoroutineScope()
    LaunchedEffect(cards, reduced) { cards.run(reduced) }
    PredictiveBackHandler(enabled = cards.open) { gesture ->
        try {
            gesture.collect { cards.progress.snapTo(1f - it.progress * BackFollow) }
            cards.card?.onDismiss?.invoke()
        } catch (e: CancellationException) {
            scope.launch { cards.progress.animateTo(1f, CardOpening) }
            throw e
        }
    }
    val sheets = remember(cards, glass) { StageSheets(cards, glass) }
    BuildAhead(sheets, rest)
    SubcomposeLayout(sheets.slots) { constraints ->
        sheets.room = constraints
        val sheet = cards.card?.let {
            sheets.waiting.remove(it)
            subcompose(it, sheets.of(it)).firstOrNull()?.measure(constraints)
        }
        layout(sheet?.width ?: 0, sheet?.height ?: 0) { sheet?.place(0, 0) }
    }
}

/** The sheets that are put together: the one on screen, and those waiting for their button. */
private class StageSheets(val cards: StageCards, private val glass: GlassContext?) {
    val slots = SubcomposeLayoutState(SubcomposeSlotReusePolicy(0))
    var room: Constraints? = null
    val waiting = mutableMapOf<StageCardContent, SubcomposeLayoutState.PrecomposedSlotHandle>()
    private val made = WeakHashMap<StageCardContent, @Composable () -> Unit>()

    /** The same function each time, or what was built ahead would be composed again. */
    fun of(card: StageCardContent): @Composable () -> Unit = made.getOrPut(card) { { StageSheet(cards, card, glass) } }
}

/**
 * Puts the sheets of the row's buttons together while the controls stand still, a few milliseconds in each frame. The
 * frame that opens one then only has to draw it. They go with the controls, so a reader who only reads holds none.
 */
@Composable
private fun BuildAhead(sheets: StageSheets, rest: Boolean) {
    val cards = sheets.cards
    val wanted = cards.ahead.toList()
    val free = rest && cards.card == null
    LaunchedEffect(sheets, wanted, free) {
        // Not while one is open: taking another apart is work too.
        if (!free) return@LaunchedEffect
        (sheets.waiting.keys - wanted.toSet()).forEach { sheets.waiting.remove(it)?.dispose() }
        for (card in wanted) {
            if (card in sheets.waiting) continue
            withFrameNanos {}
            if (cards.card != null) return@LaunchedEffect
            val build = sheets.slots.createPausedPrecomposition(card, sheets.of(card))
            var kept = false
            try {
                while (!build.isComplete) {
                    val end = System.nanoTime() + SliceNanos
                    build.resume { System.nanoTime() >= end }
                    withFrameNanos {}
                    if (cards.card != null) return@LaunchedEffect
                }
                val sheet = build.apply()
                sheets.waiting[card] = sheet
                kept = true
                // A little higher each time, so a list puts a few of its rows together in a frame and not all of them.
                for (share in RoomShares) {
                    withFrameNanos {}
                    if (cards.card != null) return@LaunchedEffect
                    val room = sheets.room ?: break
                    if (sheet.placeablesCount > 0) sheet.premeasure(0, room.copy(maxHeight = (room.maxHeight * share).roundToInt()))
                }
            } finally {
                // The button was pressed in the middle of it: the sheet that opens finishes what is there.
                if (!kept && cards.card !== card) build.cancel()
            }
        }
    }
}

/** What building ahead may take of a frame. */
private const val SliceNanos = 3_000_000L
private val RoomShares = listOf(0.2f, 0.3f, 0.4f, 0.5f, 0.6f, 1f)

@Composable
private fun StageSheet(cards: StageCards, card: StageCardContent, glass: GlassContext?) {
    val reduced = TsuzukiTheme.motion.reduced
    val scope = rememberCoroutineScope()
    val place = readerCardPlace((LocalConfiguration.current.screenHeightDp * CardShare).dp)
    val beside = readerCardsStandBeside()
    val kept = WindowInsets.systemBarsIgnoringVisibility.union(WindowInsets.displayCutout)
    val keyboard = WindowInsets.ime
    val density = LocalDensity.current
    val inset = with(density) { kept.getBottom(this).toDp() }
    val corner = TsuzukiCorners.sheet
    val shape = remember(cards, card, corner, reduced) {
        fun at() = if (reduced) 1f else cards.progress.value.coerceIn(0f, 1f)
        val top = MovingCorner { lerp(buttonCorner(cards.firm(card.card)), corner.toPx(), at()) }
        val bottom = MovingCorner { lerp(buttonCorner(cards.firm(card.card)), 0f, at()) }
        RoundedCornerShape(topStart = top, topEnd = top, bottomEnd = bottom, bottomStart = bottom)
    }
    val colors = TsuzukiTheme.colors
    val icon = rememberVectorPainter(if (card.card == StageCard.Chapters) MaterialSymbols.Chapters else MaterialSymbols.Settings)
    // The groups in a card stand out from it by being lighter than it. Solid, because a chapter row draws its ground
    // more than once.
    val raised = remember(colors) { colors.copy(grouped = colors.text.copy(alpha = 0.08f).compositeOver(colors.glassTint)) }
    val fast = with(density) { DismissSpeed.toPx() }
    val pulls = remember(cards, scope, fast) { PullsCard(cards, scope, fast) }

    GlassSurface(
        glass,
        Modifier
            .layout { measurable, constraints ->
                val lifted = keyboard.getBottom(this)
                val surface = measurable.measure(
                    Constraints(maxWidth = constraints.maxWidth, maxHeight = (constraints.maxHeight - kept.getTop(this) - CardHeadroom.roundToPx() - lifted).coerceAtLeast(0)),
                )
                val t = if (reduced) 1f else cards.progress.value.coerceIn(0f, 1f)
                val from = cards.source(card.card)
                val left = lerp(from.left, cardLeft(constraints.maxWidth, place.maxWidth, beside, kept.getRight(this, layoutDirection)), t)
                val bottom = lerp(from.bottom, (constraints.maxHeight - lifted).toFloat(), t)
                layout(constraints.maxWidth, constraints.maxHeight) { surface.place(left.roundToInt(), bottom.roundToInt() - surface.height) }
            }
            .graphicsLayer { if (reduced) alpha = cards.progress.value },
        shape = shape,
        material = GlassMaterial.Thick,
    ) {
        Layout(
            content = {
                Box(
                    Modifier
                        .graphicsLayer {
                            alpha = ((cards.progress.value - 0.25f) / 0.5f).coerceIn(0f, 1f)
                            // No layer of its own to be made in the middle of the motion.
                            compositingStrategy = CompositingStrategy.ModulateAlpha
                        }
                        .pointerInput(Unit) { detectTapGestures {} }
                        .nestedScroll(pulls)
                        .draggable(
                            rememberDraggableState { cards.pull(scope, it) },
                            Orientation.Vertical,
                            enabled = cards.open,
                            onDragStopped = { cards.letGo(it, fast) },
                        ),
                ) {
                    key(card) { CompositionLocalProvider(LocalTsuzukiColors provides raised, LocalCardInset provides inset, content = card.content) }
                }
            },
            // A list is read, so less of the page shows through than under the row. It leaves and comes back as the button.
            modifier = Modifier.drawBehind {
                val button = if (reduced) 0f else 1f - (cards.progress.value / 0.35f).coerceIn(0f, 1f)
                drawRect(colors.glassTint, alpha = CardGround * (1f - button))
                if (button == 0f) return@drawBehind
                val firm = cards.firm(card.card)
                buttonGround(colors, firm, button)
                symbol(icon, Offset(cards.source(card.card).width / 2f, size.height - cards.source(card.card).height / 2f), colors.buttonInk(firm), button)
            },
        ) { parts, room ->
            val from = cards.source(card.card)
            val full = cardWidth(room.maxWidth, place.maxWidth)
            val body = parts[0].measure(Constraints(full, full, 0, minOf(room.maxHeight, place.maxHeight.roundToPx())))
            if (cards.card === card) cards.height = body.height
            val t = if (reduced) 1f else cards.progress.value
            val sides = t.coerceIn(0f, 1f)
            val width = lerp(from.width, full.toFloat(), sides).roundToInt().coerceAtLeast(1)
            val height = lerp(from.height, body.height.toFloat(), t).roundToInt().coerceAtLeast(1)
            // The card stands where it will be read from the start; the sheet only uncovers it.
            val left = cardLeft(room.maxWidth, place.maxWidth, beside, kept.getRight(this, layoutDirection))
            layout(width, height) { body.place((left - lerp(from.left, left, sides)).roundToInt(), 0) }
        }
    }
}

private fun Density.cardWidth(room: Int, most: Dp): Int = if (most.isSpecified) minOf(room, most.roundToPx()) else room

/** At the side a card stands clear of the edge; below, it is as wide as the screen or in the middle of a wide one. */
private fun Density.cardLeft(room: Int, most: Dp, beside: Boolean, rightInset: Int): Float {
    val width = cardWidth(room, most)
    return if (beside) (room - width - rightInset - CardMargin.roundToPx()).toFloat() else (room - width) / 2f
}

/** A list at its end hands the finger on to the sheet, and gets it back once the sheet stands again. */
private class PullsCard(private val cards: StageCards, private val scope: CoroutineScope, private val fast: Float) : NestedScrollConnection {
    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (source != NestedScrollSource.UserInput || available.y >= 0f || cards.progress.value >= 1f || !cards.open) return Offset.Zero
        cards.pull(scope, available.y)
        return Offset(0f, available.y)
    }

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        if (source != NestedScrollSource.UserInput || available.y <= 0f || !cards.open) return Offset.Zero
        cards.pull(scope, available.y)
        return Offset(0f, available.y)
    }

    override suspend fun onPreFling(available: Velocity): Velocity {
        if (cards.progress.value >= 1f) {
            cards.letGo(0f, fast)
            return Velocity.Zero
        }
        cards.letGo(available.y, fast)
        return available
    }
}

/** A corner that is read while drawing, so a shape can move without a new one for every frame. */
internal class MovingCorner(private val radius: Density.() -> Float) : CornerSize {
    override fun toPx(shapeSize: Size, density: Density): Float = density.radius().coerceIn(0f, shapeSize.minDimension / 2f)
}

/** How far a card follows the finger of a back gesture, as a part of its way home. */
private const val BackFollow = 0.35f
private const val CardShade = 0.28f
private const val CardGround = 0.7f

/** The most a card takes of the height, so the page stays in sight above it. */
private const val CardShare = 0.62f
private val CardHeadroom = 12.dp
