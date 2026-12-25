package dev.errnolink.tsuzuki.ui.reader

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import dev.errnolink.tsuzuki.ui.reader.overview.StripReader
import eu.kanade.tachiyomi.ui.reader.ReaderViewModel
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.ui.reader.setting.ReaderBottomButton
import eu.kanade.tachiyomi.ui.reader.setting.ReaderOrientation
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.collections.immutable.toImmutableSet
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import androidx.compose.runtime.collectAsState as collectFlowAsState

/** Everything the reader's bars draw. What they can ask for is in [ReaderBarsActions]. */
@Immutable
data class ReaderBarsState(
    /** Whether the controls are asked for. On a stage the page steps back by itself, and this only hides the page number. */
    val visible: Boolean,
    val layout: ReaderBarsLayout,
    val title: String?,
    val chapters: ReaderBarsChapters,
    val pages: ReaderBarsPages,
    val menu: ReaderBarsMenu,
    val tools: ReaderToolsState,
)

/** The open chapter and the ones around it. */
@Immutable
data class ReaderBarsChapters(
    val title: String?,
    val previousName: String?,
    val nextName: String?,
    val hasPrevious: Boolean,
    val hasNext: Boolean,
)

@Immutable
data class ReaderBarsPages(
    /** Counted from one. */
    val current: Int,
    val total: Int,
    /** Both numbers of a double page. */
    val text: String,
    val at: (Int) -> ReaderPage?,
    /** The way of reading, with the default put in where the title has none of its own. */
    val mode: ReadingMode,
    /** One long strip instead of pages; it reports its place inside a page to [stripProgress]. */
    val strip: Boolean,
    val stripProgress: StateFlow<WebtoonProgressState>?,
    val stripReader: StripReader?,
) {
    val rtl: Boolean get() = mode == ReadingMode.RIGHT_TO_LEFT
}

/** What decides the entries of the menu of rarer actions, and whether the chapter list has a button. */
@Immutable
data class ReaderBarsMenu(
    val buttons: ImmutableSet<String>,
    /** The chapter can be opened outside the reader. */
    val onWeb: Boolean,
    val orientation: ReaderOrientation,
    val cropEnabled: Boolean,
    val mode: ReadingMode,
    val splitsDoublePages: Boolean,
    val doublePages: Boolean,
) {
    val chapterList: Boolean get() = ReaderBottomButton.ViewChapters.isIn(buttons)
}

/** The sheet with autoscroll and the tools for pages that do not load. */
@Immutable
data class ReaderToolsState(
    val visible: Boolean,
    val autoScroll: Boolean,
    val autoScrollEnabled: Boolean,
    val interval: String,
)

/** Everything the bars can ask of the reader; one object for as long as the reader lives. */
@Immutable
data class ReaderBarsActions(
    val back: () -> Unit,
    val previousChapter: () -> Unit,
    val nextChapter: () -> Unit,
    /** Counted from zero. */
    val goToPage: (Int) -> Unit,
    /** To a share of the whole strip, 0 to 1. */
    val goToStripShare: (Float) -> Unit,
    /** To a page of the strip, counted from zero, and a share of it. */
    val goToStripPlace: (Int, Float) -> Unit,
    val openChapterList: () -> Unit,
    val openSettings: () -> Unit,
    val openReadingMode: () -> Unit,
    val openOrientation: () -> Unit,
    val openInWebView: () -> Unit,
    val openInBrowser: () -> Unit,
    val share: () -> Unit,
    val toggleCrop: () -> Unit,
    val changePageLayout: () -> Unit,
    val shiftDoublePages: () -> Unit,
    val saveCapture: (ReaderPage, ByteArray) -> Unit,
    val shareCapture: (ReaderPage, ByteArray) -> Unit,
    val tools: ReaderToolsActions,
)

