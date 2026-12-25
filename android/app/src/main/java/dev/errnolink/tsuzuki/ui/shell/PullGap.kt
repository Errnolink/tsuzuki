package dev.errnolink.tsuzuki.ui.shell

import android.text.format.DateFormat
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.ScrollableDefaults
import androidx.compose.foundation.gestures.snapping.SnapLayoutInfoProvider
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import dev.errnolink.tsuzuki.data.library.MissReason
import dev.errnolink.tsuzuki.data.library.UpdateFind
import dev.errnolink.tsuzuki.designsystem.ArrowDown
import dev.errnolink.tsuzuki.designsystem.Check
import dev.errnolink.tsuzuki.designsystem.PlainIconButton
import dev.errnolink.tsuzuki.designsystem.RefreshCw
import dev.errnolink.tsuzuki.designsystem.TsuzukiIcons
import dev.errnolink.tsuzuki.designsystem.TsuzukiText
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.designsystem.X
import dev.errnolink.tsuzuki.designsystem.forWords
import dev.errnolink.tsuzuki.ui.feed.FeedCover
import tachiyomi.domain.manga.model.MangaCover
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.sin
import java.util.Date
import kotlinx.coroutines.flow.first

private val Edge = 16.dp
private val CoverWide = 56.dp
private val CoverHigh = 84.dp
private val CoverGap = 8.dp
private val CoverTop = 4.dp

/** Keeps the round button off the header above it and the page below. */
private val GapTop = 8.dp
private val LineFoot = 3.dp

@Composable
internal fun PullNote.headline(armed: Boolean = false): String = when (kind) {
    PullKind.Pull -> stringResource(
        if (words == null) {
            if (armed) MR.strings.tsuzuki_pull_let_go else MR.strings.tsuzuki_pull_down
        } else {
            if (armed) MR.strings.tsuzuki_pull_let_go_refresh else MR.strings.tsuzuki_pull_down_refresh
        },
    )
    PullKind.Waiting -> stringResource(MR.strings.tsuzuki_checking_for_new_chapters)
    PullKind.Checking ->
        if (total > 0) stringResource(MR.strings.tsuzuki_pull_checking, done, total) else stringResource(MR.strings.tsuzuki_checking_for_new_chapters)
    PullKind.Updating -> stringResource(MR.strings.updating_library)
    PullKind.Syncing -> stringResource(MR.strings.syncing_library)
    PullKind.Found ->
        if (finds.isEmpty()) {
            pluralStringResource(MR.plurals.tsuzuki_pull_missed, missed, missed)
        } else {
            pluralStringResource(MR.plurals.notification_chapters_generic, chapters, chapters)
        }
    PullKind.Nothing -> stringResource(MR.strings.tsuzuki_pull_nothing)
    PullKind.Updated -> stringResource(MR.strings.tsuzuki_status_updated)
    PullKind.Synced -> stringResource(MR.strings.tsuzuki_status_synced)
    PullKind.Broken -> stringResource(MR.strings.tsuzuki_status_update_failed)
    PullKind.SyncBroken -> stringResource(MR.strings.tsuzuki_status_sync_failed)
    PullKind.Loading -> words?.loading.orEmpty()
    PullKind.LoadBroken -> words?.failed.orEmpty()
}

/** The second, smaller line. */
@Composable
internal fun PullNote.under(): String? = when {
    kind == PullKind.SyncBroken || kind == PullKind.LoadBroken -> reason
    // A run that broke off says why in plain words, whatever its exception said.
    kind == PullKind.Broken -> listOfNotNull(fault?.words() ?: stringResource(MR.strings.tsuzuki_update_stopped), missedBecause()).joinToString("\n")
    kind == PullKind.Found && finds.isNotEmpty() && missed > 0 -> missedBecause() ?: pluralStringResource(MR.plurals.tsuzuki_pull_missed, missed, missed)
    leftOut > 0 -> pluralStringResource(MR.plurals.tsuzuki_pull_left_out, leftOut, leftOut)
    else -> null
}

