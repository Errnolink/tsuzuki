package eu.kanade.tachiyomi.data.track.mangabaka.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

private val TITLE_PRIORITIES = listOf("en", "ja-Latn", "ja", "ko-Latn", "ko", "zh-Latn", "zh")
private val COMPLETED_STATUSES = setOf("completed", "cancelled")

@Serializable
data class MangaBakaItemResult(
    val data: MangaBakaItem,
)

@Serializable
data class MangaBakaSearchResult(
    val data: List<MangaBakaItem>,
)

@Serializable
data class MangaBakaItem(
    val id: Long,
    /** "active", "merged" into [mergedWith], or "deleted". */
    val state: String? = null,
    @SerialName("merged_with")
    val mergedWith: Long? = null,
    val cover: MangaBakaCover? = null,
    val authors: List<String>? = null,
    val artists: List<String>? = null,
    val description: String? = null,
    val published: MangaBakaPublishData? = null,
    val status: String = "",
    val type: String = "",
    val rating: Double? = null,
    val titles: List<MangaBakaItemTitle>? = null,
    @SerialName("total_chapters")
    private val totalChapters: String? = null,
) {
    fun chooseBestTitle(): String {
        // based on https://mangabaka.org/pages/announcements/15-titles-v2#finding-the-title-you-want
        // extended with zh-Latn and zh
        val bestTitlePerLanguage = TITLE_PRIORITIES.associateWith { lang ->
            titles?.filter { it.language == lang }
                ?.minByOrNull {
                    when {
                        it.isPrimary -> 0
                        "official" in it.traits -> 1
                        "native" in it.traits -> 2
                        else -> 3
                    }
                }
        }

        return TITLE_PRIORITIES
            .firstNotNullOfOrNull { bestTitlePerLanguage[it]?.title }
            ?: titles?.firstOrNull()?.title
            ?: "MangaBaka $id"
    }

    val finalChapter: Long
        get() = if (status in COMPLETED_STATUSES) totalChapters?.toDoubleOrNull()?.toLong() ?: 0 else 0
}

@Serializable
data class MangaBakaCover(
    val x250: MangaBakaScaledCover? = null,
)

@Serializable
data class MangaBakaScaledCover(
    val x1: String? = null,
)

@Serializable
data class MangaBakaPublishData(
    @SerialName("start_date")
    val startDate: String? = null,
)

@Serializable
data class MangaBakaItemTitle(
    val language: String,
    val title: String,
    val traits: List<String> = emptyList(),
    @SerialName("is_primary")
    val isPrimary: Boolean = false,
)
