package dev.errnolink.tsuzuki.ui.details

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.designsystem.TsuzukiLayout
import dev.errnolink.tsuzuki.preference.DetailsHeader
import dev.errnolink.tsuzuki.preference.TsuzukiPreferences
import dev.errnolink.tsuzuki.ui.library.chosenValue
import dev.errnolink.tsuzuki.ui.motion.MangaHero
import tachiyomi.domain.manga.model.MangaCover
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

internal const val DefaultCoverRatio = 2f / 3f
private val BesideWordsMin = 112.dp
private val BesideCoverMin = 96.dp
private val BesideCoverMax = 280.dp
private const val CoverRatioMin = 0.3f
private const val CoverRatioMax = 3f
private const val CenteredMaxWidth = 0.70f
private const val CenteredMaxHeight = 0.92f
internal val ClassicCoverMaxWidth = 112.dp
private val ClassicCoverMaxHeight = 168.dp

internal fun detailsCoverRatio(known: Float?): Float =
    (known?.takeIf { it.isFinite() && it > 0f } ?: DefaultCoverRatio).coerceIn(CoverRatioMin, CoverRatioMax)

internal fun detailsCoverSize(ratio: Float, maxWidth: Dp, maxHeight: Dp): DpSize {
    val r = detailsCoverRatio(ratio)
    val width = minOf(maxWidth, maxHeight * r)
    return DpSize(width, width / r)
}

/** The cover beside the words: its share of the width, while the words keep a column they can use. */
internal fun besideCoverWidth(inner: Dp, fontScale: Float, share: Float = TsuzukiLayout.besideCoverShare, gap: Dp = TsuzukiLayout.besideGap): Dp {
    // Large text needs the width more than the cover does.
    val scale = fontScale.coerceAtLeast(1f)
    return minOf(inner * share / scale, inner - gap - BesideWordsMin * scale, BesideCoverMax).coerceAtLeast(BesideCoverMin)
}

internal fun knownCoverRatio(mangaId: Long): Float? =
    MangaCover.coverRatioMap[mangaId]?.takeIf { it.isFinite() && it > 0f }
        ?: MangaHero.source(mangaId)?.image?.takeIf { it.height > 0 }?.let { it.width.toFloat() / it.height }

/** The header the reader chose; the cover beside the words until then. */
@Composable
internal fun currentDetailsHeader(): DetailsHeader {
    val preference = remember { Injekt.get<TsuzukiPreferences>().detailsHeader() }
    val chosen by preference.chosenValue()
    return chosen ?: DetailsHeader.CLASSIC
}

@Composable
internal fun DetailsCoverSlot(
    centered: Boolean,
    ratio: Float,
    modifier: Modifier = Modifier,
    besideWidth: Dp = TsuzukiLayout.besideCover,
    content: @Composable (Modifier) -> Unit,
) {
    if (centered) {
        BoxWithConstraints(modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            content(Modifier.size(detailsCoverSize(ratio, maxWidth * CenteredMaxWidth, maxWidth * CenteredMaxHeight)))
        }
    } else {
        Box(modifier) {
            content(Modifier.size(detailsCoverSize(ratio, besideWidth, besideWidth * 1.5f)))
        }
    }
}
