package dev.errnolink.tsuzuki.ehentai

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.os.Build
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DataSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.key.Keyer
import coil3.request.Options
import eu.kanade.tachiyomi.source.online.all.EHentai
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException

/** The small picture of page [page], counted from 1, of the gallery at [gallery], an address as a chapter has it. */
data class EhThumbnail(val source: EHentai, val gallery: String, val page: Int)

class EhThumbnailKeyer : Keyer<EhThumbnail> {
    override fun key(data: EhThumbnail, options: Options) = "eh-thumbnail;${data.source.id};${data.gallery};${data.page}"
}

/**
 * Cuts a thumbnail out of its sheet. A sheet holds the pictures of many pages and is asked for once: the others wait for
 * it, and after that it is in the disk cache.
 */
class EhThumbnailFetcher(
    private val data: EhThumbnail,
    private val options: Options,
    private val loader: ImageLoader,
) : Fetcher {
    override suspend fun fetch(): FetchResult {
        // Tiles that only fly past ask for nothing
        if (data.source.knownThumbnail(data.gallery, data.page) == null) delay(REST_MILLIS)
        val first = data.source.thumbnail(data.gallery, data.page)
        return load(first)
            // A picture can move while its old address is still on this device
            ?: load(data.source.thumbnail(data.gallery, data.page, not = first))
            ?: throw IOException("The thumbnail is gone")
    }

    /** Null when the site no longer has the sheet. */
    private suspend fun load(thumbnail: EhPreviews.Thumbnail): FetchResult? {
        val (sheet, from) = sheet(thumbnail.sheet) ?: return null
        val picture = cut(sheet, thumbnail) ?: throw IOException("The thumbnail can't be read")
        return ImageFetchResult(picture.asImage(), isSampled = false, dataSource = from)
    }

    private suspend fun sheet(url: String): Pair<ByteArray, DataSource>? = lock(url).withLock {
        synchronized(recent) { recent[url] }?.let { return it to DataSource.MEMORY }
        stored(url)?.let { return it.keep(url) to DataSource.DISK }
        val bytes = data.source.thumbnailSheet(url) ?: return null
        store(url, bytes)
        bytes.keep(url) to DataSource.NETWORK
    }

    private fun ByteArray.keep(url: String) = also { synchronized(recent) { recent[url] = it } }

    private fun stored(url: String): ByteArray? {
        val cache = loader.diskCache?.takeIf { options.diskCachePolicy.readEnabled } ?: return null
        return runCatching { cache.openSnapshot(url)?.use { cache.fileSystem.read(it.data) { readByteArray() } } }.getOrNull()
    }

    private fun store(url: String, bytes: ByteArray) {
        val cache = loader.diskCache?.takeIf { options.diskCachePolicy.writeEnabled } ?: return
        val editor = cache.openEditor(url) ?: return
        try {
            cache.fileSystem.write(editor.data) { write(bytes) }
            editor.commit()
        } catch (_: Exception) {
            runCatching { editor.abort() }
        }
    }

    class Factory : Fetcher.Factory<EhThumbnail> {
        override fun create(data: EhThumbnail, options: Options, imageLoader: ImageLoader) =
            EhThumbnailFetcher(data, options, imageLoader)
    }

    internal companion object {
        private const val REST_MILLIS = 260L
        private const val SHEETS = 4

        /** The sheets of the row or grid that is on screen, as they came: together about a megabyte. */
        private val recent = object : LinkedHashMap<String, ByteArray>(8, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ByteArray>) = size > SHEETS
        }
        private val locks = Array(16) { Mutex() }
        private fun lock(url: String) = locks[Math.floorMod(url.hashCode(), locks.size)]

        fun cut(sheet: ByteArray, place: EhPreviews.Thumbnail): Bitmap? {
            if (place.width == 0) return BitmapFactory.decodeByteArray(sheet, 0, sheet.size)
            val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(sheet, 0, sheet.size, size)
            if (size.outWidth <= 0) return null
            val part = Rect(place.left, 0, minOf(place.left + place.width, size.outWidth), minOf(place.height, size.outHeight))
            if (part.width() <= 0) return null
            return runCatching {
                @Suppress("DEPRECATION")
                val decoder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    BitmapRegionDecoder.newInstance(sheet, 0, sheet.size)
                } else {
                    BitmapRegionDecoder.newInstance(sheet, 0, sheet.size, false)
                }!!
                try { decoder.decodeRegion(part, null) } finally { decoder.recycle() }
            }.getOrNull() ?: BitmapFactory.decodeByteArray(sheet, 0, sheet.size)?.let { whole ->
                Bitmap.createBitmap(whole, part.left, 0, part.width(), part.height())
            }
        }
    }
}
