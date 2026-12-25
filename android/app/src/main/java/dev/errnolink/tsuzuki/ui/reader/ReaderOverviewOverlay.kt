package dev.errnolink.tsuzuki.ui.reader

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.absolutePadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.core.view.WindowCompat
import dev.errnolink.tsuzuki.designsystem.GlassContext
import dev.errnolink.tsuzuki.designsystem.GlassMaterial
import dev.errnolink.tsuzuki.designsystem.GlassSurface
import dev.errnolink.tsuzuki.designsystem.KasaneSprings
import dev.errnolink.tsuzuki.designsystem.M3Motion
import dev.errnolink.tsuzuki.designsystem.MaterialSymbols
import dev.errnolink.tsuzuki.designsystem.TsuzukiText
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.designsystem.glassSource
import dev.errnolink.tsuzuki.designsystem.rememberGlassContext
import dev.errnolink.tsuzuki.ui.details.ChapterLabel
import dev.errnolink.tsuzuki.ui.reader.overview.OverviewRoom
import dev.errnolink.tsuzuki.ui.reader.overview.PageGapX
import dev.errnolink.tsuzuki.ui.reader.overview.PageGapY
import dev.errnolink.tsuzuki.ui.reader.overview.PageTile
import dev.errnolink.tsuzuki.ui.reader.overview.PageTiles
import dev.errnolink.tsuzuki.ui.reader.overview.StripOverview
import dev.errnolink.tsuzuki.ui.reader.overview.StripReader
import dev.errnolink.tsuzuki.ui.reader.overview.pageColumns
import dev.errnolink.tsuzuki.ui.reader.overview.pageTileHeight
import dev.errnolink.tsuzuki.ui.reader.overview.stripNow
import dev.errnolink.tsuzuki.ui.reader.stage.ScrubPictures
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import kotlinx.coroutines.flow.distinctUntilChanged
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import java.text.NumberFormat
import kotlin.math.roundToInt

/**
 * The whole chapter at a glance: its pages in the order they are read in, or, with a [strip], one tile for each
 * screenful of it. It opens at the place being read. A tap goes there; closing it changes nothing.
 */
