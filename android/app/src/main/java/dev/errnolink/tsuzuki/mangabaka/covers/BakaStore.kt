package dev.errnolink.tsuzuki.mangabaka.covers

import android.app.Application
import android.util.AtomicFile
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File

/**
 * Which series a title is.
 *
 * @property series null when the reader said that it is none of those found.
 * @property links the tracker links it had then. With others, they are asked anew.
 * @property byHand whether the reader said so, rather than a tracker link.
 */
@Serializable
data class BakaAnswer(val series: BakaSeries?, val links: List<String>, val byHand: Boolean)

/** @property complete whether all languages are in it. */
@Serializable
class SavedCovers(val covers: List<BakaCover>, val complete: Boolean)

/** What was found out before, so that nothing is asked twice. */
class BakaStore(
    private val preferences: PreferenceStore = Injekt.get(),
    private val directory: File = File(Injekt.get<Application>().filesDir, "mangabaka"),
) {
    /** App state: a title has another number after a backup was restored. */
    private fun kept(mangaId: Long) = preferences.getString(Preference.appStateKey("mangabaka_series_$mangaId"), "")

    fun answer(mangaId: Long): BakaAnswer? = kept(mangaId).get().takeIf { it.isNotEmpty() }?.let { runCatching { json.decodeFromString<BakaAnswer>(it) }.getOrNull() }
    fun keep(mangaId: Long, answer: BakaAnswer) = kept(mangaId).set(json.encodeToString(answer))
    fun forget(mangaId: Long) = kept(mangaId).delete()

    private fun file(series: Long) = AtomicFile(File(directory.apply { mkdirs() }, "covers-$series.json"))

    @Synchronized
    fun covers(series: Long): SavedCovers? = file(series).takeIf { it.baseFile.exists() }
        ?.let { runCatching { json.decodeFromString<SavedCovers>(it.readFully().decodeToString()) }.getOrNull() }

    @Synchronized
    fun savedAt(series: Long): Long = file(series).baseFile.lastModified()

    @Synchronized
    fun save(series: Long, covers: SavedCovers) {
        val file = file(series)
        val stream = file.startWrite()
        try {
            stream.write(json.encodeToString(covers).toByteArray())
            file.finishWrite(stream)
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
    }

    private companion object {
        val json = Json { ignoreUnknownKeys = true }
    }
}
