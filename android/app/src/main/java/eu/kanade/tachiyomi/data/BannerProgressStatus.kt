package eu.kanade.tachiyomi.data

import dev.errnolink.tsuzuki.data.library.EarlierFinds
import dev.errnolink.tsuzuki.data.library.MissReason
import dev.errnolink.tsuzuki.data.library.RecentFinds
import dev.errnolink.tsuzuki.data.library.UpdateFind
import dev.errnolink.tsuzuki.data.library.UpdateMiss
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat

open class BannerProgressStatus {
    private val scope = CoroutineScope(Dispatchers.IO)

    private val _isRunning = MutableStateFlow(false)
    val isActive = _isRunning.asStateFlow()

    val isRunning = _isRunning
        .debounce(1000L) // Don't notify if it finishes quickly enough
        .stateIn(scope, SharingStarted.WhileSubscribed(), false)

    // KMK -->
    // Nullable progress: null means unknown. Start and stop reset it so a new
    // run never inherits the previous run's last value.
    private val _progress = MutableStateFlow<Float?>(null)
    val progress: StateFlow<Float?> = _progress.asStateFlow()

    suspend fun start() {
        _progress.value = null
        _isRunning.emit(true)
    }

    open suspend fun stop() {
        _progress.value = null
        _isRunning.emit(false)
    }

    suspend fun updateProgress(progress: Float) {
        _progress.emit(if (progress.isFinite()) progress else null)
    }
    // KMK <--
}

class LibraryUpdateStatus(private val recent: RecentFinds? = null) : BannerProgressStatus() {
    /** What a library update is doing, or how the last one ended. */
    sealed interface Run {
        val userStarted: Boolean

        /** It looks for new chapters. MangaDex follows and favourites run through the same job and find none. */
        val chapters: Boolean get() = true

        /** What the update right before it had found, when there was one. None of it counts for this one. */
        val earlier: EarlierFinds? get() = null

        data object Idle : Run { override val userStarted = false }

        /** [total] is 0 until the titles are known. */
        data class Working(
            override val userStarted: Boolean,
            val done: Int = 0,
            val total: Int = 0,
            /** In the order they were found. */
            val finds: List<UpdateFind> = emptyList(),
            val misses: List<UpdateMiss> = emptyList(),
            override val chapters: Boolean = true,
            /** Titles of what was asked for that the update settings leave out. They are not in [total]. */
            val leftOut: Int = 0,
            override val earlier: EarlierFinds? = null,
        ) : Run

        /** The run went through. [missed] of [total] titles could not be checked, also when that is every one of them. */
        class Done(
            override val userStarted: Boolean,
            val missed: Int = 0,
            val total: Int = 0,
            val finds: List<UpdateFind> = emptyList(),
            val misses: List<UpdateMiss> = emptyList(),
            override val chapters: Boolean = true,
            val leftOut: Int = 0,
            override val earlier: EarlierFinds? = null,
        ) : Run

        /** The run itself broke off before it was through. What it got to is in [finds] and [misses], and [reason] says why, when it can. */
        class Failed(
            override val userStarted: Boolean,
            val missed: Int = 0,
            val finds: List<UpdateFind> = emptyList(),
            val misses: List<UpdateMiss> = emptyList(),
            override val chapters: Boolean = true,
            val reason: MissReason? = null,
            override val earlier: EarlierFinds? = null,
        ) : Run
    }

    private val _run = MutableStateFlow<Run>(Run.Idle)
    val run = _run.asStateFlow()

    private val _refused = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Someone asked for an update while one was running or waiting. */
    val refused = _refused.asSharedFlow()

    suspend fun start(userStarted: Boolean, chapters: Boolean = true) {
        val earlier = if (chapters) lookBack() else null
        counted = 0
        _run.value = Run.Working(userStarted, chapters = chapters, earlier = earlier)
        start()
    }

    /** Reads what the last update found, so that [earlier] has it at once. */
    suspend fun lookBack(): EarlierFinds? = try {
        recent?.load()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // An update never fails over what is only there to look at.
        logcat(LogPriority.WARN, e) { "Could not read what the last update found" }
        null
    }

    /** What an update that starts now shows of the one before it. */
    fun earlier(): EarlierFinds? = recent?.current()

    private var counted = 0

    /** A later batch of the same selection: the run on show goes on as it is, with what it found, counting from [after] titles. */
    fun handOn(after: Int) {
        counted = after
        _run.update { if (it is Run.Working) it.copy(done = after, total = after) else it }
    }

    fun count(done: Int, total: Int) = _run.update { if (it is Run.Working) it.copy(done = counted + done, total = counted + total) else it }

    fun leftOut(titles: Int) = _run.update { if (it is Run.Working) it.copy(leftOut = titles) else it }

    fun found(find: UpdateFind) = _run.update { if (it is Run.Working) it.copy(finds = it.finds + find) else it }

    fun missed(miss: UpdateMiss) = _run.update { if (it is Run.Working) it.copy(misses = it.misses + miss) else it }

    fun finish(failed: Boolean, missed: Int = 0, reason: MissReason? = null) {
        val through = (_run.value as? Run.Working)?.takeIf { !failed && it.chapters && it.total > 0 }
        // Before anyone hears of the end: the next one may be asked for right then.
        through?.let { recent?.keep(it.finds) }
        end(failed, missed, reason)
    }

    private fun end(failed: Boolean, missed: Int, reason: MissReason?) = _run.update {
        when {
            it !is Run.Working -> it
            // A pass in which every title failed still went through: only those titles are tried again.
            failed -> Run.Failed(it.userStarted, missed, it.finds, it.misses, it.chapters, reason, it.earlier)
            else -> Run.Done(it.userStarted, missed, it.total, it.finds, it.misses, it.chapters, it.leftOut, it.earlier)
        }
    }

    fun refuse() {
        _refused.tryEmit(Unit)
    }

    /** Also the end of an update that was cancelled. */
    override suspend fun stop() {
        _run.update { if (it is Run.Working) Run.Idle else it }
        super.stop()
    }
}
class SyncStatus : BannerProgressStatus()
class BackupRestoreStatus : BannerProgressStatus()
