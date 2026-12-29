package dev.errnolink.tsuzuki.ui.reader.stage

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import dev.errnolink.tsuzuki.designsystem.GlassContext
import dev.errnolink.tsuzuki.designsystem.KasaneSprings
import dev.errnolink.tsuzuki.designsystem.TsuzukiText
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.ui.details.ChapterLabel
import dev.errnolink.tsuzuki.ui.details.numberedTitle
import dev.errnolink.tsuzuki.ui.reader.CardMargin
import dev.errnolink.tsuzuki.ui.reader.ReaderBarsActions
import dev.errnolink.tsuzuki.ui.reader.ReaderBarsState
import dev.errnolink.tsuzuki.ui.reader.ReaderPageOverlays
import dev.errnolink.tsuzuki.ui.reader.SideCardWidth
import dev.errnolink.tsuzuki.ui.reader.decodePageThumb
import dev.errnolink.tsuzuki.ui.reader.decodeStripPage
import dev.errnolink.tsuzuki.ui.reader.readerCardsStandBeside
import dev.errnolink.tsuzuki.ui.reader.readerPageCount
import dev.errnolink.tsuzuki.ui.reader.readerStatus
import dev.errnolink.tsuzuki.ui.reader.rememberLanding
import dev.errnolink.tsuzuki.ui.reader.rememberReaderMenuActions
import eu.kanade.tachiyomi.ui.reader.ReaderViewModel
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import kotlinx.coroutines.flow.StateFlow
import tachiyomi.domain.chapter.interactor.GetChapter
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import kotlin.math.roundToInt

/** The chapters around the open one, and the ways there. */
internal class StageChapters(
    val previousName: String?,
    val nextName: String?,
    val hasPrevious: Boolean,
    val hasNext: Boolean,
    val onPrevious: () -> Unit,
    val onNext: () -> Unit,
)

/** True once the page stands still on the stage, for work that must stay out of the motion. */
@Composable
fun rememberStageAtRest(stage: ReaderStageState?): Boolean {
    if (stage == null) return true
    val rest by remember(stage) { derivedStateOf { stage.open && !stage.held && !stage.progress.isRunning && stage.progress.value == 1f } }
    return rest
}

/** True for as long as anything of the controls is on screen, on their way in and out as well. */
@Composable
fun rememberStageShown(stage: ReaderStageState): Boolean {
    val shown by remember(stage) { derivedStateOf { stage.open || stage.progress.value > 0f } }
    return shown
}

/**
 * The controls of a reader whose page steps back: a quiet line above, one row below, and the slider beside a long strip.
 */
