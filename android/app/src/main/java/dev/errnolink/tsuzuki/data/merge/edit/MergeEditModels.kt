package dev.errnolink.tsuzuki.data.merge.edit

/** Thrown by adapters such as `SmartSearchMerge` when a converted merge edit is refused with a user-visible reason. */
class MergeEditRefusedException(val reason: String) : IllegalStateException(reason)

/** Per-origin settings applied to an active origin of a converted merged title. */
data class OriginSettingUpdate(
    val originId: Long,
    val priority: Int,
    val update: Boolean,
    val download: Boolean,
)

sealed class AttachResult {
    data class Success(
        val ownerId: Long,
        val attachedOriginIds: List<Long>,
        val generation: Long,
        val changed: Boolean,
    ) : AttachResult()

    data class Refused(val reason: String) : AttachResult()
}

sealed class DetachResult {
    data class Success(
        val ownerId: Long,
        val detachedMangaId: Long,
        val activeCount: Int,
        val generation: Long,
        val changed: Boolean,
    ) : DetachResult()

    data class Refused(val reason: String) : DetachResult()
}

sealed class ChangeMainSourceResult {
    data class Success(
        val ownerId: Long,
        val newPrimaryOriginId: Long,
        val generation: Long,
        val changed: Boolean,
    ) : ChangeMainSourceResult()

    data class Refused(val reason: String) : ChangeMainSourceResult()
}

sealed class UpdateSettingsResult {
    data class Success(
        val ownerId: Long,
        val changed: Boolean,
    ) : UpdateSettingsResult()

    data class Refused(val reason: String) : UpdateSettingsResult()
}

/** Thrown by [MergeEdit] when a test requests an injected failure mid-transaction to prove atomic rollback. */
internal class StoppedAfterEditStage(val stage: Int) : RuntimeException("stopped after edit stage $stage")
