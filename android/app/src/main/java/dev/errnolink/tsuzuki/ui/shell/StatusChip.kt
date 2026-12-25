package dev.errnolink.tsuzuki.ui.shell

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.IntrinsicMeasurable
import androidx.compose.ui.layout.IntrinsicMeasureScope
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import dev.errnolink.tsuzuki.designsystem.ChevronUp
import dev.errnolink.tsuzuki.designsystem.Download
import dev.errnolink.tsuzuki.designsystem.EyeOff
import dev.errnolink.tsuzuki.designsystem.PlainIconButton
import dev.errnolink.tsuzuki.designsystem.KasaneSprings
import dev.errnolink.tsuzuki.designsystem.Pause
import dev.errnolink.tsuzuki.designsystem.PillButton
import dev.errnolink.tsuzuki.designsystem.TsuzukiIcons
import dev.errnolink.tsuzuki.designsystem.TsuzukiText
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.designsystem.WavyProgress
import dev.errnolink.tsuzuki.designsystem.chase
import dev.errnolink.tsuzuki.designsystem.tonal
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Null where the kind keeps the ring that shows its progress. */
private fun StatusKind.icon(): ImageVector? = when (this) {
    StatusKind.Restoring, StatusKind.Indexing, StatusKind.Downloading -> null
    StatusKind.Paused -> TsuzukiIcons.Pause
    StatusKind.Incognito -> TsuzukiIcons.EyeOff
    StatusKind.DownloadedOnly -> TsuzukiIcons.Download
}

/** On the chip. */
@Composable
private fun StatusNote.short(): String = when (kind) {
    StatusKind.Restoring -> stringResource(MR.strings.tsuzuki_status_restoring)
    StatusKind.Downloading -> stringResource(MR.strings.tsuzuki_status_downloading_n, count)
    StatusKind.Incognito -> stringResource(MR.strings.tsuzuki_incognito)
    else -> long()
}

/** On the card. */
@Composable
private fun StatusNote.long(): String = stringResource(
    when (kind) {
        StatusKind.Restoring -> MR.strings.restoring_backup
        StatusKind.Downloading -> MR.strings.ext_downloading
        StatusKind.Indexing -> MR.strings.download_notifier_cache_renewal
        StatusKind.Paused -> MR.strings.tsuzuki_status_paused
        StatusKind.Incognito -> MR.strings.pref_incognito_mode
        StatusKind.DownloadedOnly -> MR.strings.label_downloaded_only
    },
)

/** The line under the title of the card. */
@Composable
private fun StatusNote.detail(): String? = when (kind) {
    StatusKind.Downloading, StatusKind.Paused -> pluralStringResource(MR.plurals.manga_num_chapters, count, count)
    else -> null
}

@Composable
private fun StatusKind.action(): String? = when (this) {
    StatusKind.Downloading, StatusKind.Paused -> stringResource(MR.strings.label_download_queue)
    StatusKind.Incognito, StatusKind.DownloadedOnly -> stringResource(MR.strings.tsuzuki_turn_off)
    else -> null
}

/** The first of the chip's [widths] that fits in what the page's title leaves, or -1 when only its icon does. */
internal fun statusChipFit(room: Int, title: Int, gap: Int, widths: List<Int>): Int = widths.indexOfFirst { title + gap + it <= room }

/**
 * The start of the top row: the page's title, and the status chip at the end of what is left. The chip
 * takes its icon's room from a long title and never more. A tap lets it grow, in place, into a card under
 * the row; [StatusLayerState.room] tells the pages how far down that takes them.
 */