/** [reason] in plain words, naming the [source] when it was a single one. */
@Composable
internal fun MissReason.words(source: String? = null): String = when (this) {
    MissReason.Offline -> stringResource(MR.strings.exception_offline)
    MissReason.NoChapters -> stringResource(MR.strings.no_chapters_error)
    MissReason.NotAnswering -> source?.let { stringResource(MR.strings.tsuzuki_miss_silent, it) } ?: stringResource(MR.strings.tsuzuki_miss_silent_all)
    MissReason.Refused -> source?.let { stringResource(MR.strings.tsuzuki_miss_refused, it) } ?: stringResource(MR.strings.tsuzuki_miss_refused_all)
    MissReason.NotInstalled -> source?.let { stringResource(MR.strings.tsuzuki_miss_gone, it) } ?: stringResource(MR.strings.tsuzuki_miss_gone_all)
    MissReason.Unreadable -> source?.let { stringResource(MR.strings.tsuzuki_miss_unread, it) } ?: stringResource(MR.strings.tsuzuki_miss_unread_all)
}

/** After a run that found chapters too, the reason stands with the number it belongs to, or it would read as said of the whole run. */
@Composable
private fun PullNote.missedBecause(): String? {
    if (finds.isEmpty() || missed == 0) return null
    val (reason, source) = missCause(misses) ?: return null
    return stringResource(MR.strings.tsuzuki_pull_missed_because, pluralStringResource(MR.plurals.tsuzuki_pull_missed, missed, missed), reason.words(source))
}

/** Beside the covers of what could not be checked, when there are no others. */
@Composable
internal fun PullNote.cause(): String? {
    if (kind.running || finds.isNotEmpty()) return null
    val (reason, source) = missCause(misses) ?: return null
    return reason.words(source)
}

/** What lies behind the page: one line, and under it the covers. */
@Composable
internal fun PullGap(state: PullPanelState, onOpen: (Long) -> Unit) {
    val density = LocalDensity.current
    val note = state.note
    val cause = note.cause()
    // Those that were there when the gap opened don't fall in again. A run that begins before the reader's eyes drops every cover,
    // the first one too: it brings the row with it, so what is known has to be older than the row.
    val known = remember { note.finds.mapTo(HashSet()) { it.cover.mangaId } }
    LaunchedEffect(note.kind) { if (note.kind == PullKind.Pull || note.kind == PullKind.Waiting) known.clear() }
    BoxWithConstraints(Modifier.fillMaxWidth().graphicsLayer { alpha = ((state.y - 14f) / 30f).coerceIn(0f, 1f) }) {
        // Beside the covers when they leave room for a few words, else under the headline: a full row scrolls to both edges.
        val left = maxWidth - (CoverWide + CoverGap) * (note.finds.size + note.greyed.size) - Edge * 3
        val beside = note.earlier == null && left >= 130.dp * density.fontScale
        val width = maxWidth
        val label = note.earlier?.let { earlierLabel(it.finishedAt) }
        SideEffect { state.labelRoom = label?.height?.value ?: 0f }
        Column(Modifier.padding(top = GapTop)) {
            PullLine(
                state, note, listOfNotNull(note.under(), cause.takeUnless { beside }).joinToString("\n").ifEmpty { null },
                Modifier.onSizeChanged {
                    state.lineRoom = it.height / density.density + GapTop.value + LineFoot.value
                    state.coverRoom = GapTop.value + it.height / density.density + CoverTop.value + CoverHigh.value + Edge.value
                },
            )
            if (note.covers) PullCovers(state, note, known, width, cause.takeIf { beside }, label, onOpen)
        }
    }
}

