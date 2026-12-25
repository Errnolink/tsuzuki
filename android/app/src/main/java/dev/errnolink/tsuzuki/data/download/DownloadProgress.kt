package dev.errnolink.tsuzuki.data.download

import eu.kanade.tachiyomi.data.download.model.Download

/**
 * How far the queue is.
 *
 * @property current the chapter to name.
 * @property finished the chapters that are done since the downloads began.
 * @property total those and the ones still to come.
 * @property value how much is there, out of [max].
 */
data class DownloadProgress(val current: Download, val finished: Int, val total: Int, val value: Int) {
    val max: Int
        get() = total * CHAPTER

    companion object {
        /** What one chapter adds to the bar. */
        const val CHAPTER = 100

        /**
         * @param queue the downloads that run or wait, in their order. One that failed stays part of the total.
         * @param finished the chapters that left the queue because they are done.
         * @return null when none of them runs or waits.
         */
        fun of(queue: List<Download>, finished: Int): DownloadProgress? {
            val running = queue.filter { it.status == Download.State.DOWNLOADING }
            // Several load side by side: the first in the queue is named until its pages are there, then the next
            val current = running.firstOrNull { it.share < CHAPTER }
                ?: running.firstOrNull()
                ?: queue.firstOrNull { it.status == Download.State.QUEUE }
                ?: return null
            // Done, but not out of the queue yet
            val done = finished + queue.count { it.status == Download.State.DOWNLOADED }
            return DownloadProgress(
                current = current,
                finished = done,
                total = finished + queue.size,
                value = done * CHAPTER + running.sumOf { it.share },
            )
        }

        private val Download.share: Int
            get() {
                val count = pages?.size?.takeIf { it > 0 } ?: return 0
                return downloadedImages * CHAPTER / count
            }
    }
}
