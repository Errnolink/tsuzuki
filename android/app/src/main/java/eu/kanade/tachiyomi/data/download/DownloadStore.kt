package eu.kanade.tachiyomi.data.download

import android.content.Context
import androidx.core.content.edit
import dev.errnolink.tsuzuki.data.merge.use.asOriginManga
import dev.errnolink.tsuzuki.data.merge.use.isMergeUseEnabled
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import tachiyomi.domain.chapter.interactor.GetChapter
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MergeOriginRepository
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.concurrent.atomic.AtomicInteger

/**
 * This class is used to persist active downloads across application restarts.
 */
class DownloadStore(
    context: Context,
    private val sourceManager: SourceManager = Injekt.get(),
    private val json: Json = Injekt.get(),
    private val getManga: GetManga = Injekt.get(),
    private val getChapter: GetChapter = Injekt.get(),
    private val mergeOriginRepository: MergeOriginRepository? = null,
) {

    /**
     * Preference file where active downloads are stored.
     */
    private val preferences = context.getSharedPreferences("active_downloads", Context.MODE_PRIVATE)

    /**
     * Counter used to keep the queue order.
     */
    // Tsuzuki: goes on behind the downloads that are stored already, since some may wait for their source
    private val counter by lazy { AtomicInteger((entries().lastOrNull()?.order ?: -1) + 1) }

    /**
     * Adds a list of downloads to the store.
     *
     * @param downloads the list of downloads to add.
     */
    fun addAll(downloads: List<Download>) {
        preferences.edit {
            downloads.forEach { putString(getKey(it), serialize(it)) }
        }
    }

    /**
     * Removes a download from the store.
     *
     * @param download the download to remove.
     */
    fun remove(download: Download) {
        preferences.edit {
            remove(getKey(download))
        }
    }

    /**
     * Removes a list of downloads from the store.
     *
     * @param downloads the download to remove.
     */
    fun removeAll(downloads: List<Download>) {
        preferences.edit {
            downloads.forEach { remove(getKey(it)) }
        }
    }

    /**
     * Removes all the downloads from the store.
     */
    fun clear() {
        preferences.edit {
            clear()
        }
    }

    /**
     * Returns the preference's key for the given download.
     *
     * @param download the download.
     */
    private fun getKey(download: Download): String {
        return download.chapter.id.toString()
    }

    // Tsuzuki -->
    /** The stored downloads in queue order, also those whose source isn't there. */
    private fun entries(): List<DownloadObject> = preferences.all
        .mapNotNull { it.value as? String }
        .mapNotNull { deserialize(it) }
        .sortedBy { it.order }

    /** The place of every stored chapter in the queue. */
    fun orders(): Map<Long, Int> = entries().associate { it.chapterId to it.order }

    /** Drops the stored downloads that match, also those that wait for their source. */
    fun forget(predicate: (mangaId: Long, chapterId: Long) -> Boolean) {
        val gone = entries().filter { predicate(it.mangaId, it.chapterId) }
        if (gone.isNotEmpty()) preferences.edit { gone.forEach { remove(it.chapterId.toString()) } }
    }

    /**
     * Stores [downloads] in their new order instead of [previous]. They share out the places they had, so a download
     * that waits for its source keeps its own.
     */
    fun replace(previous: List<Download>, downloads: List<Download>) {
        val orders = orders()
        val places = previous.mapNotNull { orders[it.chapter.id] }.sorted().take(downloads.size)
        val all = places + List(downloads.size - places.size) { counter.getAndIncrement() }
        preferences.edit {
            previous.forEach { remove(getKey(it)) }
            downloads.forEachIndexed { index, download -> putString(getKey(download), serialize(download, all[index])) }
        }
    }

    /**
     * Returns the stored downloads that aren't [queued] and can run now. One whose source is missing stays stored until
     * the source is there, one whose manga or chapter is gone is dropped.
     */
    suspend fun restore(queued: Set<Long>): Restored {
        val waiting = entries().filter { it.chapterId !in queued }

        val mangas = mutableMapOf<Long, Manga?>()
        val downloads = mutableListOf<Download>()
        val gone = mutableSetOf<Long>()
        var missing = false
        val originRepo = if (isMergeUseEnabled()) {
            mergeOriginRepository ?: runCatching { Injekt.get<MergeOriginRepository>() }.getOrNull()
        } else {
            null
        }
        for (entry in waiting) {
            val manga = mangas.getOrPut(entry.mangaId) { getManga.await(entry.mangaId) }
            val chapter = if (manga != null) getChapter.await(entry.chapterId) else null
            val originId = chapter?.originId
            val origin = if (originId != null && originRepo != null) originRepo.getOriginById(originId) else null
            val targetManga = if (manga != null && origin != null) origin.asOriginManga(manga) else manga
            val source = targetManga?.let { sourceManager.get(it.source) }
            when {
                targetManga == null || chapter == null -> gone += entry.chapterId
                source is HttpSource -> downloads += Download(
                    source = source,
                    manga = targetManga,
                    chapter = chapter,
                    sourceDirName = origin?.sourceDir,
                    titleDirName = origin?.titleDir,
                )
                else -> missing = true
            }
        }
        if (gone.isNotEmpty()) preferences.edit { gone.forEach { remove(it.toString()) } }
        return Restored(downloads, missing)
    }

    /** @property missingSource whether downloads are still waiting for their source. */
    class Restored(val downloads: List<Download>, val missingSource: Boolean)
    // Tsuzuki <--

    /**
     * Converts a download to a string.
     *
     * @param download the download to serialize.
     */
    private fun serialize(download: Download, order: Int = counter.getAndIncrement()): String {
        val obj = DownloadObject(download.manga.id, download.chapter.id, order)
        return json.encodeToString(obj)
    }

    /**
     * Restore a download from a string.
     *
     * @param string the download as string.
     */
    private fun deserialize(string: String): DownloadObject? {
        return try {
            json.decodeFromString<DownloadObject>(string)
        } catch (e: Exception) {
            null
        }
    }
}

/**
 * Class used for download serialization
 *
 * @param mangaId the id of the manga.
 * @param chapterId the id of the chapter.
 * @param order the order of the download in the queue.
 */
@Serializable
private data class DownloadObject(val mangaId: Long, val chapterId: Long, val order: Int)
