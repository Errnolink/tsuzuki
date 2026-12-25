package tachiyomi.domain.manga.model

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import tachiyomi.domain.chapter.model.Chapter

val Chapter.isOriginRemoved: Boolean
    get() = (memo[MergeOrigin.REMOVED_MEMO_KEY] as? JsonPrimitive)?.booleanOrNull == true

/** One real listing inside a converted merged title (`merge_origin` row). */
data class MergeOrigin(
    val id: Long,
    val mangaId: Long,
    val source: Long,
    val url: String,
    val role: String,
    val title: String?,
    val legacyMangaId: Long?,
    val sourceDir: String?,
    val titleDir: String?,
    val priority: Int,
    val update: Boolean,
    val download: Boolean,
    val lastFetch: Long?,
) {
    val isPrimary: Boolean get() = role == ROLE_PRIMARY
    val isDetached: Boolean get() = role == ROLE_DETACHED
    val isActive: Boolean get() = !isDetached

    companion object {
        const val ROLE_PRIMARY = "primary"
        const val ROLE_ATTACHED = "attached"
        const val ROLE_PENDING = "pending"
        const val ROLE_DETACHED = "detached"
        const val REMOVED_MEMO_KEY = "nekoOriginRemoved"
    }
}

/** A converted merged title's origins and group-level settings read from `merge_origin` and `merge_journal`. */
data class ConvertedMergeInfo(
    val mangaId: Long,
    val origins: List<MergeOrigin>,
    val sortMode: Int,
    val infoOriginSource: Long?,
    val infoOriginUrl: String?,
) {
    val activeOrigins: List<MergeOrigin>
        get() = origins.filter { it.isActive }

    fun originById(originId: Long?): MergeOrigin? =
        originId?.let { id -> origins.firstOrNull { it.id == id } }

    fun originFor(chapter: Chapter): MergeOrigin? = originById(chapter.originId)

    fun isInfoOrigin(origin: MergeOrigin): Boolean = when {
        infoOriginSource != null && infoOriginUrl != null ->
            origin.source == infoOriginSource && origin.url == infoOriginUrl
        else -> origin.isPrimary
    }

    fun infoOrigin(): MergeOrigin? =
        activeOrigins.firstOrNull(::isInfoOrigin)
            ?: activeOrigins.firstOrNull { it.isPrimary }
            ?: activeOrigins.firstOrNull()
}
