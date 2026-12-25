// Adapted from Neko (nekomangaorg/Neko, Apache-2.0): org/nekomanga/presentation/screens/reader/viewer/ReaderPageImageSource.kt (Neko #3491)
package dev.errnolink.tsuzuki.ui.reader.viewer

import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Size
import coil3.BitmapImage
import coil3.Image
import coil3.ImageLoader
import coil3.compose.asPainter
import coil3.decode.DataSource
import coil3.memory.MemoryCache
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.transformations
import coil3.request.transitionFactory
import coil3.transition.CrossfadeTransition
import dev.errnolink.tsuzuki.reader.engine.model.ReaderPage
import dev.errnolink.tsuzuki.reader.engine.model.ReaderPageSplit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.flow.Flow
import me.saket.telephoto.zoomable.ZoomableImageSource
import me.saket.telephoto.zoomable.ZoomableImageSource.PainterDelegate
import me.saket.telephoto.zoomable.ZoomableImageSource.ResolveResult

/**
 * Loads a reader page for `ZoomableImage` with a single request.
 *
 * telephoto's Coil source loads the image a second time, skipping the memory cache, whenever it
 * cannot sub-sample the result. A ReaderPage never has a file or disk cache entry to sub-sample, so
 * with that source every page loads twice and a memory cache hit still ends in a fresh decode.
 *
 * This source runs the request as built, so the request must set its own size limits. When the
 * bitmap is already warmed in Coil's memory cache, it resolves synchronously on the first frame
 * with zero crossfade so page turns never flash blank.
 */
class ReaderPageImageSource(
    private val request: ImageRequest,
    private val imageLoader: ImageLoader,
    private val onBitmapLoaded: ((Bitmap) -> Unit)? = null,
    /** Whether a small picture of the page is on the screen already. Then the page takes its place at once. */
    private val standsIn: () -> Boolean = { false },
) : ZoomableImageSource {

    @Composable
    override fun resolve(canvasSize: Flow<Size>): ResolveResult {
        val cachedHit = remember(request, imageLoader) { peekMemoryCache(imageLoader, request) }
        if (cachedHit != null) {
            // The request does not run, so its listener is told here: the pager finds wide pages
            // and clears old errors there.
            LaunchedEffect(cachedHit) {
                request.listener?.onSuccess(request, cachedHit.asResult(request))
            }
            LaunchedEffect(cachedHit, onBitmapLoaded) {
                cachedHit.bitmap?.let { onBitmapLoaded?.invoke(it) }
            }
            return cachedHit.result
        }
        return produceState(ResolveResult(delegate = null), request, imageLoader) {
                val loaded = loadReaderPageImage(imageLoader, request, onBitmapLoaded)
                value = if (standsIn()) ResolveResult(loaded.delegate, crossfadeDuration = Duration.ZERO) else loaded
            }
            .value
    }
}

internal data class CachedReaderPageHit(
    val result: ResolveResult,
    val bitmap: Bitmap?,
    val image: Image,
) {
    fun asResult(request: ImageRequest) =
        SuccessResult(image = image, request = request, dataSource = DataSource.MEMORY_CACHE)
}

/**
 * Synchronously checks Coil's in-memory cache for an untransformed reader page or split so warmed
 * pages paint on their very first visible frame without waiting for a coroutine dispatch.
 *
 * A bitmap that was decoded smaller than its source is left to Coil, which checks its size against
 * the request and decodes again when it is too small. So a page is never shown softer from here.
 */
internal fun peekMemoryCache(
    imageLoader: ImageLoader,
    request: ImageRequest,
): CachedReaderPageHit? {
    if (!request.memoryCachePolicy.readEnabled) return null
    if (request.transformations.isNotEmpty()) return null
    val cache = runCatching { imageLoader.memoryCache }.getOrNull() ?: return null
    val rawKey =
        request.memoryCacheKey
            ?: when (val data = request.data) {
                is ReaderPage -> {
                    val chapterKey =
                        data.chapter.chapter.id.takeIf { it > 0 } ?: data.chapter.chapter.url.hashCode()
                    "reader_page_${chapterKey}_${data.index}"
                }
                is ReaderPageSplit -> {
                    val chapterKey =
                        data.page.chapter.chapter.id.takeIf { it > 0 }
                            ?: data.page.chapter.chapter.url.hashCode()
                    "reader_split_${chapterKey}_${data.page.index}_${data.topOffset}"
                }
                is String -> data
                else -> null
            } ?: return null
    val entry = cache[MemoryCache.Key(rawKey, request.memoryCacheKeyExtras)] ?: return null
    if (entry.extras[SAMPLED_EXTRA] == true) return null
    val image = entry.image
    val bitmap = (image as? BitmapImage)?.bitmap
    if (bitmap != null && bitmap.isRecycled) return null
    return CachedReaderPageHit(
        result =
            ResolveResult(
                delegate = PainterDelegate(image.asPainter(request.context)),
                crossfadeDuration = Duration.ZERO,
            ),
        bitmap = bitmap,
        image = image,
    )
}

/** Coil's own mark on a cached bitmap that is smaller than its source (MemoryCacheService). */
private const val SAMPLED_EXTRA = "coil#is_sampled"

/** Executes [request] once and wraps the result the same way telephoto's Coil source does. */
internal suspend fun loadReaderPageImage(
    imageLoader: ImageLoader,
    request: ImageRequest,
    onBitmapLoaded: ((Bitmap) -> Unit)? = null,
): ResolveResult {
    val result = imageLoader.execute(request)
    if (result is SuccessResult) {
        (result.image as? BitmapImage)?.bitmap?.let { onBitmapLoaded?.invoke(it) }
    }
    val transitionFactory = request.transitionFactory
    return ResolveResult(
        delegate = PainterDelegate(result.image?.asPainter(request.context)),
        crossfadeDuration =
            if (
                result is SuccessResult &&
                    result.dataSource != DataSource.MEMORY_CACHE &&
                    transitionFactory is CrossfadeTransition.Factory
            ) {
                transitionFactory.durationMillis.milliseconds
            } else {
                Duration.ZERO
            },
    )
}
