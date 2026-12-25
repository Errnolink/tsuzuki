package dev.errnolink.tsuzuki.ui.reader

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import dev.errnolink.tsuzuki.designsystem.GlassContext
import kotlinx.coroutines.delay

// What every kind of reader bars has in common.

/** How long the chrome shows the page a jump asked for when the viewer never confirms it. */
internal const val PageLandingHoldMillis = 600L

/**
 * The page the last jump asked for. The viewer reports a jump some frames later, and until it does every page readout
 * would fall back to the page the reader just left.
 */
@Composable
internal fun rememberLanding(chapter: Any?, pages: ReaderBarsPages): MutableState<Int?> {
    val landing = remember(chapter) { mutableStateOf<Int?>(null) }
    LaunchedEffect(landing.value, pages.current, pages.text) {
        val target = landing.value ?: return@LaunchedEffect
        if (!reportsLanding(pages.current, pages.text, target)) delay(PageLandingHoldMillis)
        landing.value = null
    }
    return landing
}

/** What opens over the page and its bars: light, the overview of the chapter and the cut-out of a page. */
@Composable
internal fun ReaderPageOverlays(
    state: ReaderBarsState,
    actions: ReaderBarsActions,
    glass: GlassContext?,
    light: MutableState<Boolean>,
    overview: MutableState<Boolean>,
    capture: MutableState<Boolean>,
) {
    val pages = state.pages
    val chapters = state.chapters
    ReaderLightingCard(visible = light.value, onDismiss = { light.value = false })
    ReaderOverviewOverlay(
        visible = overview.value,
        chapterTitle = chapters.title,
        currentPage = pages.current,
        totalPages = pages.total,
        isRtl = pages.rtl,
        prevChapterShortName = chapters.previousName,
        nextChapterShortName = chapters.nextName,
        enabledPrevious = chapters.hasPrevious,
        enabledNext = chapters.hasNext,
        onPreviousChapter = actions.previousChapter,
        onNextChapter = actions.nextChapter,
        onSelectPage = actions.goToPage,
        onDismiss = { overview.value = false },
        pageProvider = pages.at,
        strip = pages.stripReader.takeIf { pages.strip },
        onSelectPlace = actions.goToStripPlace,
    )
    ReaderCaptureOverlay(
        visible = capture.value,
        glass = glass,
        currentPage = pages.current,
        totalPages = pages.total,
        isWebtoon = pages.strip,
        webtoonProgressFlow = pages.stripProgress,
        pageProvider = pages.at,
        onSavePng = actions.saveCapture,
        onSharePng = actions.shareCapture,
        onDismiss = { capture.value = false },
    )
}