@Composable
internal fun StatusSlot(
    modifier: Modifier,
    /** How much of the chip the page wants, 0 to 1; pages without one fade it out. */
    wanted: Float,
    /** The row inside its margins, in the window. */
    row: () -> Rect,
    /** What is free at the end of the row where something stands in its middle; null where the title and the chip share all of it. */
    atEnd: Dp? = null,
    title: @Composable () -> Unit,
) {
    val state = LocalStatusLayer.current?.takeIf { wanted > 0.01f }
    val note = state?.note
    var held by remember { mutableStateOf<StatusNote?>(null) }
    if (note != null && held != note) held = note
    val presence = remember { Animatable(if (note != null) 1f else 0f) }
    val here = rememberUpdatedState(note != null)
    val reduced = TsuzukiTheme.motion.reduced
    LaunchedEffect(reduced) {
        presence.chase({ if (reduced) tween(120) else KasaneSprings.drop(it > 0f, false, 0.005f) }) { if (here.value) 1f else 0f }
    }
    if (state != null) DisposableEffect(state) { onDispose { state.open = false } }
    val fading by remember { derivedStateOf { presence.value > 0f } }
    val drawn = held?.takeIf { state != null && (note != null || fading) }
    val words = listOfNotNull(drawn?.short())
    val fit = remember { mutableIntStateOf(-1) }
    val measurer = rememberTextMeasurer()
    val style = TsuzukiTheme.typography.footnote.copy(fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum")
    val density = LocalDensity.current
    val wordWidths = remember(words, style, density) { words.map { measurer.measure(it, style, maxLines = 1).size.width } }
    Layout(
        modifier = modifier,
        content = {
            Box(contentAlignment = Alignment.CenterStart) { title() }
            if (drawn != null && state != null) StatusSurface(state, drawn, words, fit::intValue, style, { presence.value * wanted })
        },
    ) { measurables, constraints ->
        val room = constraints.maxWidth
        val icon = ChipHeight.roundToPx()
        val gap = ChipGap.roundToPx()
        val chip = measurables.getOrNull(1)
        val name = measurables[0].measure(constraints.copy(minWidth = 0, minHeight = 0, maxWidth = if (chip == null || atEnd != null) room else (room - icon - gap).coerceAtLeast(0)))
        val height = maxOf(name.height, constraints.minHeight, if (chip == null) 0 else icon)
        if (chip == null || state == null) return@Layout layout(room, height) { name.placeRelative(0, (height - name.height) / 2) }
        val widths = wordWidths.map { icon + it + ChipEnd.roundToPx() }
        val fits = if (atEnd == null) statusChipFit(room, name.width, gap, widths) else statusChipFit(atEnd.roundToPx(), 0, 0, widths)
        if (fit.intValue != fits) fit.intValue = fits
        val chipWidth = widths.getOrElse(fits) { icon }
        val line = row()
        val cardWidth = minOf(line.width.roundToInt(), CardWidth.roundToPx())
        val cardHeight = chip.maxIntrinsicHeight(cardWidth)
        val cardRoom = cardHeight.toDp() + CardGap * 2
        if (cardHeight > 0 && state.cardRoom != cardRoom) state.cardRoom = cardRoom
        val out = state.growth.value.coerceIn(0f, 1f)
        // Down first and then wide, so it goes under the title and the buttons and not across them.
        val wide = out * sqrt(out)
        val down = 1f - (1f - out) * (1f - out) * (1f - out)
        val surface = chip.measure(Constraints.fixed(lerp(chipWidth, cardWidth, wide), lerp(icon, cardHeight, out)))
        layout(room, height) {
            name.placeRelative(0, (height - name.height) / 2)
            val corner = coordinates?.positionInWindow()
            val left = if (corner == null || line.isEmpty) 0f else line.right - cardWidth - corner.x
            val top = if (corner == null || line.isEmpty) 0f else line.bottom - corner.y + CardGap.toPx()
            // Mirrored rows keep the chip beside the buttons as well.
            val rest = if (layoutDirection == LayoutDirection.Ltr) room - chipWidth else 0
            surface.place(lerp(rest.toFloat(), left, wide).roundToInt(), lerp((height - icon) / 2f, top, down).roundToInt())
        }
    }
}

/** Chip and card are one surface: it grows from the one into the other. */
@Composable
private fun StatusSurface(state: StatusLayerState, note: StatusNote, words: List<String>, fit: () -> Int, style: TextStyle, presence: () -> Float) {
    val colors = TsuzukiTheme.colors
    val reduced = TsuzukiTheme.motion.reduced
    val ink = colors.accent
    val title = note.long()
    val spoken = listOfNotNull(title, note.detail()).joinToString(", ")
    val open = state.open
    val expand = stringResource(MR.strings.tsuzuki_expand)
    val interaction = remember { MutableInteractionSource() }
    val out by remember(state) { derivedStateOf { state.growth.value > 0f } }
    Layout(
        modifier = Modifier
            .graphicsLayer {
                val here = presence().coerceIn(0f, 1f)
                alpha = here
                val grow = if (reduced) 1f else lerp(0.8f, 1f, here)
                scaleX = grow
                scaleY = grow
                transformOrigin = TransformOrigin.Center
                clip = true
                shape = RoundedCornerShape(lerp((ChipHeight / 2).toPx(), CardCorner.toPx(), state.growth.value.coerceIn(0f, 1f)))
            }
            .background(colors.tonal)
            .then(
                if (open) Modifier else Modifier
                    .clickable(interaction, null) { state.open = true }
                    .clearAndSetSemantics {
                        contentDescription = spoken
                        role = Role.Button
                        // Results speak up by themselves; progress does not talk all the way through.
                        if (!note.kind.running) liveRegion = LiveRegionMode.Polite
                        onClick(expand) { state.open = true; true }
                    },
            ),
        content = {
            Box(Modifier.size(20.dp).clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
                val icon = note.kind.icon()
                val track = colors.text.copy(alpha = 0.16f)
                when {
                    icon != null -> Icon(icon, null, Modifier.size(20.dp), tint = ink)
                    note.progress == null -> CircularProgressIndicator(Modifier.size(18.dp), ink, 2.5.dp, track)
                    else -> CircularProgressIndicator({ note.progress }, Modifier.size(18.dp), ink, 2.5.dp, track)
                }
            }
            Box {
                words.forEachIndexed { index, text ->
                    BasicText(
                        text,
                        Modifier.graphicsLayer { alpha = if (index == fit()) 1f - (state.growth.value / 0.35f).coerceIn(0f, 1f) else 0f }.clearAndSetSemantics {},
                        style.copy(color = colors.text),
                        softWrap = false,
                        maxLines = 1,
                    )
                }
            }
            if (open || out) {
                Box(Modifier.graphicsLayer { alpha = ((state.growth.value - 0.3f) / 0.6f).coerceIn(0f, 1f) }) { StatusCardBody(state, note, title, live = open) }
            }
        },
        measurePolicy = remember(state) { SurfacePolicy(state) },
    )
}

private class SurfacePolicy(private val state: StatusLayerState) : MeasurePolicy {
    override fun MeasureScope.measure(measurables: List<Measurable>, constraints: Constraints): MeasureResult {
        val out = state.growth.value.coerceIn(0f, 1f)
        val icon = measurables[0].measure(Constraints())
        val chip = ChipHeight.roundToPx()
        val words = measurables[1].measure(Constraints())
        val body = measurables.getOrNull(2)?.measure(Constraints(minWidth = cardWidth, maxWidth = cardWidth))
        return layout(constraints.maxWidth, constraints.maxHeight) {
            body?.place(0, 0)
            val start = (chip - icon.width) / 2
            icon.placeRelative(lerp(start, CardSide.roundToPx(), out), lerp(start, CardTop.roundToPx(), out))
            words.placeRelative(chip, (minOf(constraints.maxHeight, chip) - words.height) / 2)
        }
    }

    /** From the last question for the height of the card. */
    private var cardWidth = 0

    override fun IntrinsicMeasureScope.maxIntrinsicHeight(measurables: List<IntrinsicMeasurable>, width: Int): Int {
        cardWidth = width
        return measurables.getOrNull(2)?.maxIntrinsicHeight(width) ?: 0
    }
}

@Composable
private fun StatusCardBody(state: StatusLayerState, note: StatusNote, title: String, live: Boolean) {
    val colors = TsuzukiTheme.colors
    Column(
        Modifier.fillMaxWidth().then(if (live) Modifier else Modifier.clearAndSetSemantics {}).padding(start = CardSide, bottom = 14.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f).heightIn(min = 48.dp).padding(start = 32.dp, top = 14.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                TsuzukiText(title, Modifier.semantics { heading() }, TsuzukiTheme.typography.callout.copy(fontWeight = FontWeight.SemiBold), maxLines = 2, overflow = TextOverflow.Ellipsis)
                note.detail()?.let { TsuzukiText(it, style = TsuzukiTheme.typography.footnote, color = colors.secondary, maxLines = 3, overflow = TextOverflow.Ellipsis) }
            }
            PlainIconButton(stringResource(MR.strings.tsuzuki_collapse), state::collapse, enabled = live) { Icon(TsuzukiIcons.ChevronUp, null, Modifier.size(20.dp), tint = colors.text) }
        }
        if (note.kind == StatusKind.Restoring) {
            WavyProgress(note.progress, Modifier.fillMaxWidth().padding(top = 10.dp, end = CardSide), trackColor = colors.text.copy(alpha = 0.16f))
        }
        note.kind.action()?.let { label ->
            PillButton(label, { state.act(note.kind) }, Modifier.padding(top = 12.dp, start = 32.dp), enabled = live)
        }
    }
}

/** What a title that fills the row leaves to the chip: its icon and the gap before it. */
internal val StatusChipRoom = 48.dp

private val ChipHeight = 40.dp
private val ChipEnd = 14.dp
private val ChipGap = 8.dp
private val CardWidth = 420.dp
private val CardGap = 6.dp
private val CardCorner = 24.dp
private val CardSide = 16.dp
private val CardTop = 14.dp