@Composable
internal fun ReaderOverviewOverlay(
    visible: Boolean,
    chapterTitle: String?,
    currentPage: Int,
    totalPages: Int,
    isRtl: Boolean,
    prevChapterShortName: String?,
    nextChapterShortName: String?,
    enabledPrevious: Boolean,
    enabledNext: Boolean,
    onPreviousChapter: () -> Unit,
    onNextChapter: () -> Unit,
    onSelectPage: (Int) -> Unit,
    onDismiss: () -> Unit,
    pageProvider: (Int) -> ReaderPage?,
    modifier: Modifier = Modifier,
    /** Set while the reader shows a long strip. */
    strip: StripReader? = null,
    onSelectPlace: (page: Int, share: Float) -> Unit = { page, _ -> onSelectPage(page) },
) {
    BackHandler(enabled = visible, onBack = onDismiss)
    val reduced = TsuzukiTheme.motion.reduced
    AnimatedVisibility(
        visible = visible,
        enter = if (reduced) {
            fadeIn(M3Motion.reducedFade())
        } else {
            fadeIn(tween(M3Motion.Short4)) + scaleIn(KasaneSprings.nav(reduced), 0.93f, TransformOrigin(0.5f, 1f))
        },
        exit = if (reduced) {
            fadeOut(M3Motion.reducedFade())
        } else {
            fadeOut(tween(M3Motion.Short3)) + scaleOut(KasaneSprings.fastSpatial(reduced), 0.95f, TransformOrigin(0.5f, 1f))
        },
        modifier = modifier.fillMaxSize(),
    ) {
        val dark = isSystemInDarkTheme()
        if (visible) BarsOnOverview(dark)
        // The stage under it is dark in both themes; this is a page of the app.
        ReaderChromeTheme(canvasDark = dark) {
            val colors = TsuzukiTheme.colors
            val glass = rememberGlassContext()
            val density = LocalDensity.current
            val direction = LocalLayoutDirection.current
            val insets = WindowInsets.systemBarsIgnoringVisibility.union(WindowInsets.displayCutout)
            val leftEdge = with(density) { insets.getLeft(this, direction).toDp() } + Margin
            val rightEdge = with(density) { insets.getRight(this, direction).toDp() } + Margin
            var progress by remember(chapterTitle) { mutableFloatStateOf(0f) }
            BoxWithConstraints(
                Modifier
                    .fillMaxSize()
                    .background(colors.background)
                    // What is not a button here must not reach the reader behind it.
                    .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } },
            ) {
                val whole = Size(constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat())
                val low = maxHeight < 480.dp
                val headerTop = with(density) { insets.getTop(this).toDp() } + if (low) 8.dp else 14.dp
                val headerHeight = headerHeight()
                val top = headerTop + headerHeight + if (low) 12.dp else 22.dp
                val footerBottom = with(density) { insets.getBottom(this).toDp() } + if (low) 4.dp else 8.dp
                val bottom = footerBottom + FooterHeight + 20.dp
                val width = maxWidth - leftEdge - rightEdge
                val wide = maxWidth >= 600.dp && !low

                Box(Modifier.fillMaxSize().glassSource(glass).background(colors.background)) {
                    if (strip == null) {
                        PageGrid(
                            currentPage, totalPages, isRtl, pageProvider,
                            columns = pageColumns(width, if (wide) 152.dp else 116.dp),
                            padding = PaddingValues.Absolute(leftEdge, top, rightEdge, bottom),
                            onSelect = { page ->
                                onSelectPage(page)
                                onDismiss()
                            },
                        )
                    } else {
                        val measure = strip.measure
                        val chapter = pageProvider(0)?.chapter?.chapter?.id
                        // Taken once: the overview shows where the reader stood when it was opened.
                        val now = remember(chapter, totalPages, measure) { measure?.let { stripNow(strip, it, totalPages, currentPage) } }
                        if (measure != null && now != null) {
                            // A screen on its side makes low tiles, so they may be wider.
                            val tile = if (measure.width > measure.height) 210.dp else if (wide) 152.dp else 116.dp
                            val room = with(density) {
                                OverviewRoom(
                                    whole, leftEdge.toPx(), width.toPx(),
                                    top.toPx(), bottom.toPx(), pageColumns(width, tile), PageGapX.toPx(), PageGapY.toPx(),
                                )
                            }
                            StripOverview(
                                strip, measure, now, room, pageProvider,
                                onProgress = { progress = it },
                                onSelect = { page, share ->
                                    onSelectPlace(page, share)
                                    onDismiss()
                                },
                                onDismiss = onDismiss,
                            )
                        }
                    }
                }
                val percent = remember { NumberFormat.getPercentInstance() }
                OverviewHeader(
                    glass, chapterTitle, pageProvider(0)?.chapter?.chapter?.chapter_number?.toDouble(),
                    place = if (strip != null) percent.format(progress.toDouble()) else stringResource(MR.strings.tsuzuki_reader_n_of_m, currentPage, totalPages),
                    height = headerHeight,
                    fade = if (low) 6.dp else 16.dp,
                    padding = PaddingValues.Absolute(leftEdge, headerTop, rightEdge, 0.dp),
                    onDismiss = onDismiss,
                )
                ChapterButtons(
                    glass, isRtl, prevChapterShortName, nextChapterShortName, enabledPrevious, enabledNext,
                    onPreviousChapter = { onPreviousChapter(); onDismiss() },
                    onNextChapter = { onNextChapter(); onDismiss() },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .absolutePadding(left = leftEdge, right = rightEdge, bottom = footerBottom),
                )
            }
        }
    }
}

