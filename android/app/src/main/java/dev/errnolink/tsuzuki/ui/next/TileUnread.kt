package dev.errnolink.tsuzuki.ui.next

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.designsystem.LocalContextMenuOpen
import dev.errnolink.tsuzuki.designsystem.LocalCoverShape
import dev.errnolink.tsuzuki.designsystem.Play
import dev.errnolink.tsuzuki.designsystem.TsuzukiIcon
import dev.errnolink.tsuzuki.designsystem.TsuzukiIcons
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.reader.readerOrigin
import dev.errnolink.tsuzuki.ui.library.BadgeNumberText
import dev.errnolink.tsuzuki.ui.library.LibraryTileBadges
import dev.errnolink.tsuzuki.ui.library.LibraryTileOverlays
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource

/** What a cover shows about its unread chapters, once the badge and play button settings have had their say. */
@Immutable
internal data class TileUnread(
    /** Null while the unread badge is off. */
    val count: Long?,
    /** False while the play button is off. */
    val play: Boolean,
    /** Both in one button; apart, the count is a tab in the top corner. */
    val joined: Boolean,
)

/** Null when the cover stays whole: nothing unread, or both settings off. */
internal fun tileUnread(overlays: LibraryTileOverlays, badges: LibraryTileBadges): TileUnread? {
    val count = overlays.unread.takeIf { badges.unread && it > 0 }
    val play = badges.continueButton && !overlays.read
    return if (count == null && !play) null else TileUnread(count, play, joined = !badges.separatePlay)
}

/** Four digits do not fit beside the play sign on a narrow cover. */
internal fun unreadLabel(count: Long): String = if (count > 999) "999+" else count.toString()

private val NotchGap = 6.dp
private val NotchFillet = 12.dp
private val PillHeight = 36.dp
private val PillSide = 12.dp
private val PillTightSide = 5.dp
private val PlaySize = 16.dp
private val PlayGap = 6.dp
private val TabGap = 3.dp
private val TabCorner = 12.dp

/**
 * Play and the unread count in one button, in a notch of the cover's bottom corner. Without [onResume]
 * it takes no touches, so they reach the cover: that is how it selects while covers are being selected.
 */
@Composable
internal fun JoinedUnreadButton(mark: TileUnread, onResume: (() -> Unit)?, modifier: Modifier = Modifier) {
    val colors = TsuzukiTheme.colors
    val press = remember { MutableInteractionSource() }
    val resume = onResume.takeIf { mark.play }
    val name = when {
        mark.count == null -> stringResource(MR.strings.tsuzuki_resume_next_chapter)
        resume == null -> pluralStringResource(MR.plurals.tsuzuki_num_unread, mark.count.toInt(), mark.count)
        else -> pluralStringResource(MR.plurals.tsuzuki_unread_resume, mark.count.toInt(), mark.count)
    }
    val touch = if (resume == null) {
        if (mark.count == null) Modifier else Modifier.semantics { contentDescription = name }
    } else {
        Modifier
            .readerOrigin()
            .semantics { contentDescription = name }
            .combinedClickable(
                interactionSource = press,
                indication = null,
                role = Role.Button,
                onLongClick = LocalContextMenuOpen.current,
                onClick = resume,
            )
    }
    Box(modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).then(touch), contentAlignment = Alignment.BottomEnd) {
        Box(
            Modifier
                .coverNotch(colors.background, corner = PillHeight / 2 + NotchGap / 2, fillet = NotchFillet)
                .padding(start = NotchGap, top = NotchGap),
        ) {
            UnreadPill(
                mark,
                Modifier
                    .indication(press, LocalIndication.current)
                    .clip(CircleShape)
                    .background(colors.accent)
                    .clearAndSetSemantics {},
            )
        }
    }
}

/**
 * The count keeps its room on a narrow cover: the sides tighten first, then the play sign goes, so the picture
 * beside the notch stays wide enough for its two rounded corners.
 */
