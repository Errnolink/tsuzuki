package dev.errnolink.tsuzuki.ui.details

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.designsystem.Bookmark
import dev.errnolink.tsuzuki.designsystem.SelectionMark
import dev.errnolink.tsuzuki.designsystem.SwipeActionSpec
import dev.errnolink.tsuzuki.designsystem.TsuzukiCorners
import dev.errnolink.tsuzuki.designsystem.TsuzukiIcons
import dev.errnolink.tsuzuki.designsystem.TsuzukiText
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.designsystem.selectionFill
import eu.kanade.presentation.manga.components.ChapterDownloadAction
import eu.kanade.tachiyomi.data.download.model.Download
import me.saket.swipe.SwipeAction
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

internal fun getSwipeAction(
    action: LibraryPreferences.ChapterSwipeAction,
    read: Boolean,
    bookmark: Boolean,
    downloadState: Download.State,
    accent: Color,
    destructive: Color,
    strings: ChapterRowStrings,
    onSwipe: () -> Unit,
): SwipeActionSpec? {
    val visual = swipeActionVisual(action, read, bookmark, downloadState, accent, destructive, strings) ?: return null
    return SwipeActionSpec(
        icon = visual.icon,
        label = visual.label,
        background = visual.background,
        onClick = onSwipe,
        // The configured action is the full-swipe action and runs in place (mark read/bookmark
        // toggle; the download action resolves from the menu-equivalent swipe handler).
        full = true,
        keep = true,
    )
}

internal fun swipeAction(
    label: String,
    onSwipe: () -> Unit,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    background: Color,
    isUndo: Boolean = false,
): SwipeAction {
    return SwipeAction(
        icon = {
            Icon(
                modifier = Modifier
                    .padding(horizontal = 16.dp)
                    .size(IndicatorSize),
                imageVector = icon,
                tint = Color.White,
                contentDescription = label,
            )
        },
        background = background,
        onSwipe = onSwipe,
        isUndo = isUndo,
    )
}

/** Constant width of the leading dot/selection slot so chapter titles never shift in selection mode (`SEL-04`). */
internal val ChapterDotSlot = 18.dp

/** Read chapters step back, and still pass 4.5:1 on their surface. */
private const val ReadChapterInk = 0.86f

/** Rows of a page with this much width say everything on one line, the date at its end. */
internal val WideChapterRow = 600.dp

/** Set by a page whose chapter rows are at least [WideChapterRow] wide. */
internal val LocalWideChapterRows = compositionLocalOf { false }

/** "Ch. 105 · Low Water" on one line, the number a shade stronger than the name. */
internal fun numberedTitle(chapter: NumberedChapter, pattern: String): AnnotatedString = buildAnnotatedString {
    chapter.number?.let { number -> withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(pattern.format(number)) } }
    chapter.name?.let { name ->
        if (chapter.number != null) append("  ")
        append(name)
    }
}

/** The current chapter's soft accent wash over its grouped row. */
internal val CurrentChapterFill = 0.12f

/**
 * The Kasane grouped chapter row: title 17 sp medium on one line, meta 13 sp secondary
 * (scanlator · date · progress), a leading 8 dp accent dot for unread chapters and a 32 dp
 * quiet download circle. It lives inside the inset grouped container the list draws around it.
 */
