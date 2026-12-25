package dev.errnolink.tsuzuki.ui.downloads

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.designsystem.ContextMenuAction
import dev.errnolink.tsuzuki.designsystem.Ellipsis
import dev.errnolink.tsuzuki.designsystem.Equal
import dev.errnolink.tsuzuki.designsystem.GlassMenu
import dev.errnolink.tsuzuki.designsystem.KasaneSprings
import dev.errnolink.tsuzuki.designsystem.MaterialSymbols
import dev.errnolink.tsuzuki.designsystem.MenuSymbols
import dev.errnolink.tsuzuki.designsystem.Pause
import dev.errnolink.tsuzuki.designsystem.Play
import dev.errnolink.tsuzuki.designsystem.PullDownAction
import dev.errnolink.tsuzuki.designsystem.RefreshCw
import dev.errnolink.tsuzuki.designsystem.ToastAction
import dev.errnolink.tsuzuki.designsystem.ToastHandle
import dev.errnolink.tsuzuki.designsystem.ToastHostState
import dev.errnolink.tsuzuki.designsystem.TsuzukiIcons
import dev.errnolink.tsuzuki.designsystem.TsuzukiText
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.designsystem.X
import dev.errnolink.tsuzuki.designsystem.groupRowShape
import dev.errnolink.tsuzuki.ui.details.ChapterLabel
import dev.errnolink.tsuzuki.ui.settings.ConfirmSheet
import dev.errnolink.tsuzuki.ui.shell.ShellEmpty
import dev.errnolink.tsuzuki.ui.shell.ShellList
import dev.errnolink.tsuzuki.ui.shell.ShellToasts
import dev.errnolink.tsuzuki.ui.shell.ShellTopAction
import dev.errnolink.tsuzuki.ui.shell.statusToastPadding
import eu.kanade.presentation.browse.components.SourceIcon
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.ui.download.DownloadQueueScreenModel
import eu.kanade.tachiyomi.ui.download.SourceQueue
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import tachiyomi.core.common.i18n.pluralStringResource
import tachiyomi.domain.source.model.Source
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource

/**
 * The queue as one joined group for each source. Sources download side by side, so each has a pause of its own and
 * every running chapter its bar. A chapter moves within its source, by its handle or by the menu behind it.
 */