@Composable
private fun PullLine(state: PullPanelState, note: PullNote, under: String?, modifier: Modifier) {
    val colors = TsuzukiTheme.colors
    val missedOnly = note.kind == PullKind.Found && note.finds.isEmpty()
    Row(modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = Edge), verticalAlignment = Alignment.CenterVertically) {
        // Without a sign of its own the words begin where the covers do.
        if (!note.failure || note.finds.isNotEmpty()) PullLead(state, note, Modifier.padding(end = 12.dp))
        // Two lines need more air to the covers than one, which stands in the middle of its row.
        Column(Modifier.weight(1f).padding(vertical = if (under == null) 0.dp else 5.dp)) {
            TsuzukiText(
                note.headline(state.armed), Modifier.semantics { heading() },
                TsuzukiTheme.typography.headline.copy(fontSize = PullText, fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum"),
                colors.text, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            under?.let { TsuzukiText(it, style = TsuzukiTheme.typography.footnote, color = colors.secondary, maxLines = 4, overflow = TextOverflow.Ellipsis) }
        }
        when {
            note.kind.running -> if (note.cancel)
                PlainIconButton(stringResource(MR.strings.action_cancel), state::cancel, Modifier.padding(end = 4.dp)) { Icon(TsuzukiIcons.X, null, Modifier.size(22.dp), tint = colors.text) }
            note.retry ->
                PlainIconButton(stringResource(MR.strings.action_retry), state::retry, Modifier.padding(end = 12.dp)) {
                    Box(Modifier.size(40.dp).background(colors.accent, CircleShape), Alignment.Center) { Icon(TsuzukiIcons.RefreshCw, null, Modifier.size(22.dp), tint = colors.onAccent) }
                }
        }
        if (missedOnly && !note.retry) Box(Modifier.width(Edge))
    }
}

private val PullText = 17.sp

/** The arrow that turns over, becomes the ring and ends as a tick. */
@Composable
private fun PullLead(state: PullPanelState, note: PullNote, modifier: Modifier) {
    val colors = TsuzukiTheme.colors
    val reduced = TsuzukiTheme.motion.reduced
    val pulling = note.kind == PullKind.Pull
    val turned by animateFloatAsState(if (state.armed || !pulling) 180f else 0f, if (reduced) snap() else spring(1f, 420f, 0.5f), label = "arrow")
    // Begins as a ring when the gap opens on work that already runs.
    val ring = remember { Animatable(if (pulling) 0f else 1f) }
    LaunchedEffect(pulling) { ring.animateTo(if (pulling) 0f else 1f, if (reduced || pulling) snap() else tween(290, easing = LinearEasing)) }
    val done = !pulling && !note.kind.running
    val tick = remember { Animatable(if (done) 1f else 0f) }
    LaunchedEffect(done) { tick.animateTo(if (done) 1f else 0f, if (!done) snap() else if (reduced) tween(120) else spring(0.6f, 700f, 0.005f)) }
    val share by animateFloatAsState(if (note.total > 0) note.done / note.total.toFloat() else UnknownShare, if (reduced) snap() else spring(1f, 120f, 0.001f), label = "share")
    Box(modifier.size(32.dp).clearAndSetSemantics {}, Alignment.Center) {
        if (ring.value < 1f && !done) {
            Icon(
                TsuzukiIcons.ArrowDown, null,
                Modifier.size(24.dp).graphicsLayer {
                    val gone = ring.value
                    alpha = 1f - gone
                    rotationZ = turned + if (reduced) 0f else gone * 180f
                    val small = if (reduced) 1f else 1f - 0.6f * gone
                    scaleX = small
                    scaleY = small
                },
                tint = if (state.armed || !pulling) colors.accent else colors.text,
            )
        }
        if (done) {
            Icon(
                TsuzukiIcons.Check, null,
                Modifier.size(24.dp).graphicsLayer {
                    alpha = tick.value.coerceIn(0f, 1f)
                    val big = if (reduced) 1f else lerp(0.5f, 1f, tick.value)
                    scaleX = big
                    scaleY = big
                },
                tint = colors.accent,
            )
        } else if (!pulling) {
            val turning = rememberTurning(reduced)
            val ink = colors.accent
            val path = remember { Path() }
            Canvas(
                Modifier.size(32.dp).graphicsLayer {
                    alpha = ring.value
                    val big = if (reduced) 1f else 0.5f + 0.5f * ring.value
                    scaleX = big
                    scaleY = big
                    rotationZ = turning() * 360f
                },
            ) { wavyRing(path, share.coerceIn(0.06f, 0.97f), ink) }
        }
    }
}

/** Of a ring that only turns, because nobody knows how far it is. */
private const val UnknownShare = 0.35f

/** The way so far as a wave, the rest as a plain faint arc. */
private fun DrawScope.wavyRing(path: Path, share: Float, ink: Color) {
    val radius = 10.dp.toPx()
    val stroke = Stroke(3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
    val full = 2f * PI.toFloat()
    val gap = 0.35f
    val from = full * share + gap
    if (full - gap > from) {
        drawArc(
            ink, Math.toDegrees(from.toDouble()).toFloat() - 90f, Math.toDegrees((full - gap - from).toDouble()).toFloat(), false,
            Offset(center.x - radius, center.y - radius), Size(radius * 2, radius * 2), alpha = 0.28f, style = stroke,
        )
    }
    path.rewind()
    for (step in 0..80) {
        val angle = full * share * step / 80f
        val out = radius * (1f + sin(angle * 9f) * 0.09f)
        val x = center.x + out * sin(angle)
        val y = center.y - out * cos(angle)
        if (step == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    drawPath(path, ink, style = stroke)
}

@Composable
private fun PullCovers(
    state: PullPanelState,
    note: PullNote,
    /** The finds that have had their fall. */
    known: MutableSet<Long>,
    width: Dp,
    cause: String?,
    /** Over the covers of the update before this one. */
    label: EarlierLabel?,
    onOpen: (Long) -> Unit,
) {
    val row = rememberLazyListState()
    val reduced = TsuzukiTheme.motion.reduced
    // The newest find stands first.
    val finds = remember(note.finds) { note.finds.asReversed() }
    val shown = remember { intArrayOf(finds.size) }
    SideEffect {
        // A list holds on to the cover that was first, which would leave the new one outside. Once scrolled by hand, it stays there.
        val byHand = row.canScrollBackward || row.isScrollInProgress && row.canScrollForward
        if (note.kind.running && finds.size > shown[0] && !byHand) row.requestScrollToItem(0)
        shown[0] = finds.size
    }
    // The covers that are there move along to make room.
    val along = if (reduced) null else spring(stiffness = Spring.StiffnessMediumLow, visibilityThreshold = IntOffset.VisibilityThreshold)
    val greyed = if (note.kind.running) emptyList() else note.greyed
    val old = remember(note.earlier) { note.earlier?.finds.orEmpty().asReversed() }
    // So many of the old covers stand under the label that it has a place of its own over them.
    val under = label?.let { ceil((it.width + CoverGap) / (CoverWide + CoverGap)).toInt().coerceIn(1, old.size.coerceAtLeast(1)) } ?: 0
    val beyond = label?.let { (it.width - (CoverWide + CoverGap) * under + CoverGap).coerceAtLeast(0.dp) } ?: 0.dp
        Row(Modifier.fillMaxWidth().padding(top = CoverTop).height(CoverHigh + (label?.height ?: 0.dp)), verticalAlignment = Alignment.Bottom) {
            // More covers than fit: the row goes by whole ones, and stops on them.
            val end = if (cause == null) wholeEnd(note.finds.size + greyed.size + old.size, width, beyond) else 0.dp
            val density = LocalDensity.current
            val snaps = remember(row, density) { WholeCovers(row, density) }
            // The item that holds several covers.
            snaps.wide = if (under > 0) finds.size + greyed.size to under else null
            LazyRow(
                if (cause == null) Modifier.weight(1f, fill = false) else Modifier, row,
                contentPadding = PaddingValues(start = Edge, end = end),
                horizontalArrangement = Arrangement.spacedBy(CoverGap),
                verticalAlignment = Alignment.Bottom,
                flingBehavior = if (cause == null) rememberSnapFlingBehavior(snaps) else ScrollableDefaults.flingBehavior(),
            ) {
            items(finds, { "find-${it.cover.mangaId}" }) { find ->
                // Counted from the first find, so that a cover keeps its swing when another comes before it.
                val index = note.finds.indexOf(find)
                val room = remember { { state.roomForDrop() } }
                val place = Modifier.animateItem(fadeInSpec = null, placementSpec = along, fadeOutSpec = null)
                GapCover(find.cover, find.spoken(), { onOpen(find.cover.mangaId) }, place.drop(known.add(find.cover.mangaId), index % 2 == 0, reduced, room))
            }
            items(greyed, { "miss-${it.cover.mangaId}" }) { miss -> GapCover(miss.cover, miss.title, { onOpen(miss.cover.mangaId) }, Modifier.greyed()) }
            // They were there before: none of them falls in.
            if (label != null && old.isNotEmpty()) {
                item("earlier") {
                    EarlierCovers(label, old.take(under), (CoverWide + CoverGap) * under - CoverGap + beyond, reduced, onOpen, Modifier.animateItem(null, along, null))
                }
                items(old.drop(under), { "old-${it.cover.mangaId}" }) { find ->
                    GapCover(find.cover, find.spoken(), { onOpen(find.cover.mangaId) }, Modifier.animateItem(null, along, null))
                }
            }
        }
        if (cause != null) {
            // The covers take their width first, so the words get what is left of the row.
            TsuzukiText(
                cause, Modifier.padding(horizontal = Edge).weight(1f).align(Alignment.CenterVertically),
                TsuzukiTheme.typography.footnote.copy(fontSize = CauseText, lineHeight = CauseLine), TsuzukiTheme.colors.secondary,
                maxLines = 3, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun UpdateFind.spoken() = "$title, ${pluralStringResource(MR.plurals.notification_chapters_generic, chapters, chapters)}"

/** [width] and [height] are the room it takes, with the air to the covers under it. */
private class EarlierLabel(val text: String, val style: TextStyle, val width: Dp, val height: Dp)

@Composable
private fun earlierLabel(finishedAt: Long): EarlierLabel {
    val context = LocalContext.current
    val text = stringResource(MR.strings.tsuzuki_pull_found_at, remember(finishedAt, context) { DateFormat.getTimeFormat(context).format(Date(finishedAt)) })
    val style = TsuzukiTheme.typography.footnote.forWords(text)
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    return remember(text, style, density) {
        val size = measurer.measure(text, style, maxLines = 1).size
        with(density) { EarlierLabel(text, style, size.width.toDp() + 1.dp, size.height.toDp() + LabelFoot) }
    }
}

private val LabelFoot = 4.dp

/** The first covers of the update before this one, with its label over them: they move as one, and a screen reader hears the label first. */
@Composable
private fun EarlierCovers(label: EarlierLabel, covers: List<UpdateFind>, width: Dp, reduced: Boolean, onOpen: (Long) -> Unit, modifier: Modifier) {
    val slot = with(LocalDensity.current) { (CoverWide + CoverGap).toPx() }
    val fresh = remember { booleanArrayOf(true) }
    SideEffect { fresh[0] = false }
    Column(modifier.width(width).semantics { isTraversalGroup = true }) {
        TsuzukiText(label.text, Modifier.height(label.height), label.style, TsuzukiTheme.colors.secondary, maxLines = 1, overflow = TextOverflow.Visible)
        Box(Modifier.fillMaxWidth().height(CoverHigh)) {
            covers.forEachIndexed { index, find ->
                key(find.cover.mangaId) {
                    // When one before it turns up as new, this one moves up as the whole group moves back: together it stands still.
                    val place = remember { Animatable(if (fresh[0]) index.toFloat() else index + 1f) }
                    LaunchedEffect(index) { place.animateTo(index.toFloat(), if (reduced) snap() else spring(stiffness = Spring.StiffnessMediumLow, visibilityThreshold = 0.5f / slot)) }
                    GapCover(find.cover, find.spoken(), { onOpen(find.cover.mangaId) }, Modifier.offset { IntOffset((place.value * slot).roundToInt(), 0) })
                }
            }
        }
    }
}

private val CauseText = 14.sp
private val CauseLine = 19.sp

@Composable
private fun GapCover(cover: MangaCover, spoken: String, open: () -> Unit, modifier: Modifier) {
    FeedCover(
        cover, 8.dp,
        modifier.size(CoverWide, CoverHigh).clickable(onClick = open).clearAndSetSemantics {
            contentDescription = spoken
            role = Role.Button
            onClick { open(); true }
        },
    )
}

/** How far a cover starts above its place, as a share of its height. */
private const val DropShare = 0.643f

/** How far a falling cover is turned at its start, in radians. */
private val Swing = (11.0 * PI / 180.0).toFloat()

/** Once scrolled, the first cover in sight stands so near the edge that the one before it is gone. */
private val ScrolledEdge = CoverGap

/** The row stops with a cover at its beginning: the first at the page's edge, every other at [ScrolledEdge]. */
private class WholeCovers(private val row: LazyListState, density: Density) : SnapLayoutInfoProvider {
    private val slot = with(density) { CoverWide.roundToPx() + CoverGap.roundToPx() }
    private val further = with(density) { (Edge - ScrolledEdge).roundToPx() }

    /** From this speed on it goes to the next cover in the direction of the finger. */
    private val flick = with(density) { 400.dp.toPx() }

    /** Which item holds several covers, and how many. */
    var wide: Pair<Int, Int>? = null

    private fun scrolled(): Int {
        val first = row.firstVisibleItemIndex
        val more = wide?.takeIf { first > it.first }?.let { it.second - 1 } ?: 0
        return (first + more) * slot + row.firstVisibleItemScrollOffset
    }

    override fun calculateApproachOffset(velocity: Float, decayOffset: Float): Float =
        (abs(decayOffset) - slot).coerceAtLeast(0f) * sign(decayOffset)

    override fun calculateSnapOffset(velocity: Float): Float {
        val at = scrolled()
        val before = if (at < slot + further) 0 else (at - further) / slot * slot + further
        val after = if (at == before) at else if (before == 0) slot + further else before + slot
        val stop = when {
            abs(velocity) < flick -> if (at - before <= after - at) before else after
            velocity > 0 -> after
            else -> before
        }
        return (stop - at).toFloat()
    }
}

/**
 * The padding after the last cover with which a row of [slots] covers that is wider than [width] ends on whole ones.
 * A label can reach [beyond] the last of them.
 */
internal fun wholeEnd(slots: Int, width: Dp, beyond: Dp = 0.dp): Dp {
    val slot = CoverWide + CoverGap
    val way = Edge + slot * slots - CoverGap + beyond + Edge - width
    if (way <= 0.dp) return Edge
    val further = Edge - ScrolledEdge
    // All of them are in sight, a little nearer to the end.
    if (way <= further) return Edge - way
    val hidden = ceil((way - further) / slot).coerceAtLeast(1f)
    return Edge + slot * hidden + further - way
}

/** True once the page is open far enough that a falling cover is whole on screen from its first frame. */
private fun PullPanelState.roomForDrop(): Boolean {
    // Where the row begins, and how far the swung cover's foot reaches below it at the start of its fall.
    val row = coverRoom + labelRoom - CoverHigh.value - Edge.value
    val foot = CoverHigh.value * (0.5f - DropShare) + (CoverHigh.value * cos(Swing) + CoverWide.value * sin(Swing)) / 2f
    return y >= row + foot
}

/**
 * A cover that is [fresh] falls in with a swing, or fades in where motion is reduced. The first find opens the gap, and waits
 * for [room]: nothing of it is shown over the line above, only from the frame its swung top corner is level with the row.
 */
@Composable
private fun Modifier.drop(fresh: Boolean, right: Boolean, reduced: Boolean, room: () -> Boolean): Modifier {
    val falls = remember { fresh }
    if (!falls) return this
    val time = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        snapshotFlow { room() }.first { it }
        time.animateTo(1f, tween(if (reduced) 200 else 510, easing = LinearEasing))
    }
    return graphicsLayer {
        val t = time.value
        if (reduced) {
            alpha = t
            return@graphicsLayer
        }
        val left = if (t >= 1f) 0f else exp(-6f * t) * cos(9f * t)
        val fall = -CoverHigh.toPx() * DropShare * left
        val tilt = (if (right) -11f else 11f) * left
        translationY = fall
        rotationZ = tilt
        // Its top corner, swung round: below the line's foot, which is [CoverTop] above the row, it is whole on screen.
        val corner = (CoverHigh.toPx() * cos(tilt * Swing / 11f) + CoverWide.toPx() * sin(abs(tilt) * Swing / 11f) - CoverHigh.toPx()) / 2f
        val clear = ((fall - corner + CoverTop.toPx()) / (CoverTop.toPx() * 0.625f)).coerceIn(0f, 1f)
        alpha = (t * 4f).coerceAtMost(1f) * clear
    }
}

/** Without its colours and darker: this one could not be checked. */
private fun Modifier.greyed(): Modifier = drawWithContent {
    val paint = Paint().apply {
        colorFilter = ColorFilter.colorMatrix(
            ColorMatrix().apply {
                setToSaturation(0f)
                for (row in 0..2) for (column in 0..2) this[row, column] *= 0.6f
            },
        )
    }
    drawIntoCanvas {
        it.saveLayer(Rect(Offset.Zero, size), paint)
        drawContent()
        it.restore()
    }
}
