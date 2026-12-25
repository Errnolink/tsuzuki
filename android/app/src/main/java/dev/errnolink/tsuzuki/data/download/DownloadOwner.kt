package dev.errnolink.tsuzuki.data.download

import eu.kanade.tachiyomi.data.download.DownloadJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

/**
 * Who keeps the app awake for the downloads: a [DownloadJob], or a [DownloadTransferJob] for the long ones a reader
 * started. There is one queue, so there is one owner. Whoever lost it leaves the queue alone when it ends.
 */
internal class DownloadOwner(private val transfer: Boolean) {

    /** Takes the queue over. A worker can't take it from a transfer, which [dropTransfer] has to end first. */
    fun take(): Boolean {
        current.update { if (!transfer && it?.transfer == true) it else this }
        return holds()
    }

    fun holds(): Boolean = current.value === this

    /** @return whether it held the queue until now. */
    fun release(): Boolean = current.compareAndSet(this, null)

    companion object {
        private val current = MutableStateFlow<DownloadOwner?>(null)

        val isTransfer: Boolean
            get() = current.value?.transfer == true

        val isTransferFlow: Flow<Boolean> = current.map { it?.transfer == true }

        fun dropTransfer() = current.update { owner -> owner?.takeUnless { it.transfer } }
    }
}