@Composable
internal fun SourceDownloads(
    model: DownloadQueueScreenModel,
    groups: List<SourceQueue>,
    loaded: Boolean,
    running: Boolean,
    navigateUp: () -> Unit,
) {
    val paused by model.pausedSources.collectAsState()
    val toasts = remember { ToastHostState() }
    val haptics = TsuzukiTheme.haptics
    val motion = TsuzukiTheme.motion
    var clearing by remember { mutableStateOf(false) }
    // Where a drag has put the chapters of a source. The queue itself changes once, when the finger lifts.
    val moved = remember { mutableStateMapOf<Long, List<Long>>() }
    var dragging by remember { mutableStateOf(false) }
    LaunchedEffect(groups) { if (!dragging) moved.clear() }
    val shown = groups.map { group ->
        val downloads = group.downloads
        group to (moved[group.id]?.let { downloads.inOrder(group.id, it) } ?: downloads)
    }
    val listState = rememberLazyListState()
    val reorderable = rememberReorderableLazyListState(listState) { from, to ->
        val (group, downloads) = shown.firstOrNull { (_, downloads) -> downloads.any { it.key == from.key } } ?: return@rememberReorderableLazyListState
        val start = downloads.indexOfFirst { it.key == from.key }
        val target = downloads.indexOfFirst { it.key == to.key }
        // Another source has a queue of its own.
        if (target >= 0) moved[group.id] = downloads.map { it.chapter.id }.toMutableList().apply { add(target, removeAt(start)) }
    }
    val context = LocalContext.current
    val undo = stringResource(MR.strings.action_undo)
    var message by remember { mutableStateOf<ToastHandle?>(null) }
    var cancelled by remember { mutableStateOf<CancelledDownloads?>(null) }
    val cancel: (List<Download>) -> Unit = { downloads ->
        val before = groups.flatMap { group -> group.downloads.map { it.chapter.id } }
        // One message for all that go while it is up. Its time starts again with each of them.
        val open = message?.takeIf { toasts.isLive(it.id) }
        val gone = cancelled.takeIf { open != null }?.and(downloads, before, running) ?: CancelledDownloads(downloads, before, running)
        cancelled = gone
        model.cancel(downloads)
        val text = context.pluralStringResource(MR.plurals.tsuzuki_downloads_cancelled, gone.downloads.size, gone.downloads.size)
        val action = ToastAction(undo) {
            model.reorder(gone::restoredTo)
            if (gone.wasRunning) model.continueDownloads()
        }
        if (open != null) open.update(text, action = action) else message = toasts.show(text, action = action)
    }

    Box(Modifier.fillMaxSize()) {
        ShellList(
            title = stringResource(MR.strings.pref_category_downloads),
            state = listState,
            navigateUp = navigateUp,
            itemSpacing = 0.dp,
            actions = if (groups.isEmpty()) emptyList() else listOf(queueMenu(model, running) { clearing = true }),
        ) {
            if (loaded && groups.isEmpty()) {
                item("downloads-empty") {
                    ShellEmpty("Ready for offline reading", "Downloaded chapters stay on this device. Add chapters from a manga’s chapter list.")
                }
            }
            shown.forEachIndexed { place, (group, downloads) ->
                val asleep = !running || group.id.toString() in paused
                item("download-source-${group.id}", contentType = "source") {
                    SourceHeader(
                        download = downloads.first(),
                        left = downloads.size,
                        asleep = asleep,
                        onClick = { if (asleep) model.resumeSource(group.id) else model.pauseSource(group.id) },
                        modifier = Modifier.padding(top = if (place == 0) 12.dp else GroupGap),
                    )
                }
                items(downloads.size, key = { downloads[it].key }, contentType = { "download" }) { index ->
                    val download = downloads[index]
                    ReorderableItem(
                        reorderable,
                        download.key,
                        animateItemModifier = Modifier.animateItem(
                            if (motion.reduced) null else KasaneSprings.tab(),
                            if (motion.reduced) null else KasaneSprings.tab(),
                            if (motion.reduced) null else KasaneSprings.tab(),
                        ),
                    ) { held ->
                        val ofTitle = downloads.filter { it.manga.id == download.manga.id }
                        ChapterDownload(
                            download = download,
                            paused = group.id.toString() in paused,
                            held = held,
                            shape = if (held) RoundedCornerShape(16.dp) else groupRowShape(first = false, last = index == downloads.lastIndex),
                            first = index == 0,
                            last = index == downloads.lastIndex,
                            handle = Modifier.draggableHandle(
                                onDragStarted = {
                                    dragging = true
                                    haptics.lift()
                                },
                                onDragStopped = {
                                    dragging = false
                                    moved[group.id]?.let { ids -> model.reorder { it.inOrder(group.id, ids) } }
                                },
                            ),
                            onOpen = { model.showManga(download.manga.id) },
                            onMove = { change -> model.reorder { it.change() } },
                            onRetry = { model.retry(download) },
                            onCancel = { cancel(listOf(download)) },
                            onCancelTitle = if (ofTitle.size > 1) ({ cancel(ofTitle) }) else null,
                        )
                    }
                }
            }
        }
        if (clearing) {
            ConfirmSheet(
                visible = true,
                title = stringResource(MR.strings.action_cancel_all),
                message = stringResource(MR.strings.tsuzuki_downloads_cancel_all_message),
                confirmLabel = stringResource(MR.strings.action_cancel_all),
                destructive = true,
                onConfirm = { model.clearQueue() },
                onDismissRequest = { clearing = false },
            )
        }
        ShellToasts(toasts, Modifier.align(Alignment.BottomCenter).statusToastPadding().padding(horizontal = TsuzukiTheme.spacing.gutter))
    }
}

private val Download.key: String get() = "download-${chapter.id}"

/** What concerns the whole queue, out of the way of the pause each source has. */
@Composable
private fun queueMenu(model: DownloadQueueScreenModel, running: Boolean, onCancelAll: () -> Unit): ShellTopAction {
    val label = stringResource(MR.strings.tsuzuki_downloads_menu)
    return ShellTopAction(
        label,
        TsuzukiIcons.Ellipsis,
        {},
        menuTitle = label,
        menu = listOf(
            PullDownAction(
                stringResource(if (running) MR.strings.tsuzuki_downloads_pause_all else MR.strings.tsuzuki_downloads_resume_all),
                icon = if (running) MenuSymbols.Pause else MenuSymbols.Play,
                onClick = { if (running) model.pauseDownloads() else model.startDownloads() },
            ),
            PullDownAction(
                stringResource(MR.strings.tsuzuki_downloads_sort),
                icon = MenuSymbols.Sort,
                submenu = listOf(
                    PullDownAction(stringResource(MR.strings.tsuzuki_downloads_newest)) { model.reorder { it.sortedWithinSources { d -> d.chapter.dateUpload }.reversedWithinSources() } },
                    PullDownAction(stringResource(MR.strings.tsuzuki_downloads_oldest)) { model.reorder { it.sortedWithinSources { d -> d.chapter.dateUpload } } },
                    PullDownAction(stringResource(MR.strings.tsuzuki_downloads_ascending)) { model.reorder { it.sortedWithinSources { d -> d.chapter.chapterNumber } } },
                    PullDownAction(stringResource(MR.strings.tsuzuki_downloads_descending)) { model.reorder { it.sortedWithinSources { d -> d.chapter.chapterNumber }.reversedWithinSources() } },
                ),
                onClick = {},
            ),
            PullDownAction(stringResource(MR.strings.action_cancel_all), icon = MenuSymbols.Delete, group = 1, destructive = true, onClick = onCancelAll),
        ),
    )
}

