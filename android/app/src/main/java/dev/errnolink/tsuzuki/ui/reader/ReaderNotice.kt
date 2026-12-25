package dev.errnolink.tsuzuki.ui.reader

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.AccessibilityManager
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.designsystem.GlassContext
import dev.errnolink.tsuzuki.designsystem.GlassSurface
import dev.errnolink.tsuzuki.designsystem.LocalGlassFallbackAlpha
import dev.errnolink.tsuzuki.designsystem.TsuzukiText
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.designsystem.TsuzukiCorners
import kotlinx.coroutines.delay
import dev.icerock.moko.resources.StringResource
import tachiyomi.presentation.core.i18n.stringResource

/** One transient reader notice: [textRes] is shown as a pill; [id] makes repeats re-show. */
@androidx.compose.runtime.Immutable
data class ReaderNotice(val textRes: StringResource, val id: Long)

/** The notice lies on the page itself, so its glass stays clear even without a blur. */
private const val NoticeGlassAlpha = 0.72f
private const val NoticeHoldMillis = 1600L

/**
 * How long a notice stays: what the reader set in the system as "Time to take action", which Android has since
 * version 10. Never shorter than [NoticeHoldMillis], and just that where the system has nothing to say.
 */
internal fun noticeHoldMillis(system: AccessibilityManager?): Long =
    system?.calculateRecommendedTimeoutMillis(NoticeHoldMillis, containsText = true)
        ?.coerceAtLeast(NoticeHoldMillis)
        ?: NoticeHoldMillis

/**
 * The reading-mode / orientation / quick-toggle notice, in-app: a small glass pill under the top
 * row, never over the page slider. It replaces
 * the platform toast, which sat on the scrubber capsule and read as a blank dark pill at rest.
 */
@Composable
fun ReaderNotice(
    notice: ReaderNotice?,
    glass: GlassContext?,
    onConsumed: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var shown by remember { mutableStateOf<ReaderNotice?>(null) }
    val reveal = remember { Animatable(0f) }
    val reduced = dev.errnolink.tsuzuki.designsystem.TsuzukiTheme.motion.reduced
    val system = LocalAccessibilityManager.current
    LaunchedEffect(notice?.id) {
        val current = notice ?: return@LaunchedEffect
        shown = current
        reveal.animateTo(
            1f,
            if (reduced) snap() else tween(dev.errnolink.tsuzuki.designsystem.M3Motion.Short4),
        )
        delay(noticeHoldMillis(system))
        reveal.animateTo(
            0f,
            if (reduced) snap() else tween(dev.errnolink.tsuzuki.designsystem.M3Motion.Medium1),
        )
        shown = null
        onConsumed()
    }
    val current = shown ?: return
    CompositionLocalProvider(LocalGlassFallbackAlpha provides NoticeGlassAlpha) {
        Box(modifier.graphicsLayer {
            alpha = reveal.value
            translationY = if (reduced) 0f else (1f - reveal.value) * 6.dp.toPx()
        }) {
            GlassSurface(glass, shape = RoundedCornerShape(TsuzukiCorners.capsulePercent)) {
                TsuzukiText(
                    stringResource(current.textRes),
                    Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                    TsuzukiTheme.typography.footnote,
                    color = TsuzukiTheme.colors.text,
                )
            }
        }
    }
}