@Immutable
data class ReaderToolsActions(
    val setVisible: (Boolean) -> Unit,
    val setAutoScroll: (Boolean) -> Unit,
    val setInterval: (String) -> Unit,
    val explainAutoScroll: () -> Unit,
    val retryAll: () -> Unit,
    val explainRetryAll: () -> Unit,
    val boostPage: () -> Unit,
    val explainBoostPage: () -> Unit,
)

/** Reads the reader, its viewer and the settings into one [ReaderBarsState]. */
@Composable
internal fun rememberReaderBarsState(
    reader: ReaderViewModel.State,
    model: ReaderViewModel,
    host: ComposeReaderHost?,
    visible: Boolean,
): ReaderBarsState {
    val preferences = model.readerPreferences
    val mode = ReadingMode.fromPreference(model.getMangaReadingMode(resolveDefault = true))
    val strip = host?.isWebtoon == true
    val chapters = reader.viewerChapters
    return ReaderBarsState(
        visible = visible,
        layout = rememberLayout(model, host, mode, strip),
        title = reader.manga?.title,
        chapters = ReaderBarsChapters(
            title = reader.currentChapter?.chapter?.name,
            previousName = rememberShortName(chapters?.prevChapter),
            nextName = rememberShortName(chapters?.nextChapter),
            hasPrevious = chapters?.prevChapter != null,
            hasNext = chapters?.nextChapter != null,
        ),
        pages = ReaderBarsPages(
            current = reader.currentPage,
            total = reader.totalPages,
            text = reader.currentPageText,
            at = { index -> reader.viewerChapters?.currChapter?.pages?.getOrNull(index) },
            mode = mode,
            strip = strip,
            stripProgress = host?.webtoonProgressFlow,
            stripReader = host?.stripReader,
        ),
        menu = ReaderBarsMenu(
            buttons = remember { preferences.readerBottomButtons().changes().map { it.toImmutableSet() } }
                .collectFlowAsState(persistentSetOf()).value,
            onWeb = model.getSource() != null,
            orientation = ReaderOrientation.fromPreference(model.getMangaOrientation(resolveDefault = false)),
            cropEnabled = rememberCrop(model),
            mode = mode,
            splitsDoublePages = preferences.dualPageSplitPaged().collectAsState().value,
            doublePages = reader.doublePages,
        ),
        tools = ReaderToolsState(
            visible = reader.ehUtilsVisible,
            autoScroll = reader.autoScroll,
            autoScrollEnabled = reader.isAutoScrollEnabled,
            interval = reader.ehAutoscrollFreq,
        ),
    )
}

@Composable
private fun rememberLayout(
    model: ReaderViewModel,
    host: ComposeReaderHost?,
    mode: ReadingMode,
    strip: Boolean,
): ReaderBarsLayout {
    val preferences = model.readerPreferences
    val alwaysBottom by preferences.forceHorizontalSeekbar().collectAsState()
    val sideInLandscape by preferences.landscapeVerticalSeekbar().collectAsState()
    val leftHanded by preferences.leftVerticalSeekbar().collectAsState()
    return readerBarsLayout(
        stage = host?.stage,
        strip = strip,
        vertical = mode == ReadingMode.VERTICAL,
        landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE,
        choice = ReaderSliderChoice(alwaysBottom, sideInLandscape, leftHanded),
    )
}

/** Pages, Webtoon and Continuous vertical each have a setting of their own. */
@Composable
private fun rememberCrop(model: ReaderViewModel): Boolean {
    val preferences = model.readerPreferences
    val mode = model.getMangaReadingMode()
    val paged by preferences.cropBorders().collectAsState()
    val webtoon by preferences.cropBordersWebtoon().collectAsState()
    val continuous by preferences.cropBordersContinuousVertical().collectAsState()
    return when {
        ReadingMode.isPagerType(mode) -> paged
        mode == ReadingMode.WEBTOON.flagValue -> webtoon
        else -> continuous
    }
}

@Composable
private fun rememberShortName(chapter: ReaderChapter?): String? {
    val pattern = stringResource(MR.strings.tsuzuki_ch_short)
    return remember(chapter, pattern) { formatChapterShortName(chapter, pattern) }
}
