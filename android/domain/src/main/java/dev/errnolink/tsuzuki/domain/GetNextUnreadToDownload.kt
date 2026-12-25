package dev.errnolink.tsuzuki.domain

import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.service.unavailable
import tachiyomi.domain.history.interactor.GetNextChapters

/** Picks the unread chapters that "download the next ..." means, in reading order. */
class GetNextUnreadToDownload(
    private val getNextChapters: GetNextChapters,
) {

    /**
     * @param amount how many chapters to pick, or null for all of them.
     * @param present which of the given chapters are downloaded or queued already. They don't count toward [amount],
     * so asking twice for the next five gives ten.
     */
    suspend fun await(
        mangaId: Long,
        amount: Int?,
        present: suspend (List<Chapter>) -> Set<Long>,
    ): List<Chapter> {
        // A chapter its source took down can't be downloaded, and would use up a place
        val unread = getNextChapters.await(mangaId).filterNot { it.unavailable }
        val presentIds = present(unread)
        val missing = unread.filterNot { it.id in presentIds }
        return if (amount == null) missing else missing.take(amount)
    }
}
