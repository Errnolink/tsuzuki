package dev.errnolink.tsuzuki.ui.browse

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.designsystem.M3Motion
import dev.errnolink.tsuzuki.designsystem.TsuzukiSpacing
import dev.errnolink.tsuzuki.designsystem.TsuzukiText
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.designsystem.withoutMiddleDots
import dev.errnolink.tsuzuki.ui.shell.shellBottomPadding
import kotlinx.coroutines.launch
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

/** Lines of a story that was tapped open. */
internal const val OpenStoryLines = 6

/**
 * The story of the front cover. A tap opens it to [OpenStoryLines] where it stands and another closes it; one
 * that is longer still ends in "more", which goes to the title. Where [closedLines] is as much from the
 * start, it is always open. The parent animates and clips the height.
 */
@Composable
internal fun BrowseSynopsis(
    story: String,
    style: TextStyle,
    width: Dp,
    closedLines: Int,
    open: Boolean,
    onOpenChange: (Boolean) -> Unit,
    onMore: () -> Unit,
    modifier: Modifier = Modifier,
    /** Does not open where it stands: what is not told in [closedLines] is behind "more". */
    endsInMore: Boolean = false,
) {
    val colors = TsuzukiTheme.colors
    val text = remember(story) { withoutMiddleDots(story) }
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val room = with(density) { Constraints.fixedWidth(width.roundToPx()) }
    val whole = remember(text, style, room, density) { measurer.measure(text, style, constraints = room) }
    val openLines = if (endsInMore) closedLines else maxOf(OpenStoryLines, closedLines)
    val opens = whole.lineCount > closedLines && closedLines < openLines
    val more = stringResource(MR.strings.label_more).lowercase()
    val ending = remember(whole, openLines, more, colors.accent) {
        if (whole.lineCount > openLines) storyWithMore(measurer, whole, text, style, room, openLines, more, colors.accent) else null
    }

    // While the room closes, the open words stay in it; the short ones come back when it has closed.
    val reduced = TsuzukiTheme.motion.reduced
    var lingers by remember(text) { mutableStateOf(false) }
    LaunchedEffect(text, open, reduced) {
        if (open) {
            lingers = !reduced
        } else if (lingers) {
            // As long as the room takes, on the same clock.
            animate(0f, 1f, animationSpec = tween(M3Motion.Medium2)) { _, _ -> }
            lingers = false
        }
    }
    val stands = open || !opens
    val view = remember { BringIntoViewRequester() }
    val scope = rememberCoroutineScope()
    val bar = shellBottomPadding()
    val closedHeight = whole.getLineBottom(minOf(closedLines, whole.lineCount) - 1).toInt()
    Box(
        modifier
            .bringIntoViewRequester(view)
            .fillMaxWidth()
            .then(
                if (stands) Modifier else Modifier.layout { measurable, constraints ->
                    val words = measurable.measure(constraints)
                    layout(words.width, minOf(words.height, closedHeight)) { words.place(0, 0) }
                },
            )
            .then(
                if (!opens) Modifier else Modifier.clickable(
                    interactionSource = null,
                    indication = null,
                    role = Role.Button,
                    onClickLabel = stringResource(if (open) MR.strings.tsuzuki_collapse else MR.strings.tsuzuki_expand),
                ) {
                    onOpenChange(!open)
                    // With large text the last lines would open behind the tab bar.
                    if (!open) scope.launch {
                        val height = ending?.height?.toFloat() ?: whole.getLineBottom(minOf(openLines, whole.lineCount) - 1)
                        view.bringIntoView(with(density) { Rect(0f, 0f, width.toPx(), height + bar.toPx()) })
                    }
                },
            ),
        contentAlignment = AbsoluteAlignment.TopLeft,
    ) {
        if (ending != null && (stands || lingers)) {
            TsuzukiText(ending.text, Modifier.fillMaxWidth(), style, colors.secondary)
            if (stands) {
                // A finger's room around a small word, kept inside the story.
                val side = TsuzukiSpacing.touchTarget
                val (x, y) = with(density) {
                    val across = (width - side).coerceAtLeast(0.dp)
                    val down = (ending.height.toDp() - side).coerceAtLeast(0.dp)
                    (ending.more.center.x.toDp() - side / 2).coerceIn(0.dp, across) to (ending.more.center.y.toDp() - side / 2).coerceIn(0.dp, down)
                }
                Box(
                    Modifier
                        .absoluteOffset(x, y)
                        .size(side)
                        .clickable(interactionSource = null, indication = null, role = Role.Button, onClickLabel = stringResource(MR.strings.tsuzuki_open_title_page), onClick = onMore)
                        .semantics { contentDescription = more },
                )
            }
        } else {
            TsuzukiText(
                text,
                Modifier.fillMaxWidth(),
                style = style,
                color = colors.secondary,
                maxLines = if (stands || lingers) openLines else closedLines,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

internal class StoryEnding(val text: AnnotatedString, val more: Rect, val height: Int)

/** As many whole words as leave room for "more" at the end of the last line. */
internal fun storyWithMore(
    measurer: TextMeasurer,
    whole: TextLayoutResult,
    story: String,
    style: TextStyle,
    room: Constraints,
    lines: Int,
    more: String,
    accent: Color,
): StoryEnding {
    var end = whole.getLineEnd(lines - 1, visibleEnd = true)
    while (true) {
        val words = story.substring(0, end).trimEnd { it.isWhitespace() || it in ",;:.!?…-–—" }
        val text = buildAnnotatedString {
            append(words)
            append("…\u00A0")
            withStyle(SpanStyle(color = accent, fontWeight = FontWeight.SemiBold)) { append(more) }
        }
        val laid = measurer.measure(text, style, constraints = room)
        if (laid.lineCount <= lines || end == 0) {
            val first = laid.getBoundingBox(text.length - more.length)
            val last = laid.getBoundingBox(text.length - 1)
            return StoryEnding(text, Rect(minOf(first.left, last.left), first.top, maxOf(first.right, last.right), last.bottom), laid.size.height)
        }
        end = shorter(story, end)
    }
}

/** The end of the word before [end], or one character less in a script without spaces. */
internal fun shorter(story: String, end: Int): Int {
    val space = story.substring(0, end).trimEnd().indexOfLast { it.isWhitespace() }
    if (space > 0 && end - space <= 24) return space
    val one = (end - 1).coerceAtLeast(0)
    return if (one > 0 && story[one].isLowSurrogate()) one - 1 else one
}
