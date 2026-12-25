package dev.errnolink.tsuzuki.data.merge.store

import android.content.Context
import android.net.Uri
import eu.kanade.tachiyomi.data.backup.BackupDecoder
import eu.kanade.tachiyomi.data.backup.create.BackupCreator
import eu.kanade.tachiyomi.data.backup.create.BackupOptions
import eu.kanade.tachiyomi.data.backup.restore.BackupRestoreJob
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.library.LibraryUpdateJob
import eu.kanade.tachiyomi.data.sync.SyncDataJob
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.manga.interactor.GetFavorites
import tachiyomi.domain.manga.interactor.GetMergedManga
import tachiyomi.domain.storage.service.StorageManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Moves the old merged titles into the new form when the reader asks for it. One whole backup comes first and is read
 * back. Every title is one transaction, so a run that was cut off goes on where it stopped when asked again.
 */
internal class MergeConversionStart(
    private val enabled: Boolean = MergeStoreSwitch.ENABLED,
    private val store: MergeStore = MergeStore(),
    private val expected: suspend () -> Set<Pair<Long, String>> = {
        (Injekt.get<GetFavorites>().await() + Injekt.get<GetMergedManga>().await()).mapTo(HashSet()) { it.source to it.url }
    },
    /** Writes the backup and gives its name with the titles read back from it; null when it could not be written. */
    private val backup: suspend () -> Pair<String, Set<Pair<Long, String>>>?,
    private val downloading: suspend () -> Boolean,
    private val busy: suspend () -> Boolean,
) {
    constructor(context: Context) : this(
        backup = { writeBackup(context) },
        downloading = { Injekt.get<DownloadManager>().queueState.value.isNotEmpty() },
        busy = {
            SyncDataJob.isRunning(context) || LibraryUpdateJob.isRunning(context) || BackupRestoreJob.isRunning(context)
        },
    )

    sealed interface Result {
        /** [left] titles stay in the old form, which goes on working. */
        data class Done(val moved: Int, val left: Int) : Result
        data object Downloading : Result
        data object NoBackup : Result
        data object Running : Result
    }

    data class Progress(val at: Int, val of: Int)

    suspend fun waiting(): Int = if (enabled) store.parentsInLibrary().size else 0

    suspend fun run(): Result {
        if (!enabled) return Result.Done(0, 0)
        if (downloading()) return Result.Downloading
        // The other old merged titles move as well, but the reader does not know them.
        val shown = store.parentsInLibrary().toHashSet()
        if (!current.compareAndSet(null, Progress(0, shown.size))) return Result.Running
        try {
            rest()
            val (name, kept) = backup() ?: return Result.NoBackup
            if (!kept.containsAll(expected())) return Result.NoBackup
            val receipt = BackupReceipt(name, verified = true, dbGeneration = 1L)
            var moved = 0
            var left = 0
            // A queued download names a title that is about to move, so the rest of the titles wait for another run.
            var stopped = false
            MergeConversionRunner(
                store,
                finished = { id, done ->
                    if (id in shown) {
                        if (done) moved++ else left++
                        current.value = Progress(moved + left, shown.size)
                    }
                },
            ) {
                rest()
                stopped = stopped || downloading()
                receipt.takeUnless { stopped }
            }.run(enabled)
            if (stopped) return Result.Downloading
            return Result.Done(moved, left)
        } finally {
            current.value = null
        }
    }

    /** A sync, an update or a restore ends before the next title moves, and none starts while this runs. */
    private suspend fun rest() {
        while (busy()) delay(500)
    }

    companion object {
        private val current = MutableStateFlow<Progress?>(null)

        /** Null while nothing runs. It outlives the settings page. */
        val progress: StateFlow<Progress?> = current.asStateFlow()

        val running: Boolean get() = current.value != null

        private suspend fun writeBackup(context: Context): Pair<String, Set<Pair<Long, String>>>? = try {
            // Not named as an automatic backup, so those never push it out.
            val name = "tsuzuki_before_merge_update_${SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.ENGLISH).format(Date())}.tachibk"
            val file = Injekt.get<StorageManager>().getAutomaticBackupsDirectory()?.createFile(name)
            file?.let {
                BackupCreator(context, isAutoBackup = false).backup(it.uri, BackupOptions())
                name to titlesIn(context, it.uri)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "No backup before the merged titles move" }
            null
        }

        private fun titlesIn(context: Context, uri: Uri): Set<Pair<Long, String>> =
            BackupDecoder(context).decode(uri).backupManga.mapTo(HashSet()) { it.source to it.url }
    }
}