@Composable
private fun UnreadPill(mark: TileUnread, modifier: Modifier) {
    val ink = TsuzukiTheme.colors.onAccent
    val style = TsuzukiTheme.typography.callout.copy(fontWeight = FontWeight.Bold)
    Layout(
        content = {
            if (mark.play) TsuzukiIcon(TsuzukiIcons.Play, null, Modifier.size(PlaySize), tint = ink)
            if (mark.count != null) BadgeNumberText(unreadLabel(mark.count), style, ink)
        },
        modifier = modifier,
    ) { measurables, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val play = if (mark.play) measurables.first().measure(loose) else null
        val count = if (mark.count != null) measurables.last().measure(loose) else null
        val room = constraints.maxWidth - (NotchFillet * 2).roundToPx()
        val tight = PillTightSide.roundToPx()
        val both = (play?.width ?: 0) + (count?.width ?: 0) + if (play != null && count != null) PlayGap.roundToPx() else 0
        val sign = play.takeIf { count == null || both + 2 * tight <= room }
        val content = if (sign == play) both else count?.width ?: 0
        val side = ((room - content) / 2).coerceIn(tight, PillSide.roundToPx())
        val height = maxOf(PillHeight.roundToPx(), (count?.height ?: 0) + 4.dp.roundToPx()).coerceAtMost(constraints.maxHeight)
        val width = if (count == null) height else maxOf(content + 2 * side, height).coerceAtMost(constraints.maxWidth)
        layout(width, height) {
            val start = (width - content) / 2
            sign?.placeRelative(start, (height - sign.height) / 2)
            count?.placeRelative(start + content - count.width, (height - count.height) / 2)
        }
    }
}

/** The count on its own, as a solid tab that fills the top corner of the cover. */
@Composable
internal fun UnreadCornerTab(count: Long, modifier: Modifier = Modifier) {
    val colors = TsuzukiTheme.colors
    val name = pluralStringResource(MR.plurals.tsuzuki_num_unread, count.toInt(), count)
    Box(
        modifier
            .clearAndSetSemantics { contentDescription = name }
            .coverNotch(colors.background, corner = TabCorner + TabGap, fillet = TabGap * 2, top = true)
            .padding(start = TabGap, bottom = TabGap)
            .background(colors.accent, RoundedCornerShape(topEnd = LocalCoverShape.current.radius, bottomStart = TabCorner))
            .sizeIn(minWidth = 32.dp)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        BadgeNumberText(unreadLabel(count), TsuzukiTheme.typography.subhead.copy(fontWeight = FontWeight.Bold), colors.onAccent)
    }
}

/**
 * Lays [ground], the page behind the covers, over the corner of a cover, so that corner reads as cut out.
 * The path is built once per size and drawn straight onto the page: no clip and no layer.
 */
private fun Modifier.coverNotch(ground: Color, corner: Dp, fillet: Dp, top: Boolean = false): Modifier = drawWithCache {
    // A little past the cover, or its smoothed edge would stay visible around the notch.
    val path = notchPath(size, corner.toPx(), fillet.toPx(), bleed = 1.dp.toPx())
    val across = if (layoutDirection == LayoutDirection.Rtl) -1f else 1f
    val down = if (top) -1f else 1f
    onDrawBehind { scale(across, down) { drawPath(path, ground) } }
}

/** The bottom right corner of a cover: round towards the picture, and flowing into its two edges. */
private fun notchPath(size: Size, corner: Float, fillet: Float, bleed: Float) = Path().apply {
    val (w, h) = size
    moveTo(w + bleed, -fillet)
    lineTo(w, -fillet)
    arcTo(Rect(w - 2 * fillet, -2 * fillet, w, 0f), 0f, 90f, false)
    arcTo(Rect(0f, 0f, 2 * corner, 2 * corner), 270f, -90f, false)
    arcTo(Rect(-2 * fillet, h - 2 * fillet, 0f, h), 0f, 90f, false)
    lineTo(-fillet, h + bleed)
    lineTo(w + bleed, h + bleed)
    close()
}
