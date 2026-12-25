package dev.errnolink.tsuzuki.reader

import eu.kanade.tachiyomi.data.sync.models.SyncTriggerOptions

internal enum class ReaderSyncEvent {
    Pause, Exit;

    fun shouldSync(options: SyncTriggerOptions, pendingPageSync: Boolean): Boolean =
        pendingPageSync || when (this) {
            Pause -> options.syncOnReaderPause
            Exit -> options.syncOnReaderExit
        }
}
