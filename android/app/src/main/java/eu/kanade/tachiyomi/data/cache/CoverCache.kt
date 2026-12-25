package eu.kanade.tachiyomi.data.cache

import android.content.Context
import eu.kanade.tachiyomi.util.storage.DiskUtil
import tachiyomi.domain.manga.model.Manga
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Class used to create cover cache.
 * It is used to store the covers of the library.
 * Names of files are created with the md5 of the thumbnail URL.
 *
 * @param context the application context.
 * @constructor creates an instance of the cover cache.
 */
class CoverCache internal constructor(
    private val cacheDir: File,
    private val customCoverCacheDir: File,
) {

    constructor(context: Context) : this(
        cacheDir = getCacheDir(context, COVERS_DIR),
        customCoverCacheDir = getCacheDir(context, CUSTOM_COVERS_DIR),
    )

    companion object {
        private const val COVERS_DIR = "covers"
        private const val CUSTOM_COVERS_DIR = "covers/custom"

        private fun getCacheDir(context: Context, dir: String): File {
            return context.getExternalFilesDir(dir)
                ?: File(context.filesDir, dir).also { it.mkdirs() }
        }
    }

    private val customCoverVersions = ConcurrentHashMap<Long, Long>()
    private val nextCustomCoverVersion = AtomicLong(1L)

    /**
     * In-memory revision counter for [mangaId]'s custom cover, safe to read on the main thread
     * with no hashing or disk I/O. Incremented whenever a custom cover is set, replaced, or deleted.
     */
    fun customCoverVersion(mangaId: Long): Long = customCoverVersions[mangaId] ?: 0L

    private fun bumpCustomCoverVersion(mangaId: Long) {
        customCoverVersions[mangaId] = nextCustomCoverVersion.getAndIncrement()
    }

    /**
     * Returns the cover from cache.
     *
     * @param mangaThumbnailUrl thumbnail url for the manga.
     * @return cover image.
     */
    fun getCoverFile(mangaThumbnailUrl: String?): File? {
        return mangaThumbnailUrl?.let {
            File(cacheDir, DiskUtil.hashKeyForDisk(it))
        }
    }

    /**
     * Returns the custom cover from cache.
     *
     * @param mangaId the manga id.
     * @return cover image.
     */
    fun getCustomCoverFile(mangaId: Long?): File {
        return File(customCoverCacheDir, DiskUtil.hashKeyForDisk(mangaId.toString()))
    }

    /**
     * Saves the given stream as the manga's custom cover to cache.
     *
     * @param manga the manga.
     * @param inputStream the stream to copy.
     * @throws IOException if there's any error.
     */
    @Throws(IOException::class)
    fun setCustomCoverToCache(manga: Manga, inputStream: InputStream) {
        val file = getCustomCoverFile(manga.id)
        file.parentFile?.mkdirs()
        file.outputStream().use {
            inputStream.copyTo(it)
        }
        bumpCustomCoverVersion(manga.id)
    }

    /**
     * Delete the cover files of the manga from the cache.
     *
     * @param manga the manga.
     * @param deleteCustomCover whether the custom cover should be deleted.
     * @return number of files that were deleted.
     */
    fun deleteFromCache(manga: Manga, deleteCustomCover: Boolean = false): Int {
        var deleted = 0

        val canonicalUrl = manga.thumbnailUrl
            ?.let { exh.md.utils.MdCoverVariantUtil.normalizeCoverUrl(it) }
        if (canonicalUrl != null) {
            for (name in listOf(
                canonicalUrl,
                exh.md.utils.MdCoverVariantUtil.getVariantUrl(canonicalUrl, exh.md.utils.MangaDexCoverVariant.MEDIUM),
                exh.md.utils.MdCoverVariantUtil.getVariantUrl(canonicalUrl, exh.md.utils.MangaDexCoverVariant.LOW),
            )) {
                getCoverFile(name)?.let {
                    if (it.exists() && it.delete()) ++deleted
                }
            }
        }

        if (deleteCustomCover) {
            if (deleteCustomCover(manga.id)) ++deleted
        }

        return deleted
    }

    /**
     * Delete custom cover of the manga from the cache
     *
     * @param mangaId the manga id.
     * @return whether the cover was deleted.
     */
    fun deleteCustomCover(mangaId: Long?): Boolean {
        val deleted = getCustomCoverFile(mangaId).let {
            it.exists() && it.delete()
        }
        if (deleted && mangaId != null) {
            bumpCustomCoverVersion(mangaId)
        }
        return deleted
    }
}
