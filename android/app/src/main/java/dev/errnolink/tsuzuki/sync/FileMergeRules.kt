package dev.errnolink.tsuzuki.sync

import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupTracking

/**
 * How a title or chapter that this phone and the file on WebDAV or Google Drive both hold becomes one. The rules are
 * those of the Windows app (SyncMerge.cs), checked by the cases both apps share: a copy changed on one side alone wins
 * as it is. Of copies changed on both sides the further place, the bookmarks, the history and the tracker links stay,
 * and the result counts one version up so that every device takes it, one with an older app too.
 */
class FileMergeRules(private val agreed: SyncedCopies.Agreed) {

    fun chapter(manga: BackupManga, local: BackupChapter, remote: BackupChapter): BackupChapter {
        val localAgreed = agreed.holds(manga, local)
        val remoteAgreed = agreed.holds(manga, remote)
        return when {
            localAgreed && remoteAgreed -> local
            // With one side unchanged, the higher version wins even if an old file resurfaced.
            // Only a conflict (or no common baseline) needs the furthest-place rule.
            (localAgreed || remoteAgreed) && local.version != remote.version ->
                if (local.version > remote.version) local else remote
            else -> combined(local, remote)
        }
    }

    /** The title without its chapters. */
    fun title(local: BackupManga, remote: BackupManga): BackupManga {
        val localAgreed = local in agreed
        val remoteAgreed = remote in agreed
        return when {
            remoteAgreed && (localAgreed || local.version >= remote.version) -> local
            localAgreed && remote.version >= local.version -> remote
            else -> combined(local, remote)
        }
    }

    companion object {
        fun combined(local: BackupChapter, remote: BackupChapter): BackupChapter {
            val (winner, other) = if (localWins(local.version, local.lastModifiedAt, remote.version, remote.lastModifiedAt)) local to remote else remote to local
            val further = maxOf(winner, other, compareBy({ it.read }, { it.lastPageRead }))
            val bookmark = winner.bookmark || other.bookmark
            fun differs(from: BackupChapter) = further.read != from.read || further.lastPageRead != from.lastPageRead || bookmark != from.bookmark
            if (!differs(winner) && (other.version < winner.version || !differs(other))) return winner
            return winner.copy(
                read = further.read,
                lastPageRead = further.lastPageRead,
                bookmark = bookmark,
                version = winner.version + 1,
                lastModifiedAt = maxOf(winner.lastModifiedAt, other.lastModifiedAt),
            )
        }

        private fun combined(local: BackupManga, remote: BackupManga): BackupManga {
            val localWins = localWins(local.version, local.lastModifiedAt, remote.version, remote.lastModifiedAt)
            val (winner, other) = if (localWins) local to remote else remote to local
            val history = histories(winner.history, other.history)
            val tracking = links(winner.tracking, other.tracking, otherIsLocal = !localWins)
            if (history == winner.history && tracking == winner.tracking) return winner
            return winner.copy(
                history = history,
                tracking = tracking,
                version = winner.version + 1,
                lastModifiedAt = maxOf(winner.lastModifiedAt, other.lastModifiedAt),
            )
        }

        private fun localWins(localVersion: Long, localTime: Long, remoteVersion: Long, remoteTime: Long) =
            localVersion > remoteVersion || localVersion == remoteVersion && localTime >= remoteTime

        private fun histories(winner: List<BackupHistory>, other: List<BackupHistory>): List<BackupHistory> {
            val others = other.associateBy { it.url }
            val known = winner.mapTo(hashSetOf()) { it.url }
            return winner.map { entry ->
                val second = others[entry.url] ?: return@map entry
                entry.copy(lastRead = maxOf(entry.lastRead, second.lastRead), readDuration = maxOf(entry.readDuration, second.readDuration))
            } + other.filter { it.url !in known }
        }

        private fun links(winner: List<BackupTracking>, other: List<BackupTracking>, otherIsLocal: Boolean): List<BackupTracking> =
            winner.map { link ->
                val second = other.find { it.syncId == link.syncId && it.remoteId == link.remoteId } ?: return@map link
                val ahead = if (second.lastChapterRead > link.lastChapterRead) second else link
                link.copy(
                    lastChapterRead = ahead.lastChapterRead,
                    status = ahead.status,
                    // What the reader rated on this phone stays, as it does when the PC merges.
                    score = if (second.score > 0 && (otherIsLocal || link.score == 0F)) second.score else link.score,
                    startedReadingDate = listOf(link.startedReadingDate, second.startedReadingDate).filter { it > 0 }.minOrNull() ?: 0,
                    finishedReadingDate = maxOf(link.finishedReadingDate, second.finishedReadingDate),
                    private = link.private || second.private,
                )
            } + other.filter { link -> winner.none { it.syncId == link.syncId } }

        @Suppress("DEPRECATION")
        private val BackupTracking.remoteId get() = if (mediaIdInt != 0) mediaIdInt.toLong() else mediaId
    }
}
