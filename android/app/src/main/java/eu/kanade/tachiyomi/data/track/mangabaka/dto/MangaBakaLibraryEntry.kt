package eu.kanade.tachiyomi.data.track.mangabaka.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class MangaBakaLibraryEntryResult(
    val data: MangaBakaLibraryEntry,
)

@Serializable
data class MangaBakaLibraryEntry(
    val state: String? = null,
    val rating: Double? = null,
    @SerialName("is_private")
    val isPrivate: Boolean = false,
    @SerialName("progress_chapter")
    val progressChapter: Double? = null,
    @SerialName("start_date")
    val startDate: String? = null,
    @SerialName("finish_date")
    val finishDate: String? = null,
)
