// Adapted from Neko (nekomangaorg/Neko, Apache-2.0): eu/kanade/tachiyomi/ui/reader/loader/MemoryCacheWarmManager.kt
package dev.errnolink.tsuzuki.reader.engine.loader

import android.content.Context
import coil3.ImageLoader
import coil3.imageLoader
import coil3.request.Disposable
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.request.maxBitmapSize
import coil3.request.transformations
import coil3.size.Precision
import coil3.size.Size as CoilSize
import coil3.transform.Transformation
import dev.errnolink.tsuzuki.reader.engine.GlLimits
import dev.errnolink.tsuzuki.reader.engine.decode.maxBitmapBytes
import java.util.concurrent.ConcurrentHashMap

/**
 * Headless coordinator for warming Coil memory bitmap cache. Manages Disposable lifecycles and
 * bounded memory sliding windows outside Jetpack Compose rendering trees.
 */
open class MemoryCacheWarmManager(
    private val context: Context,
    private val imageLoaderProvider: (() -> ImageLoader?)? = null,
    private val maxTextureSizeProvider: () -> Int = { GlLimits.maxTextureSize },
) {
    private val activeDisposables = ConcurrentHashMap<String, Disposable>()

    /** Bytes of each warmed picture that is still in the reading window. */
    private val warmedBytes = ConcurrentHashMap<String, Long>()

    private fun getImageLoader(): ImageLoader? {
        if (imageLoaderProvider != null) {
            return imageLoaderProvider.invoke()
        }
        return runCatching { context.imageLoader }.getOrNull()
    }

    /**
     * Whether the window already fills its half of the memory cache, whose size follows the memory
     * of the device. Warming more than fits throws out the pages just warmed, or the one on screen,
     * and they are decoded again. What is still being decoded counts as an average picture.
     */
    open fun isFull(): Boolean {
        val limit = (getImageLoader()?.memoryCache?.maxSize ?: return false) / 2
        val sizes = warmedBytes.values.toList()
        if (limit <= 0 || sizes.isEmpty()) return false
        val average = sizes.sum() / sizes.size
        return sizes.sum() + average * (activeDisposables.size + 1) > limit
    }

    /** [transformations] must be the ones the viewer will ask for, or the page is decoded twice. */
    open fun warmMemoryCache(
        key: String,
        data: Any,
        crossfade: Boolean = false,
        onSuccess: (() -> Unit)? = null,
        onError: ((Throwable) -> Unit)? = null,
        transformations: List<Transformation> = emptyList(),
    ) {
        if (isWarming(key)) return

        val loader =
            getImageLoader()
                ?: run {
                    onError?.invoke(IllegalStateException("ImageLoader is not available"))
                    return
                }

        val maxSize = maxTextureSizeProvider()
        val maxTextureBitmapSize = CoilSize(maxSize, maxSize)

        val request =
            ImageRequest.Builder(context)
                .data(data)
                .size(CoilSize.ORIGINAL)
                .maxBitmapSize(maxTextureBitmapSize)
                .maxBitmapBytes(GlLimits.MAX_CANVAS_BITMAP_BYTES)
                .precision(Precision.EXACT)
                .crossfade(crossfade)
                .apply { if (transformations.isNotEmpty()) transformations(transformations) }
                .listener(
                    onSuccess = { _, result ->
                        activeDisposables.remove(key)
                        warmedBytes[key] = result.image.size
                        onSuccess?.invoke()
                    },
                    onError = { _, result ->
                        activeDisposables.remove(key)
                        onError?.invoke(result.throwable)
                    },
                    onCancel = { _ -> activeDisposables.remove(key) },
                )
                .build()

        activeDisposables.remove(key)?.dispose()
        val handle = loader.enqueue(request)
        if (!handle.isDisposed) {
            activeDisposables[key] = handle
        }
    }

    open fun cancel(key: String) {
        activeDisposables.remove(key)?.dispose()
    }

    open fun cancelAllExcept(retainedKeys: Set<String>) {
        warmedBytes.keys.retainAll(retainedKeys)
        val iterator = activeDisposables.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.key !in retainedKeys) {
                entry.value.dispose()
                iterator.remove()
            }
        }
    }

    open fun isWarming(key: String): Boolean = activeDisposables[key]?.isDisposed == false

    open fun activeCount(): Int = activeDisposables.size

    open fun release() {
        activeDisposables.values.forEach { it.dispose() }
        activeDisposables.clear()
        warmedBytes.clear()
    }
}