@Composable
internal fun ReaderStageBars(
    stage: ReaderStageState,
    cards: StageCards,
    glass: GlassContext?,
    state: ReaderBarsState,
    actions: ReaderBarsActions,
    onSuppressStatusLineChange: (Boolean) -> Unit,
) {
    val currentPage = state.pages.current
    val totalPages = state.pages.total
    val rtl = state.pages.rtl
    val strip = state.pages.strip
    val stripProgress = state.pages.stripProgress
    val pageProvider = state.pages.at
    val sideSlider = state.layout.sliderAtSide
    val sliderOnLeft = state.layout.sliderOnLeft
    val overview = rememberSaveable { mutableStateOf(false) }
    val light = rememberSaveable { mutableStateOf(false) }
    val capture = remember { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }
    val more = rememberReaderMenuActions(state.menu, actions)
    // Two chapters can have the same name, and what belongs to one of them must not stay for the other.
    val chapter = pageProvider(0)?.chapter?.chapter?.id ?: state.chapters.title
    var back by remember(chapter) { mutableStateOf<PageReturn?>(null) }
    var landing by rememberLanding(chapter, state.pages)
    val scrub = remember(chapter) { StageScrub() }
    val pictures = rememberScrubPictures(chapter, strip, pageProvider)
    val scrubHeld = scrub.heldProgress()
    var sliderBounds by remember { mutableStateOf(Rect.Zero) }
    val shownPage = landing ?: currentPage
    val shown = rememberStageShown(stage) || cards.card != null
    LaunchedEffect(pictures, shown) { if (!shown) pictures.forget() }
    DisposableEffect(stage, pictures) {
        stage.small = { page -> if (page.chapter.chapter.id == chapter) pictures[page.index] else null }
        onDispose { stage.small = { null } }
    }

    DisposableEffect(stage, cards, scrub, scrubHeld) {
        stage.covered = { cards.card != null || scrub.held || scrubHeld.value > 0f || overview.value || capture.value }
        onDispose { stage.covered = { false } }
    }
    DisposableEffect(stage) {
        stage.onWholeChapter = { overview.value = true }
        onDispose { stage.onWholeChapter = {} }
    }
    // A new stage starts closed, also under a card that a turned screen brings back.
    var wasOpen by remember(stage) { mutableStateOf(false) }
    LaunchedEffect(stage.open) {
        if (wasOpen && !stage.open) light.value = false
        wasOpen = stage.open
    }
    val density = LocalDensity.current
    val cardBeside = readerCardsStandBeside()
    val cardRoom = SideCardWidth + CardMargin * 2
    val sideEdge = WindowInsets.systemBarsIgnoringVisibility.union(WindowInsets.displayCutout).getRight(density, LocalLayoutDirection.current)
    LaunchedEffect(stage, cards, cardBeside, density, sideEdge) {
        stage.cardBeside = if (cardBeside) with(density) { cardRoom.toPx() } + sideEdge else 0f
        stage.cardHeight = { cards.height.toFloat() }
        stage.cardProgress = { if (cards.movesPage) cards.progress.value else 0f }
    }
    val topRoom by animateDpAsState(
        if (cardBeside && cards.open) cardRoom else 0.dp,
        KasaneSprings.settle(TsuzukiTheme.motion.reduced),
        label = "Room of a card beside the page",
    )
    LaunchedEffect(capture.value, overview.value) { onSuppressStatusLineChange(capture.value || overview.value) }
    LaunchedEffect(shownPage) { back = back.afterReading(shownPage) }
    LaunchedEffect(leaving) {
        if (!leaving) return@LaunchedEffect
        // One frame, so the handler below is off and the way out goes to the reader itself.
        withFrameNanos {}
        actions.back()
        leaving = false
    }
    // Back returns to the page first and follows the finger there.
    PredictiveBackHandler(enabled = stage.open && !leaving) { gesture ->
        try {
            stage.held = true
            gesture.collect { stage.progress.snapTo(1f - it.progress * 0.6f) }
            stage.open = false
            stage.onClose()
        } finally {
            stage.held = false
        }
    }

    fun jump(index: Int, inPage: Float = 0f) {
        val left = stripProgress?.value?.takeIf { strip && it.pageIndex == currentPage - 1 }?.inPageFraction ?: 0f
        back = back.afterJump(from = currentPage, inPage = left, to = index + 1)
        landing = index + 1
        stage.onJump(index, inPage)
    }

    fun goBack() {
        val place = back ?: return
        back = null
        landing = place.page
        stage.onJump(place.page - 1, place.inPage)
    }

    if (shown) {
        val quiet = capture.value || overview.value
        val controls = stage.open && !quiet
        // The pages next to the open one are the first a finger on the slider asks for.
        val resting = rememberStageAtRest(stage) && !scrub.held
        if (resting) {
            LaunchedEffect(pictures, shownPage) { pictures.show(nearestFirst(shownPage - 1, 2, totalPages), fetch = false) }
        }
        Box(
            Modifier
                .fillMaxSize()
                .alpha(if (quiet) 0f else 1f)
                .then(if (controls || cards.open) Modifier else Modifier.clearAndSetSemantics {}),
        ) {
            TopShade(stage)
            ScrubDim(scrubHeld)
            Box(
                Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.systemBarsIgnoringVisibility.union(WindowInsets.displayCutout)),
            ) {
                StageTopLine(
                    stage = stage,
                    glass = glass,
                    title = state.title,
                    chapter = stageChapterName(state.chapters.title, pageProvider(0)),
                    more = stageMenu(
                        more,
                        onOverview = { overview.value = true },
                        onLight = { light.value = true },
                        onCapture = { capture.value = true },
                    ),
                    cardRoom = topRoom,
                    onBack = { leaving = true },
                )
                if (sideSlider) {
                    DisposableEffect(stage) { onDispose { stage.sliderAt = Rect.Zero } }
                    // The card needs the room; the slider comes back with the row.
                    Box(
                        Modifier
                            .matchParentSize()
                            .graphicsLayer { alpha = 1f - cards.progress.value.coerceIn(0f, 1f) }
                            .then(if (cards.open) Modifier.clearAndSetSemantics {} else Modifier),
                    ) {
                        SideSlider(
                            stage, shownPage, totalPages, strip, scrub,
                            stripProgress.takeIf { landing == null }, onLeft = sliderOnLeft, enabled = controls && !cards.open, back = back,
                            onBack = ::goBack,
                            onBounds = {
                                sliderBounds = it
                                stage.sliderAt = it
                            },
                            onJump = ::jump,
                        )
                    }
                }
                if (state.layout.smallPagesAtSide) {
                    StripPreview(stage, scrub, scrubHeld, sliderBounds, totalPages, sliderOnLeft, pictures)
                } else {
                    ScrubRow(
                        scrub, scrubHeld, totalPages, rtl, pictures,
                        Modifier.align(Alignment.BottomCenter).padding(bottom = CardMargin + RowHeight + ScrubRowGap),
                    )
                }
            }
            StageCardShade(cards)
            StageRow(
                stage, cards, glass,
                chapters = StageChapters(
                    previousName = state.chapters.previousName,
                    nextName = state.chapters.nextName,
                    hasPrevious = state.chapters.hasPrevious,
                    hasNext = state.chapters.hasNext,
                    onPrevious = actions.previousChapter,
                    onNext = actions.nextChapter,
                ),
                onChapterList = actions.openChapterList.takeIf { state.menu.chapterList },
                onSettings = actions.openSettings,
                page = shownPage, totalPages = totalPages, rtl = rtl, scrub = scrub,
                enabled = controls, hasSlider = !sideSlider, cardRoom = cardRoom.takeIf { cardBeside },
                back = back, onBack = ::goBack, onJump = { jump(it) },
            )
            StageCardHost(cards, glass, rest = resting)
        }
    }

    ReaderPageOverlays(
        state = landing?.let { state.copy(pages = state.pages.copy(current = it)) } ?: state,
        actions = actions.copy(goToPage = { jump(it) }, goToStripPlace = { page, share -> jump(page, share) }),
        glass = glass,
        light = light,
        overview = overview,
        capture = capture,
    )
}

