package dev.errnolink.tsuzuki.ui.reader

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.designsystem.KasaneSprings
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.ui.reader.stage.ReaderStageState
import eu.kanade.tachiyomi.ui.reader.ReaderViewModel
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import kotlinx.coroutines.flow.StateFlow
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

internal const val ProgressLineTag = "progress line"

/** The filled part of the line, from its left end: a book read from the right fills from there. */
internal fun progressLineSpan(progress: Float, rtl: Boolean): ClosedFloatingPointRange<Float> {
    val p = progress.coerceIn(0f, 1f)
    return if (rtl) (1f - p)..1f else 0f..p
}

/** How far the chapter is, on the edge of the screen the reader chose, for as long as the controls are away. */
@Composable
internal fun BoxScope.ReaderProgressLine(
    readerState: StateFlow<ReaderViewModel.State>,
    stripProgress: StateFlow<WebtoonProgressState>?,
    rtl: Boolean,
    stage: ReaderStageState?,
) {
    val preferences = remember { Injekt.get<ReaderPreferences>() }
    val edge by preferences.progressLine().collectAsState()
    if (edge == ReaderPreferences.ProgressLine.OFF) return
    val fullscreen by preferences.fullscreen().collectAsState()
    val reduced = TsuzukiTheme.motion.reduced
    val status by remember(readerState) { readerState.readerStatus() }.collectAsState(readerState.value.readerStatus())
    val strip = stripProgress?.collectAsState()
    val target = if (status.totalPages > 0) status.currentPage.toFloat() / status.totalPages else 0f
    val turned = remember(status.chapterTitle) { Animatable(target) }
    LaunchedEffect(turned, target, reduced) { if (reduced) turned.snapTo(target) else turned.animateTo(target, KasaneSprings.spatialSoft(false)) }
    val fill = TsuzukiTheme.colors.accent
    Canvas(
        Modifier
            .align(if (edge == ReaderPreferences.ProgressLine.TOP) Alignment.TopCenter else Alignment.BottomCenter)
            // In full screen it lies on the very edge; with the system's bars it stands beside them.
            .then(if (fullscreen) Modifier else Modifier.windowInsetsPadding(WindowInsets.systemBarsIgnoringVisibility))
            .fillMaxWidth()
            .height(2.5.dp)
            .testTag(ProgressLineTag)
            // The controls bring their own slider: the line leaves with the page's step back.
            .graphicsLayer { alpha = 1f - ((stage?.progress?.value ?: 0f) * 2f).coerceIn(0f, 1f) },
    ) {
        val span = progressLineSpan(strip?.value?.progress ?: turned.value, rtl)
        // Seen on a white page and on a black one: dark enough that the pale fill stands out from it on white too.
        drawRect(Color.Black, alpha = 0.6f)
        drawRect(Color.White, alpha = 0.16f)
        drawRect(fill, Offset(span.start * size.width, 0f), Size((span.endInclusive - span.start) * size.width, size.height))
    }
}
