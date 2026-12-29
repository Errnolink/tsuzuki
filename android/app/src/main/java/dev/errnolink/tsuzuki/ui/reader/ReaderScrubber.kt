package dev.errnolink.tsuzuki.ui.reader

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect as AndroidRect
import android.os.Build
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import dev.errnolink.tsuzuki.reader.engine.GlLimits
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tachiyomi.decoder.ImageDecoder

/**
 * Decodes a small thumbnail from a page whose image is already loaded locally (the reader stream
 * reads the cached bytes; this never starts a network load). Null when the page is not ready or
 * the decode fails — callers fall back to clean page numbers or placeholders.
 */
internal suspend fun decodePageThumb(
    context: Context,
    readerPage: ReaderPage?,
    targetMaxPx: Int = 400,
    cropTallTop: Boolean = true,
): ImageBitmap? = withContext(Dispatchers.IO) {
    decodePageSoftwareBitmap(readerPage, targetMaxPx, cropTallTop)?.asImageBitmap()
}

/** A whole page of a long strip, small enough to keep a few: the preview cuts its own screen out of it. */
internal suspend fun decodeStripPage(readerPage: ReaderPage?): ImageBitmap? = withContext(Dispatchers.IO) {
    decodePageSoftwareBitmap(readerPage, targetMaxPx = 480, maxHeightPx = GlLimits.maxCanvasTextureSize)?.asImageBitmap()
}

/**
 * Decodes a software `ARGB_8888` bitmap from a ready [ReaderPage]'s cached stream on `Dispatchers.IO`
 * (never triggers network fetches). Supports both standard image codecs and `tachiyomi.decoder.ImageDecoder`
 * (AVIF/HEIF/JXL) and ensures no `Bitmap.Config.HARDWARE` instance is returned. When [cropTallTop]
 * is enabled, long Webtoon strips are sliced to their top frame via `BitmapRegionDecoder` so grid
 * thumbnails remain crisp instead of blurry low-res slivers.
 */
internal suspend fun decodePageSoftwareBitmap(
    readerPage: ReaderPage?,
    targetMaxPx: Int = 2048,
    cropTallTop: Boolean = false,
    maxHeightPx: Int = if (targetMaxPx < 1024) 2400 else 0,
): Bitmap? = withContext(Dispatchers.IO) {
    readerPage ?: return@withContext null
    if (readerPage.statusFlow.value !is Page.State.Ready) return@withContext null
    val streamFn = readerPage.stream ?: return@withContext null
    runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        streamFn().use { source -> BitmapFactory.decodeStream(source, null, bounds) }
        val region = if (cropTallTop) computeTallThumbRegion(bounds.outWidth, bounds.outHeight) else null
        val sample = if (region != null) {
            computeThumbSampleSize(region.width, region.height, targetWidthPx = targetMaxPx, maxHeightPx = maxHeightPx)
        } else {
            computeThumbSampleSize(bounds.outWidth, bounds.outHeight, targetWidthPx = targetMaxPx, maxHeightPx = maxHeightPx)
        }
        val raw: Bitmap = if (bounds.outWidth > 0 && bounds.outHeight > 0) {
            val options = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val regionDecoded = if (region != null) {
                runCatching {
                    streamFn().use { source ->
                        val regionDecoder = if (Build.VERSION.SDK_INT >= 31) {
                            BitmapRegionDecoder.newInstance(source)
                        } else {
                            @Suppress("DEPRECATION")
                            BitmapRegionDecoder.newInstance(source, false)
                        } ?: return@runCatching null
                        try {
                            regionDecoder.decodeRegion(
                                AndroidRect(region.x, region.y, region.x + region.width, region.y + region.height),
                                options,
                            )
                        } finally {
                            regionDecoder.recycle()
                        }
                    }
                }.getOrNull()
            } else {
                null
            }
            regionDecoded ?: streamFn().use { source ->
                if (region != null) {
                    options.inSampleSize = computeThumbSampleSize(bounds.outWidth, bounds.outHeight, targetMaxPx, maxHeightPx)
                }
                BitmapFactory.decodeStream(source, null, options)
            }
        } else {
            streamFn().use { source ->
                val decoder = ImageDecoder.newInstance(source) ?: return@use null
                try {
                    val decSample = computeThumbSampleSize(
                        outWidth = decoder.width,
                        outHeight = decoder.height,
                        targetWidthPx = targetMaxPx,
                        maxHeightPx = maxHeightPx,
                    )
                    decoder.decode(sampleSize = decSample)
                } finally {
                    decoder.recycle()
                }
            }
        } ?: return@runCatching null
        val croppedRaw = if (cropTallTop) {
            val cropBounds = computeTallThumbRegion(raw.width, raw.height)
            if (cropBounds != null && cropBounds.height < raw.height) {
                try {
                    Bitmap.createBitmap(raw, cropBounds.x, cropBounds.y, cropBounds.width, cropBounds.height)
                } finally {
                    if (!raw.isRecycled) raw.recycle()
                }
            } else {
                raw
            }
        } else {
            raw
        }
        if (croppedRaw.config == Bitmap.Config.HARDWARE) {
            try {
                croppedRaw.copy(Bitmap.Config.ARGB_8888, false)
            } finally {
                if (!croppedRaw.isRecycled) croppedRaw.recycle()
            }
        } else {
            croppedRaw
        }
    }.getOrNull()
}