/** Between the row and the small pages above it. */
private val ScrubRowGap = 20.dp

/** The small pictures of the open chapter. They go with it. */
@Composable
private fun rememberScrubPictures(chapter: Any?, strip: Boolean, pageProvider: (Int) -> ReaderPage?): ScrubPictures {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val pages by rememberUpdatedState(pageProvider)
    val pictures = remember(chapter, strip) {
        ScrubPictures(scope, { pages(it) }) { page -> if (strip) decodeStripPage(page) else decodePageThumb(context, page) }
    }
    DisposableEffect(pictures) { onDispose { pictures.forget() } }
    return pictures
}

/** The only thing on the page while reading: its number, if the reader wants one. */
@Composable
internal fun StagePageCounter(stage: ReaderStageState, readerState: StateFlow<ReaderViewModel.State>, hidden: Boolean, modifier: Modifier = Modifier) {
    val preferences = remember { Injekt.get<ReaderPreferences>() }
    val wanted by preferences.showPageNumber().collectAsState()
    if (!wanted || hidden) return
    val status by remember(readerState) { readerState.readerStatus() }.collectAsState(readerState.value.readerStatus())
    val count = readerPageCount(status.currentPage, status.totalPages) ?: return
    Box(
        modifier
            .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.displayCutout))
            .padding(bottom = 8.dp)
            .graphicsLayer { alpha = readingLeft(stage.progress.value) }
            .background(StageColor.copy(alpha = 0.58f), CircleShape)
            .padding(horizontal = 9.dp, vertical = 3.dp),
    ) {
        TsuzukiText(
            count,
            style = TsuzukiTheme.typography.caption2.copy(fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum"),
            color = Color.White,
        )
    }
}

