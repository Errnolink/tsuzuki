package dev.errnolink.tsuzuki.ui.reader.stage

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import dev.errnolink.tsuzuki.designsystem.KasaneSprings
import dev.errnolink.tsuzuki.designsystem.TsuzukiText
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign

/** The place under the finger while a slider is held: shared by the slider and what it shows. */
@Stable
internal class StageScrub {
    var held by mutableStateOf(false)
        private set

    /** The place, counted in pages from 0. A long strip can stand between two. */
    var at by mutableFloatStateOf(0f)
        private set

    fun hold(at: Float) {
        this.at = at
        held = true
    }

    fun release() { held = false }
}

/** 1 while a slider is held; the page behind goes dark with it. */
@Composable
internal fun StageScrub.heldProgress(): State<Float> =
    animateFloatAsState(if (held) 1f else 0f, KasaneSprings.settle(TsuzukiTheme.motion.reduced), label = "Scrub held")

/** The page steps out of the light, so only the small pages count. */
@Composable
internal fun BoxScope.ScrubDim(held: State<Float>) {
    Box(Modifier.matchParentSize().drawBehind { drawRect(StageColor, alpha = 0.68f * held.value.coerceIn(0f, 1f)) })
}

internal val ScrubPageWidth = 124.dp
internal val ScrubPageHeight = 180.dp
private const val ScrubNeighbourScale = 0.65f
private val ScrubGap = 9.dp

/**
 * How far from the middle the page that is [away] pages off stands, in px. Every gap is the same:
 * the page in the middle is wider, so its neighbours start further out.
 */
internal fun scrubRowOffset(away: Float, middle: Float, neighbour: Float, gap: Float): Float {
    val steps = abs(away)
    return sign(away) * (minOf(steps, 1f) * ((middle + neighbour) / 2f + gap) + (steps - 1f).coerceAtLeast(0f) * (neighbour + gap))
}

/** The pages around the one under the finger, side by side, with its number above it. */
@Composable
internal fun ScrubRow(
    scrub: StageScrub,
    held: State<Float>,
    totalPages: Int,
    rtl: Boolean,
    pictures: ScrubPictures,
    modifier: Modifier = Modifier,
) {
    val shown by remember(held) { derivedStateOf { held.value > 0.01f } }
    if (!shown) return
    val target by remember(scrub, totalPages) { derivedStateOf { scrub.at.roundToInt().coerceIn(0, (totalPages - 1).coerceAtLeast(0)) } }
    // The row goes from page to page, so whenever the finger rests the pages stand in line.
    val centre = animateFloatAsState(target.toFloat(), if (TsuzukiTheme.motion.reduced) snap() else spring(1f, 900f), label = "Scrub row")
    Column(
        modifier
            .fillMaxWidth()
            .graphicsLayer {
                val p = held.value.coerceIn(0f, 1f)
                alpha = p
                translationY = (1f - p) * 16.dp.toPx()
            }
            .clearAndSetSemantics {},
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        TsuzukiText(
            (target + 1).toString(),
            Modifier.padding(bottom = 8.dp),
            style = TsuzukiTheme.typography.title2.copy(fontWeight = FontWeight.Bold, fontFeatureSettings = "tnum"),
            maxLines = 1,
        )
        BoxWithConstraints(Modifier.fillMaxWidth().height(ScrubPageHeight), contentAlignment = Alignment.Center) {
            val side = (maxWidth / (ScrubPageWidth * ScrubNeighbourScale + ScrubGap) / 2f).toInt() + 1
            val first = (target - side).coerceAtLeast(0)
            val last = (target + side).coerceAtMost(totalPages - 1)
            LaunchedEffect(pictures, target, side) { pictures.show(nearestFirst(target, side, totalPages)) }
            DisposableEffect(pictures) { onDispose { pictures.rest() } }
            for (index in first..last) key(index) {
                ScrubPage(index, { (index - centre.value) * if (rtl) -1f else 1f }, pictures)
            }
        }
    }
}

@Composable
private fun ScrubPage(index: Int, away: () -> Float, pictures: ScrubPictures) {
    val picture = pictures[index]
    Box(
        Modifier
            .size(ScrubPageWidth, ScrubPageHeight)
            .graphicsLayer {
                val off = away()
                val near = abs(off).coerceAtMost(1f)
                val small = ScrubPageWidth.toPx() * ScrubNeighbourScale
                translationX = scrubRowOffset(off, ScrubPageWidth.toPx(), small, ScrubGap.toPx())
                val scale = lerp(1f, ScrubNeighbourScale, near)
                scaleX = scale
                scaleY = scale
                alpha = lerp(1f, 0.5f, near)
            }
            .background(TsuzukiTheme.colors.elevated),
        contentAlignment = Alignment.Center,
    ) {
        // The number stands in until the picture comes up over it.
        TsuzukiText(
            (index + 1).toString(),
            style = TsuzukiTheme.typography.title1.copy(fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum"),
            color = TsuzukiTheme.colors.secondary,
            maxLines = 1,
        )
        val shown by animateFloatAsState(if (picture != null) 1f else 0f, KasaneSprings.effects(), label = "Scrub picture")
        if (picture != null) {
            Image(picture, null, Modifier.fillMaxSize().graphicsLayer { alpha = shown }, alignment = Alignment.TopCenter, contentScale = ContentScale.Crop)
        }
        Box(
            Modifier
                .matchParentSize()
                .graphicsLayer { alpha = 1f - abs(away()).coerceAtMost(1f) }
                .border(2.5.dp, Color.White),
        )
    }
}
