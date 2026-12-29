package dev.errnolink.tsuzuki.data.backup

import dev.errnolink.tsuzuki.backup.kotatsu.KotatsuProgress
import kotlinx.serialization.json.JsonObject
import tachiyomi.domain.manga.model.Manga

object RestoredMangaMerge {

    data class Result(val manga: Manga, val backupWins: Boolean)

    fun merge(incoming: Manga, local: Manga, isSync: Boolean): Result {
        val backupWins = incoming.version > local.version ||
            (
                incoming.version == local.version &&
                    incoming.lastModifiedAt > local.lastModifiedAt
                ) ||
            (
                incoming.version == local.version &&
                    incoming.lastModifiedAt == local.lastModifiedAt &&
                    isSync
                )
        val dateAdded = if (isSync) {
            local.dateAdded.takeIf { it != 0L } ?: incoming.dateAdded
        } else {
            listOfNotNull(
                local.dateAdded.takeIf { it != 0L },
                incoming.dateAdded.takeIf { it != 0L },
            ).minOrNull() ?: incoming.dateAdded
        }
        val winner = if (backupWins) incoming else local
        val other = if (backupWins) local else incoming
        val favorite = if (isSync) winner.favorite else local.favorite || incoming.favorite
        val pending = other.memo[KotatsuProgress.KEY]
        return Result(
            winner.copy(
                id = local.id,
                favorite = favorite,
                dateAdded = dateAdded,
                initialized = local.initialized || incoming.initialized,
                memo = if (pending != null && KotatsuProgress.KEY !in winner.memo) {
                    JsonObject(winner.memo + (KotatsuProgress.KEY to pending))
                } else {
                    winner.memo
                },
                ogAuthor = winner.ogAuthor ?: other.ogAuthor,
                ogArtist = winner.ogArtist ?: other.ogArtist,
                ogDescription = winner.ogDescription ?: other.ogDescription,
                ogGenre = winner.ogGenre ?: other.ogGenre,
                ogThumbnailUrl = winner.ogThumbnailUrl ?: other.ogThumbnailUrl,
                lastUpdate = maxOf(local.lastUpdate, incoming.lastUpdate),
                nextUpdate = local.nextUpdate,
                fetchInterval = local.fetchInterval,
                coverLastModified = maxOf(local.coverLastModified, incoming.coverLastModified),
            ),
            backupWins,
        )
    }
}
