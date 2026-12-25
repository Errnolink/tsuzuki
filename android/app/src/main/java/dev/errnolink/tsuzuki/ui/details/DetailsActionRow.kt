package dev.errnolink.tsuzuki.ui.details

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupProperties
import dev.errnolink.tsuzuki.designsystem.BookOpen
import dev.errnolink.tsuzuki.designsystem.Bookmark
import dev.errnolink.tsuzuki.designsystem.BookmarkFilled
import dev.errnolink.tsuzuki.designsystem.Link
import dev.errnolink.tsuzuki.designsystem.JoinedFold
import dev.errnolink.tsuzuki.designsystem.JoinedWords
import dev.errnolink.tsuzuki.designsystem.LiquidCard
import dev.errnolink.tsuzuki.designsystem.ListChecks
import dev.errnolink.tsuzuki.designsystem.PullDownMenu
import dev.errnolink.tsuzuki.designsystem.TsuzukiIcons
import dev.errnolink.tsuzuki.designsystem.TsuzukiSpacing
import dev.errnolink.tsuzuki.designsystem.menuMorphSource
import dev.errnolink.tsuzuki.designsystem.rememberMenuMorphSource
import dev.errnolink.tsuzuki.reader.ReaderOrigins
import dev.errnolink.tsuzuki.reader.readerOrigin
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

internal val EdgeInset: Dp get() = TsuzukiSpacing.gutter
/** Places in the line of actions. Library and tracking come first and always fit. */
internal const val MergeAction = 2