@Composable
internal fun CurrentChapterRowContent(
    title: String,
    numbered: NumberedChapter?,
    date: String?,
    scanlator: String?,
    read: Boolean,
    bookmark: Boolean,
    selected: Boolean,
    selectionMode: Boolean,
    downloadIndicatorEnabled: Boolean,
    showDownload: Boolean,
    downloadStateProvider: () -> Download.State,
    downloadProgressProvider: () -> Int,
    onDownloadClick: ((ChapterDownloadAction) -> Unit)?,
    unavailable: Boolean,
    isCurrent: Boolean,
    nested: Boolean,
    otherGroups: Int,
    progress: ChapterRowProgress?,
    actions: (@Composable () -> Unit)?,
    chapterSwipeStartAction: LibraryPreferences.ChapterSwipeAction,
    chapterSwipeEndAction: LibraryPreferences.ChapterSwipeAction,
    onChapterSwipe: (LibraryPreferences.ChapterSwipeAction) -> Unit,
    onLongClick: () -> Unit,
    onClick: () -> Unit,
) {
    val colors = TsuzukiTheme.colors
    val strings = chapterRowStrings()
    val readingNowLabel = stringResource(MR.strings.tsuzuki_reading_now)
    // Two lines of large text fill the row's least height; they still keep off its edges and each other.
    val large = LocalDensity.current.fontScale > 1.15f
    val air = if (large) 10.dp else 5.dp
    val startPad = if (nested) TsuzukiTheme.spacing.row + 22.dp else TsuzukiTheme.spacing.row
    Column(
        Modifier.background(colors.grouped)
            .selectionFill(selected)
            .drawBehind { if (isCurrent) drawRect(colors.accent.copy(alpha = CurrentChapterFill)) }
            .semantics {
                this.selected = selected
                if (isCurrent) stateDescription = readingNowLabel
                customActions = listOfNotNull(
                    swipeActionLabel(chapterSwipeStartAction, read, bookmark, downloadStateProvider(), strings).takeIf { chapterSwipeStartAction != LibraryPreferences.ChapterSwipeAction.Disabled }
                        ?.let { label -> CustomAccessibilityAction(label) { onChapterSwipe(chapterSwipeStartAction); true } },
                    swipeActionLabel(chapterSwipeEndAction, read, bookmark, downloadStateProvider(), strings).takeIf { chapterSwipeEndAction != LibraryPreferences.ChapterSwipeAction.Disabled }
                        ?.let { label -> CustomAccessibilityAction(label) { onChapterSwipe(chapterSwipeEndAction); true } },
                )
            }
            .combinedClickable(
                role = Role.Button,
                onClickLabel = stringResource(MR.strings.tsuzuki_open_chapter),
                onClick = onClick,
                onLongClick = onLongClick,
            ),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = TsuzukiTheme.spacing.rowMin)
                .padding(
                    start = startPad,
                    end = 10.dp,
                    top = air,
                    bottom = air,
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (numbered == null) {
                Box(Modifier.size(ChapterDotSlot), contentAlignment = Alignment.Center) {
                    if (selectionMode) {
                        SelectionMark(selected = selected, Modifier.size(ChapterDotSlot))
                    } else if (!read) {
                        Box(Modifier.size(7.dp).background(colors.accent, TsuzukiCorners.pill))
                    }
                }
            }
            val oneLine = numbered != null && LocalWideChapterRows.current
            if (oneLine) {
                WideChapterLine(numbered!!, date, scanlator, read, unavailable, progress, otherGroups, strings, Modifier.weight(1f))
            } else Column(
                Modifier.weight(1f).alpha(when { unavailable -> 0.45f; else -> 1f }),
                verticalArrangement = Arrangement.spacedBy(if (large) 3.dp else 1.dp),
            ) {
                val meta = chapterRowMeta(scanlator, date, progress, unavailable, strings.unavailable)
                // The date leads: it is what tells two chapters apart once the line runs out of room.
                val under = if (numbered == null) {
                    meta
                } else {
                    listOfNotNull(
                        date,
                        if (unavailable) strings.unavailable else progress?.label,
                        numbered.volume,
                        scanlator?.takeIf { it.isNotBlank() },
                    ).joinToString(" · ")
                }
                TsuzukiText(
                    if (numbered == null) AnnotatedString(title) else numberedTitle(numbered, strings.chapterShortPattern),
                    style = if (numbered == null) {
                        TsuzukiTheme.typography.callout.copy(fontWeight = FontWeight.Medium)
                    } else {
                        TsuzukiTheme.typography.subhead
                    },
                    color = if (!read) colors.text else if (numbered == null) colors.secondary else colors.secondary.copy(alpha = ReadChapterInk),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (under.isNotEmpty() || otherGroups > 0) Row(verticalAlignment = Alignment.CenterVertically) {
                    TsuzukiText(
                        under,
                        Modifier.weight(1f, fill = false),
                        style = TsuzukiTheme.typography.footnote,
                        color = if (read && numbered != null) colors.secondary.copy(alpha = ReadChapterInk) else colors.secondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (otherGroups > 0) {
                        TsuzukiText(
                            " +$otherGroups",
                            style = TsuzukiTheme.typography.footnote,
                            color = colors.secondary,
                            maxLines = 1,
                        )
                    }
                }
            }
            if (bookmark) Icon(TsuzukiIcons.Bookmark, stringResource(MR.strings.tsuzuki_bookmarked), Modifier.size(16.dp), tint = colors.accent)
            actions?.invoke()
            // Without a slot in front, the mark takes the place of the download button, and no title moves.
            if (numbered != null && selectionMode) {
                Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) { SelectionMark(selected = selected, Modifier.size(22.dp)) }
            } else if (!showDownload) {
                Spacer(Modifier.size(32.dp))
            } else ChapterDownloadIndicator(
                enabled = downloadIndicatorEnabled && onDownloadClick != null,
                downloadStateProvider = downloadStateProvider,
                downloadProgressProvider = downloadProgressProvider,
                onClick = { onDownloadClick?.invoke(it) },
                quiet = true,
            )
        }
    }
}

/** The chapter at the start, and what the narrow row says under it at the end: who, how far, when. */
@Composable
private fun WideChapterLine(
    chapter: NumberedChapter,
    date: String?,
    scanlator: String?,
    read: Boolean,
    unavailable: Boolean,
    progress: ChapterRowProgress?,
    otherGroups: Int,
    strings: ChapterRowStrings,
    modifier: Modifier,
) {
    val colors = TsuzukiTheme.colors
    val quiet = if (read) colors.secondary.copy(alpha = ReadChapterInk) else colors.secondary
    Row(
        modifier.alpha(if (unavailable) 0.45f else 1f),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        TsuzukiText(
            numberedTitle(chapter, strings.chapterShortPattern),
            Modifier.weight(1f),
            style = TsuzukiTheme.typography.subhead,
            color = if (read) quiet else colors.text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        @Composable
        fun Fact(text: String, place: Modifier = Modifier) =
            TsuzukiText(text, place, style = TsuzukiTheme.typography.footnote.copy(textAlign = TextAlign.End), color = quiet, maxLines = 1, overflow = TextOverflow.Ellipsis)
        val groups = listOfNotNull(scanlator?.takeIf { it.isNotBlank() }, "+$otherGroups".takeIf { otherGroups > 0 }).joinToString(" ")
        if (groups.isNotEmpty()) Fact(groups, Modifier.widthIn(max = 240.dp))
        chapter.volume?.let { Fact(it) }
        (if (unavailable) strings.unavailable else progress?.label)?.let { Fact(it) }
        // Dates of one length or another end on one line; what stands before them keeps its place too.
        date?.let { Fact(it, Modifier.widthIn(min = 72.dp)) }
    }
}