@Composable
private fun SourceHeader(download: Download, left: Int, asleep: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val colors = TsuzukiTheme.colors
    val count = pluralStringResource(MR.plurals.tsuzuki_num_left, left, left)
    val name = download.source.name
    val large = LocalDensity.current.fontScale > 1.2f
    Row(
        modifier.fillMaxWidth().padding(horizontal = TsuzukiTheme.spacing.gutter).clip(groupRowShape(first = true, last = false))
            .background(colors.text.copy(alpha = 0.05f).compositeOver(colors.grouped))
            .heightIn(min = 60.dp)
            .padding(start = (Words - Mark) / 2, end = RowEnd, top = 6.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val source = remember(download.source) { Source(download.source.id, download.source.lang, name, supportsLatest = false, isStub = false) }
        SourceIcon(source, Modifier.size(Mark).clip(RoundedCornerShape(10.dp)))
        Spacer(Modifier.width((Words - Mark) / 2))
        Column(Modifier.weight(1f).semantics(mergeDescendants = true) { heading() }) {
            TsuzukiText(name, style = TsuzukiTheme.typography.callout.copy(fontWeight = FontWeight.Bold), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (large) TsuzukiText(count, style = TsuzukiTheme.typography.footnote, color = colors.secondary, maxLines = 1)
        }
        if (!large) TsuzukiText(count, Modifier.padding(start = 12.dp, end = 4.dp), TsuzukiTheme.typography.footnote, colors.secondary, maxLines = 1)
        PlainButton(stringResource(if (asleep) MR.strings.tsuzuki_downloads_resume_source else MR.strings.tsuzuki_downloads_pause_source, name), onClick) {
            Icon(if (asleep) TsuzukiIcons.Play else TsuzukiIcons.Pause, null, Modifier.size(22.dp), tint = if (asleep) colors.accent else colors.text)
        }
    }
}

@Composable
private fun ChapterDownload(
    download: Download,
    paused: Boolean,
    held: Boolean,
    shape: Shape,
    first: Boolean,
    last: Boolean,
    handle: Modifier,
    onOpen: () -> Unit,
    onMove: (List<Download>.() -> List<Download>?) -> Unit,
    onRetry: () -> Unit,
    onCancel: () -> Unit,
    onCancelTitle: (() -> Unit)?,
) {
    val colors = TsuzukiTheme.colors
    val status by download.statusFlow.collectAsState()
    val numbered = remember(download) { ChapterLabel.splitNumber(download.chapter.name, download.chapter.chapterNumber, displayByNumber = false) }
    // Without a number of its own the name of the chapter says which one it is.
    val ownTitle = numbered.name
    val name = listOfNotNull(download.manga.title, numbered.number).joinToString(" ")
    var menu by remember { mutableStateOf(false) }
    val up = stringResource(MR.strings.tsuzuki_move_up)
    val down = stringResource(MR.strings.tsuzuki_move_down)
    val moveUp = { onMove { moveBy(download, -1) } }
    val moveDown = { onMove { moveBy(download, 1) } }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = TsuzukiTheme.spacing.gutter).clip(shape)
            .background(if (held) colors.text.copy(alpha = 0.1f).compositeOver(colors.grouped) else colors.grouped)
            .clickable(onClick = onOpen)
            .semantics {
                customActions = buildList {
                    if (!first) add(CustomAccessibilityAction(up) { moveUp(); true })
                    if (!last) add(CustomAccessibilityAction(down) { moveDown(); true })
                }
            }
            .heightIn(min = 58.dp)
            // The cut to the next row takes the last of the height.
            .padding(end = RowEnd, bottom = if (last) 0.dp else 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(Words), contentAlignment = Alignment.Center) {
            val label = stringResource(MR.strings.tsuzuki_download_move, name)
            Box(
                handle.size(48.dp).clip(RoundedCornerShape(24.dp)).clickable { menu = true }.semantics { contentDescription = label },
                contentAlignment = Alignment.Center,
            ) {
                Icon(TsuzukiIcons.Equal, null, Modifier.size(22.dp), tint = colors.secondary)
            }
            GlassMenu(
                menu,
                name,
                buildList {
                    if (!first) {
                        add(ContextMenuAction(stringResource(MR.strings.action_move_to_top), icon = { Icon(MenuSymbols.ToTop, null, tint = colors.text) }) { onMove { moveDownload(download, true) } })
                        add(ContextMenuAction(up, icon = { Icon(MenuSymbols.ArrowUp, null, tint = colors.text) }, onClick = moveUp))
                    }
                    if (!last) {
                        add(ContextMenuAction(down, icon = { Icon(MaterialSymbols.ArrowDown, null, tint = colors.text) }, onClick = moveDown))
                        add(ContextMenuAction(stringResource(MR.strings.action_move_to_bottom), icon = { Icon(MenuSymbols.ToBottom, null, tint = colors.text) }) { onMove { moveDownload(download, false) } })
                    }
                    onCancelTitle?.let { add(ContextMenuAction(stringResource(MR.strings.tsuzuki_download_cancel_series), group = 1, destructive = true, icon = { Icon(MaterialSymbols.Close, null, tint = colors.destructive) }, onClick = it)) }
                },
                onDismissRequest = { menu = false },
            )
        }
        Column(Modifier.weight(1f).padding(top = 9.dp, bottom = 9.dp, end = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (LocalDensity.current.fontScale > 1.2f) {
                // Large text takes the lines it needs.
                TsuzukiText(name, style = TsuzukiTheme.typography.callout.copy(fontWeight = FontWeight.Medium), maxLines = 3, overflow = TextOverflow.Ellipsis)
            } else Row {
                val style = TsuzukiTheme.typography.callout.copy(fontWeight = FontWeight.Medium)
                TsuzukiText(download.manga.title, Modifier.weight(1f, fill = false), style, maxLines = 1, overflow = TextOverflow.Ellipsis)
                // A long title gives way, the number never does.
                numbered.number?.let { TsuzukiText(" $it", style = style, maxLines = 1) }
            }
            ownTitle?.let { TsuzukiText(it, style = TsuzukiTheme.typography.footnote, color = colors.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            if (status == Download.State.ERROR) {
                TsuzukiText(stringResource(MR.strings.tsuzuki_download_failed), style = TsuzukiTheme.typography.footnote, color = colors.destructive, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (status == Download.State.DOWNLOADING && !paused) {
                val progress = download.progressFlow.collectAsState(download.progress)
                ProgressBar(progress)
            }
        }
        if (status == Download.State.ERROR) {
            PlainButton(stringResource(MR.strings.tsuzuki_download_retry, name), onRetry) { Icon(TsuzukiIcons.RefreshCw, null, Modifier.size(20.dp), tint = colors.text) }
        }
        PlainButton(stringResource(MR.strings.tsuzuki_download_cancel, name), onCancel) { Icon(TsuzukiIcons.X, null, Modifier.size(20.dp), tint = colors.secondary) }
    }
}

/** An icon on the row itself, in the size of a finger. */
@Composable
private fun PlainButton(label: String, onClick: () -> Unit, icon: @Composable () -> Unit) {
    Box(
        Modifier.size(48.dp).clip(RoundedCornerShape(24.dp)).clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { icon() }
}

/** A plain bar. [percent] is read while drawing, so progress costs no layout. */
@Composable
private fun ProgressBar(percent: State<Int>) {
    val colors = TsuzukiTheme.colors
    val track = colors.text.copy(alpha = 0.16f)
    val fill = colors.accent
    val shown = animateFloatAsState(percent.value / 100f, KasaneSprings.spatialSoft(TsuzukiTheme.motion.reduced), label = "Download progress")
    val ltr = LocalLayoutDirection.current == LayoutDirection.Ltr
    Spacer(
        Modifier.padding(top = 5.dp, bottom = 3.dp).fillMaxWidth().height(4.dp)
            .semantics { progressBarRangeInfo = ProgressBarRangeInfo(percent.value / 100f, 0f..1f) }
            .drawBehind {
                val round = CornerRadius(size.height / 2)
                drawRoundRect(track, cornerRadius = round)
                val part = shown.value.coerceIn(0f, 1f)
                if (part <= 0f) return@drawBehind
                val width = (size.width * part).coerceAtLeast(size.height)
                drawRoundRect(fill, Offset(if (ltr) 0f else size.width - width, 0f), Size(width, size.height), round)
            },
    )
}

/** Where the words of every row begin: icon and handle are centred before it. */
private val Words = 62.dp
private val Mark = 34.dp
private val RowEnd = 4.dp
private val GroupGap = 20.dp