/** The name of the chapter that is being opened, before the reader itself knows it. */
@Composable
fun rememberOpeningChapter(id: Long): String? {
    val name by produceState<String?>(null, id) { value = Injekt.get<GetChapter>().await(id)?.name }
    return name
}

/** "Ch. 105 Low Water": the number stands out by weight, and is said once. */
@Composable
private fun stageChapterName(name: String?, page: ReaderPage?): AnnotatedString {
    val pattern = stringResource(MR.strings.tsuzuki_ch_short)
    val number = page?.chapter?.chapter?.chapter_number?.toDouble()
    return remember(name, number, pattern) {
        val whole = name.orEmpty()
        // Floats carry 98.1 as 98.0999; two places are all a chapter number has.
        if (number == null) AnnotatedString(whole) else numberedTitle(ChapterLabel.splitNumber(whole, (number * 100).roundToInt() / 100.0, false), pattern)
    }
}

/** How much of the controls shows at [progress]: the page has to be out of the way before anything stands in its place. */
internal fun arrival(progress: Float): Float = ((progress - 0.25f) / 0.75f).coerceIn(0f, 1f)

/** How much of the reading page's own number shows. It is gone where [arrival] starts, so the page is never numbered twice. */
internal fun readingLeft(progress: Float): Float = (1f - progress / 0.25f).coerceIn(0f, 1f)

/** Comes in with the page's own motion, from [distance] dp outside. */
internal fun Modifier.arriving(stage: ReaderStageState, distance: Float, across: Boolean = false): Modifier = graphicsLayer {
    val p = stage.progress.value.coerceIn(0f, 1f)
    alpha = arrival(p)
    val away = (1f - p) * distance.dp.toPx()
    if (across) translationX = away else translationY = away
}

/** Where a page or a strip goes on behind the top line, it gets darker there, so the title stays readable. */
@Composable
private fun BoxScope.TopShade(stage: ReaderStageState) {
    Box(
        Modifier.matchParentSize().drawBehind {
            val shade = stage.topShade(this)
            if (shade == 0f) return@drawBehind
            val end = stage.topEdge - stage.origin.y + TopShadeSoft.toPx()
            drawRect(
                Brush.verticalGradient(*TopShadeColors, endY = end),
                size = Size(size.width, end),
                alpha = shade,
            )
        },
    )
}

/** So far below the top line its shade ends. */
internal val TopShadeSoft = 64.dp

/** How dense the shade is on its way from the upper edge to its end. */
private val TopShadeStops = listOf(0f to 0.96f, 0.4f to 0.9f, 0.65f to 0.62f, 0.85f to 0.18f, 1f to 0f)
private val TopShadeColors = Array(TopShadeStops.size) { TopShadeStops[it].let { (at, alpha) -> at to StageColor.copy(alpha = alpha) } }

/** The density of the shade at [at], 0 the upper edge and 1 its end. */
internal fun topShadeAlpha(at: Float): Float {
    val next = TopShadeStops.indexOfFirst { it.first > at }
    if (next <= 0) return if (next == 0) TopShadeStops.first().second else 0f
    val (from, dense) = TopShadeStops[next - 1]
    val (to, light) = TopShadeStops[next]
    return lerp(dense, light, (at - from) / (to - from))
}

/** How much of the shade there is: none where the page ends below the top line. */
internal fun ReaderStageState.topShade(density: Density): Float {
    val under = ((topEdge - origin.y - card(pose()).top) / with(density) { 16.dp.toPx() }).coerceIn(0f, 1f)
    return progress.value.coerceIn(0f, 1f) * under
}
