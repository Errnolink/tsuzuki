package dev.errnolink.tsuzuki.data.merge.store

import exh.source.MERGED_SOURCE_ID
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat

/**
 * Converts every old merged title of this database, one transaction each. Nothing calls it while
 * [MergeStoreSwitch.ENABLED] is false.
 *
 * @param backup makes the recoverable backup of one group now and says whether it was verified; null means
 * declined, out of space, unreadable or no permission, and that title is left as it is.
 */
class MergeConversionRunner(
    private val store: MergeStore = MergeStore(),
    private val finished: (parentId: Long, moved: Boolean) -> Unit = { _, _ -> },
    private val backup: suspend (parentKey: Origin) -> BackupReceipt?,
) {
    data class Origin(val source: Long, val url: String)
    data class Report(val converted: Int, val refused: Map<String, Int>, val alreadyDone: Int, val off: Boolean)

    suspend fun run(enabled: Boolean = MergeStoreSwitch.ENABLED): Report {
        if (!enabled) return Report(0, emptyMap(), 0, off = true)
        store.finishOpenWork()
        var converted = 0
        var done = 0
        val refused = sortedMapOf<String, Int>()
        for ((parentId, url) in store.parents()) {
            val receipt = backup(Origin(MERGED, url))
            // The check rolled this title back, so it stays as it was. The others go on.
            val result = try {
                store.convert(parentId, receipt)
            } catch (e: CheckFailed) {
                logcat(LogPriority.ERROR, e) { "A merged title stays in the old form" }
                Conversion.Refused(CHECK)
            }
            finished(parentId, result !is Conversion.Refused)
            when (result) {
                is Conversion.Converted -> {
                    store.finishWork(result.ownerId)
                    converted++
                }
                is Conversion.AlreadyDone -> done++
                is Conversion.Refused -> refused[result.reason] = refused.getOrDefault(result.reason, 0) + 1
            }
        }
        if (refused.isNotEmpty()) logcat(LogPriority.WARN) { "Merged titles that stay in the old form: $refused" }
        return Report(converted, refused, done, off = false)
    }

    private companion object {
        const val MERGED = MERGED_SOURCE_ID
        const val CHECK = "check"
    }
}