internal val ActionGap = 8.dp
@Composable
fun DetailsActionRow(
    mangaId: Long,
    mangaTitle: String,
    sourceId: Long,
    continueLabel: String?,
    continueEnabled: Boolean,
    actionColor: () -> Color,
    onContinueClick: () -> Unit,
    inLibrary: Boolean,
    onAddToLibrary: () -> Unit,
    hasLoggedInTrackers: Boolean,
    onOpenTrackingSettings: () -> Unit,
    trackingCount: Int,
    mergedActive: Boolean,
    onMergeClick: () -> Unit,
    notesEditor: @Composable (onDone: () -> Unit) -> Unit,
    onRemoveFromLibrary: () -> Unit,
    edgeInset: Dp = EdgeInset,
    /** Hears how many of the actions stand beside Continue while it is open, so the rest can be offered elsewhere. */
    onWholeActions: (Int) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var libraryMenuOpen by remember { mutableStateOf(false) }
    var newCategoryOpen by remember { mutableStateOf(false) }
    val categories = rememberTitleCategories(mangaId)
    var trackingMenuOpen by remember { mutableStateOf(false) }
    var trackingSheetVisible by remember { mutableStateOf(false) }
    val librarySource = rememberMenuMorphSource()
    val trackingSource = rememberMenuMorphSource()
    val notesSource = rememberMenuMorphSource()
    var notesOpen by remember { mutableStateOf(false) }
    val trackingState = rememberTrackingMenuState(mangaId)
    val keyboardRoom = remember { KeyboardRoom() }
    LaunchedEffect(trackingMenuOpen) { if (trackingMenuOpen) trackingState.opened() else trackingState.closed() }

    Box(modifier.fillMaxWidth()) {
        val libraryAction: @Composable (FoldPlace) -> Unit = { place ->
            Box(Modifier.menuMorphSource(librarySource)) {
                ActionSegment(
                    place,
                    if (inLibrary) TsuzukiIcons.BookmarkFilled else TsuzukiIcons.Bookmark,
                    stringResource(MR.strings.label_library),
                    active = inLibrary,
                    isToggle = true,
                    on = inLibrary,
                ) {
                    if (inLibrary) libraryMenuOpen = true else onAddToLibrary()
                }
                if (inLibrary) {
                    PullDownMenu(
                        expanded = libraryMenuOpen,
                        onDismissRequest = { libraryMenuOpen = false },
                        morphSource = librarySource,
                        width = titleMenuWidth(),
                        paneTitle = stringResource(MR.strings.label_library),
                    ) {
                        LibraryMenuRows(
                            state = categories,
                            onNewCategory = { newCategoryOpen = true },
                            onRemoveFromLibrary = { libraryMenuOpen = false; onRemoveFromLibrary() },
                        )
                    }
                }
            }
        }
        val trackingAction: @Composable (FoldPlace) -> Unit = { place ->
            Box(Modifier.menuMorphSource(trackingSource)) {
                ActionSegment(
                    place,
                    TsuzukiIcons.ListChecks,
                    stringResource(MR.strings.manga_tracking_tab),
                    active = trackingCount > 0,
                    checked = trackingCount > 0,
                    isToggle = true,
                ) {
                    if (!hasLoggedInTrackers) onOpenTrackingSettings() else trackingMenuOpen = true
                }
                if (hasLoggedInTrackers) {
                    PullDownMenu(
                        expanded = trackingMenuOpen,
                        onDismissRequest = { trackingMenuOpen = false },
                        morphSource = trackingSource,
                        width = titleMenuWidth(),
                        paneTitle = stringResource(MR.strings.manga_tracking_tab),
                        modifier = Modifier.aboveKeyboard(keyboardRoom),
                        properties = PopupProperties(focusable = true, dismissOnBackPress = !trackingState.deeper),
                    ) {
                        TrackingMenu(
                            state = trackingState,
                            keyboardRoom = keyboardRoom,
                            // The sheet links trackers, searches again, hides an entry and takes it away.
                            onAddTracker = {
                                trackingMenuOpen = false
                                trackingSheetVisible = true
                            },
                        )
                    }
                }
            }
        }
        val mergeLabel = stringResource(if (mergedActive) MR.strings.label_sources else MR.strings.tsuzuki_merge)
        val mergeAction: @Composable (FoldPlace) -> Unit = { place ->
            ActionSegment(place, TsuzukiIcons.Link, mergeLabel, active = mergedActive, onClick = onMergeClick)
        }
        val notesAction: @Composable (FoldPlace) -> Unit = { place ->
            Box(Modifier.menuMorphSource(notesSource)) {
                ActionSegment(place, TsuzukiIcons.BookOpen, stringResource(MR.strings.action_notes)) { notesOpen = true }
            }
        }
        var bounds by remember { mutableStateOf<Rect?>(null) }
        // Sources and notes that find no place here are in the menu of title actions.
        val words = joinedWords(continueLabel)
        FoldingContinue(
            // One word on the button; the chapter and the page are for a screen reader.
            title = if (words.title == stringResource(MR.strings.tsuzuki_start_reading)) stringResource(MR.strings.action_start) else words.title,
            spoken = words.spoken,
            onContinue = {
                ReaderOrigins.markActive(bounds)
                onContinueClick()
            },
            actions = buildList {
                add(FoldAction("library") { libraryAction(it) })
                add(FoldAction("tracking") { trackingAction(it) })
                add(FoldAction("sources") { mergeAction(it) })
                add(FoldAction("notes") { notesAction(it) })
            },
            modifier = Modifier.padding(horizontal = edgeInset),
            enabled = continueEnabled,
            color = actionColor,
            unknown = stringResource(MR.strings.tsuzuki_loading),
            fold = JoinedFold(stringResource(MR.strings.tsuzuki_continue_fold), stringResource(MR.strings.tsuzuki_continue_widen)),
            standIn = stringResource(MR.strings.tsuzuki_continue),
            onWhole = onWholeActions,
            mainModifier = Modifier.readerOrigin().onGloballyPositioned { bounds = it.boundsInWindow() },
        )
        LiquidCard(
            visible = notesOpen,
            source = notesSource,
            onDismissRequest = { notesOpen = false },
        ) {
            notesEditor { notesOpen = false }
        }
        // It opens over the menu, which then shows the new category with its tick.
        NewCategorySheet(newCategoryOpen, categories, onDismissRequest = { newCategoryOpen = false })
        TrackingSheet(
            mangaId = mangaId,
            mangaTitle = mangaTitle,
            sourceId = sourceId,
            visible = trackingSheetVisible,
            onDismissRequest = { trackingSheetVisible = false },
        )
    }
}

/** `Continue · Chapter 98 · page 10` as the word on the button and what a reader hears after it. */
internal fun joinedWords(label: String?): JoinedWords =
    JoinedWords(label?.substringBefore(LabelCut), label?.substringAfter(LabelCut, "")?.replace(LabelCut, ", ")?.ifEmpty { null })

private const val LabelCut = " \u00b7 "

@Composable
private fun ActionSegment(
    place: FoldPlace,
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    checked: Boolean = false,
    isToggle: Boolean = false,
    on: Boolean = checked,
    onClick: () -> Unit,
) = FoldActionSegment(place, icon, label, onClick, modifier, active = active, checked = checked, isToggle = isToggle, on = on)
