package dev.errnolink.tsuzuki.ui.reader.viewer

import androidx.compose.ui.graphics.toArgb
import coil3.request.ImageRequest
import coil3.request.transformations
import coil3.transform.Transformation
import dev.errnolink.tsuzuki.reader.engine.decode.ColorEInk16Bit
import dev.errnolink.tsuzuki.reader.engine.decode.CropBordersTransformation
import dev.errnolink.tsuzuki.reader.engine.decode.RotateWidePageTransformation
import dev.errnolink.tsuzuki.reader.engine.decode.SmartBackground
import dev.errnolink.tsuzuki.reader.engine.decode.SplitDoublePageVerticalTransformation
import dev.errnolink.tsuzuki.reader.engine.decode.WidePageCenterMarginTransformation
import dev.errnolink.tsuzuki.reader.engine.decode.edgeShade
import dev.errnolink.tsuzuki.reader.engine.model.ReaderPicture
import dev.errnolink.tsuzuki.reader.engine.model.ReaderUiItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/*
 * What is done to a page before it is drawn. The viewers and the memory warm-up both ask here: Coil
 * keeps a transformed page under a key of its own, so a page warmed any other way is decoded twice.
 */

internal fun singlePageTransformations(
    config: PagerViewerConfigUiModel,
    rotateWide: Boolean,
): List<Transformation> = buildList {
    if (config.cropBorders) add(CropBordersTransformation(cropTopBottom = true))
    if (rotateWide) {
        add(RotateWidePageTransformation(rotateWide = true, reverse = config.doublePageRotateReverse))
    } else if ((config.centerMarginType and 2) != 0 && !config.cropBorders) {
        add(WidePageCenterMarginTransformation(marginPx = 48, gutterColor = config.backgroundColor.toArgb()))
    }
    if (config.eInkMode) add(ColorEInk16Bit())
}

internal fun pagePairTransformations(config: PagerViewerConfigUiModel): List<Transformation> = buildList {
    if (config.cropBorders) add(CropBordersTransformation(cropTopBottom = true))
    if (config.eInkMode) add(ColorEInk16Bit())
}

internal fun pageHalfTransformations(config: PagerViewerConfigUiModel): List<Transformation> =
    if (config.eInkMode) listOf(ColorEInk16Bit()) else emptyList()

internal fun webtoonTransformations(
    isSlice: Boolean,
    cropBorders: Boolean,
    eInkMode: Boolean,
    dualPageSplit: Boolean,
    dualPageInvert: Boolean,
    dualPageRotate: Boolean,
    dualPageRotateReverse: Boolean,
): List<Transformation> = buildList {
    // A slice is never cropped or turned on its own: it has to fit the slices around it.
    if (!isSlice) {
        if (cropBorders) add(CropBordersTransformation(cropTopBottom = false))
        if (dualPageRotate) {
            add(RotateWidePageTransformation(rotateWide = true, reverse = dualPageRotateReverse))
        } else if (dualPageSplit) {
            add(SplitDoublePageVerticalTransformation(invert = dualPageInvert))
        }
    }
    if (eInkMode) add(ColorEInk16Bit())
}

/** What [PagerPageItem] will do to [item] in a viewport of the given size. */
internal fun pagerItemTransformations(
    item: ReaderUiItem,
    config: PagerViewerConfigUiModel,
    viewportWidth: Float,
    viewportHeight: Float,
): List<Transformation> =
    when {
        item is ReaderUiItem.Page && item.extraPage != null -> pagePairTransformations(config)
        item is ReaderUiItem.Page && item.page.firstHalf != null -> pageHalfTransformations(config)
        else ->
            singlePageTransformations(
                config,
                RotateWidePageTransformation.shouldRotateForViewport(
                    rotateWide = config.doublePageRotate,
                    viewportWidth = viewportWidth,
                    viewportHeight = viewportHeight,
                ),
            )
    }

/** What [WebtoonPageItem] will do to [item]. */
internal fun webtoonItemTransformations(
    isSlice: Boolean,
    config: WebtoonViewerConfigUiModel,
): List<Transformation> =
    webtoonTransformations(
        isSlice = isSlice,
        cropBorders = config.cropBorders,
        eInkMode = config.eInkMode,
        dualPageSplit = config.dualPageSplit,
        dualPageInvert = config.dualPageInvert,
        dualPageRotate = config.dualPageRotate,
        dualPageRotateReverse = config.dualPageRotateReverse,
    )

internal fun ImageRequest.Builder.pageTransformations(list: List<Transformation>): ImageRequest.Builder =
    if (list.isEmpty()) this else transformations(list)

/** Names what [ImageRequest] draws, for [SmartBackground.variant]. */
internal fun ImageRequest.pictureVariant(): String = transformations.joinToString("|") { it.cacheKey }

/** The background for a picture seen before, or null when its pixels have to be looked at. */
internal fun ReaderPicture.knownBackground(variant: String): SmartBackground? =
    smartBackground?.takeIf { it.variant == variant }

internal suspend fun ReaderPicture.findBackground(variant: String, bitmap: android.graphics.Bitmap): SmartBackground? =
    knownBackground(variant)
        ?: withContext(Dispatchers.Default) { edgeShade(bitmap) }
            ?.let { SmartBackground(variant, it) }
            ?.also { smartBackground = it }