/** Dark icons over a light overview, and the reader's own again once it is gone. */
@Composable
private fun BarsOnOverview(dark: Boolean) {
    val view = LocalView.current
    DisposableEffect(view, dark) {
        val bars = (view.context as? Activity)?.window?.let { WindowCompat.getInsetsController(it, view) }
        val status = bars?.isAppearanceLightStatusBars
        val navigation = bars?.isAppearanceLightNavigationBars
        bars?.isAppearanceLightStatusBars = !dark
        bars?.isAppearanceLightNavigationBars = !dark
        onDispose {
            if (status != null) bars.isAppearanceLightStatusBars = status
            if (navigation != null) bars.isAppearanceLightNavigationBars = navigation
        }
    }
}

/** The pages of a chapter, the one being read with a ring. */
@Composable
private fun PageGrid(
    currentPage: Int,
    totalPages: Int,
    isRtl: Boolean,
    pageProvider: (Int) -> ReaderPage?,
    columns: Int,
    padding: PaddingValues,
    onSelect: (Int) -> Unit,
) {
    val context = LocalContext.current
    val colors = TsuzukiTheme.colors
    val density = LocalDensity.current
    val pages by rememberUpdatedState(pageProvider)
    val scope = rememberCoroutineScope()
    val chapter = pageProvider(0)?.chapter
    val pictures = remember(chapter) {
        ScrubPictures(scope, { pages(it) }) { page -> decodePageThumb(context, page, targetMaxPx = 420, cropTallTop = true) }
    }
    DisposableEffect(pictures) { onDispose { pictures.forget() } }
    BoxWithConstraints {
        val left = padding.calculateLeftPadding(LayoutDirection.Ltr)
        val right = padding.calculateRightPadding(LayoutDirection.Ltr)
        val cell = (maxWidth - left - right - PageGapX * (columns - 1)) / columns
        val row = pageTileHeight(cell)
        // The page being read stands in the middle of the first look, with what came before it above.
        val above = with(density) { ((maxHeight - padding.calculateTopPadding() - padding.calculateBottomPadding() - row) / 2).roundToPx() }
        val grid = remember(chapter, columns) { LazyGridState((currentPage - 1).coerceAtLeast(0), -above.coerceAtLeast(0)) }
        LaunchedEffect(pictures, grid, totalPages, columns, currentPage) {
            snapshotFlow { grid.layoutInfo.visibleItemsInfo.mapNotNull { it.key as? Int } }.distinctUntilChanged().collect { seen ->
                // What is on the screen, the page being read before the others, and then the row that comes next.
                val after = seen.lastOrNull()?.let { last -> (last + 1..last + columns).filter { it < totalPages } }.orEmpty()
                pictures.show(seen.sortedBy { it != currentPage - 1 } + after)
            }
        }
        // The pages stand in the order they are read in, whatever direction the app's language has.
        CompositionLocalProvider(LocalLayoutDirection provides if (isRtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
            PageTiles(totalPages, columns, padding, grid) { index ->
                val picture = pictures[index]
                PageTile(index, picture?.let { it.width / it.height.toFloat() }, { onSelect(index) }, current = index + 1 == currentPage) {
                    if (picture != null) {
                        Image(picture, stringResource(MR.strings.tsuzuki_page_n, index + 1), Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
                    }
                }
            }
        }
    }
}

@Composable
private fun headerHeight(): Dp = with(LocalDensity.current) {
    val type = TsuzukiTheme.typography
    max(48.dp, type.headline.lineHeight.toDp() + type.footnote.lineHeight.toDp())
}

/** The way out, the chapter, and how far it is read. The page goes on behind it and fades out there. */
@Composable
private fun OverviewHeader(
    glass: GlassContext,
    name: String?,
    number: Double?,
    place: String,
    height: Dp,
    fade: Dp,
    padding: PaddingValues,
    onDismiss: () -> Unit,
) {
    val colors = TsuzukiTheme.colors
    val pattern = stringResource(MR.strings.tsuzuki_ch_short)
    // Floats carry 98.1 as 98.0999; two places are all a chapter number has.
    val chapter = remember(name, number) { ChapterLabel.splitNumber(name.orEmpty(), if (number == null) -1.0 else (number * 100).roundToInt() / 100.0, false) }
    val title = chapter.number?.let { pattern.format(it) } ?: chapter.name.orEmpty()
    val detail = chapter.name.takeIf { chapter.number != null }
    Box(
        Modifier
            .fillMaxWidth()
            .drawBehind {
                val end = size.height
                // Even behind the words; only the strip under them fades.
                val words = (end - fade.toPx()) / end
                drawRect(Brush.verticalGradient(0f to colors.background, words to colors.background.copy(alpha = 0.94f), 1f to colors.background.copy(alpha = 0f), endY = end))
            }
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } } }
            .padding(padding)
            .padding(bottom = fade),
    ) {
        Row(Modifier.fillMaxWidth().height(height), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            GlassSurface(glass, Modifier.size(48.dp), shape = CircleShape, material = GlassMaterial.Dense) {
                Box(Modifier.fillMaxSize().clip(CircleShape).clickable(role = Role.Button, onClick = onDismiss), contentAlignment = Alignment.Center) {
                    Icon(MaterialSymbols.Close, stringResource(MR.strings.action_close), Modifier.size(24.dp), tint = colors.text)
                }
            }
            Column(Modifier.weight(1f)) {
                TsuzukiText(title, style = TsuzukiTheme.typography.headline.copy(fontWeight = FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (detail != null) {
                    TsuzukiText(detail, style = TsuzukiTheme.typography.footnote, color = colors.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            TsuzukiText(place, style = TsuzukiTheme.typography.callout.copy(fontFeatureSettings = "tnum"), color = colors.secondary, maxLines = 1)
        }
    }
}

/** The chapters on both sides, each on the side it lies on, as one joined pill. */
@Composable
private fun ChapterButtons(
    glass: GlassContext,
    isRtl: Boolean,
    previousName: String?,
    nextName: String?,
    hasPrevious: Boolean,
    hasNext: Boolean,
    onPreviousChapter: () -> Unit,
    onNextChapter: () -> Unit,
    modifier: Modifier,
) {
    val previous = previousName ?: stringResource(MR.strings.action_previous_chapter)
    val next = nextName ?: stringResource(MR.strings.action_next_chapter)
    val outer = FooterHeight / 2
    val inner = 8.dp
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(modifier.widthIn(max = 520.dp).fillMaxWidth().height(FooterHeight), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            val left = resolveLeftArrow(isRtl, hasPrevious, hasNext, previous, next)
            val right = resolveRightArrow(isRtl, hasPrevious, hasNext, previous, next)
            GlassSurface(glass, Modifier.weight(1f), shape = remember { RoundedCornerShape(outer, inner, inner, outer) }, material = GlassMaterial.Dense) {
                ChapterButton(left, atRight = false) { if (left.isNext) onNextChapter() else onPreviousChapter() }
            }
            GlassSurface(glass, Modifier.weight(1f), shape = remember { RoundedCornerShape(inner, outer, outer, inner) }, material = GlassMaterial.Dense) {
                ChapterButton(right, atRight = true) { if (right.isNext) onNextChapter() else onPreviousChapter() }
            }
        }
    }
}

@Composable
private fun BoxScope.ChapterButton(arrow: ReaderArrowConfig, atRight: Boolean, onClick: () -> Unit) {
    val ink = if (arrow.enabled) TsuzukiTheme.colors.text else TsuzukiTheme.colors.text.copy(alpha = 0.32f)
    Row(
        Modifier.fillMaxSize().heightIn(min = 48.dp).clickable(enabled = arrow.enabled, role = Role.Button, onClick = onClick).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
    ) {
        val icon: @Composable (ImageVector) -> Unit = { Icon(it, null, Modifier.size(24.dp), tint = ink) }
        if (!atRight) icon(MaterialSymbols.ArrowLeft)
        TsuzukiText(
            arrow.contentDescription,
            Modifier.weight(1f, fill = false),
            style = TsuzukiTheme.typography.callout.copy(fontWeight = FontWeight.SemiBold),
            color = ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (atRight) icon(MaterialSymbols.ArrowRight)
    }
}

private val Margin = 16.dp
private val FooterHeight = 56.dp
