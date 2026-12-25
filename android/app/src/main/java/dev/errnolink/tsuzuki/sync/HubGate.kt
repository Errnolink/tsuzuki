package dev.errnolink.tsuzuki.sync

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean

internal data class HubAd(val id: String, val address: String, val instance: String)
internal data class HubReply(val id: String, val changed: Boolean)
internal data class HubContact(
    val network: String,
    val address: String,
    val id: String,
    val instance: String?,
    val cursor: Long,
    val changed: Boolean,
    val expires: Long,
) {
    suspend fun needsSync(current: Long, localChanges: suspend () -> Boolean) =
        changed && cursor == current || localChanges()
}

/** One decision point for foreground discovery, local pushes and periodic workers. */
internal class HubGate(private val now: () -> Long) {
    private val mutex = Mutex()
    @Volatile private var contact: HubContact? = null
    @Volatile private var scope = ""
    // The last announcement, so a later check still asks the PC at the address it named.
    private var sighting: HubAd? = null
    private var blockedInstance: String? = null
    @Volatile private var blockedUntil = 0L
    private var failures = 0
    private var nextAllowed = 0L
    private val retryAt = MutableStateFlow<Long?>(null)

    fun current(network: String?, address: String, id: String): HubContact? = contact?.takeIf {
        it.network == network && it.address == address && it.id == id && now() < it.expires
    }

    /** How long this PC is left alone after a failure on this network. */
    fun waitMs(network: String): Long =
        if (scope.startsWith("$network:")) (blockedUntil - now()).coerceAtLeast(0L) else 0L

    /** What to check: every announcement, the saved address when none comes, and again when a block runs out. */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun sightings(discovered: Flow<HubAd>): Flow<HubAd?> {
        val found = AtomicBoolean(false)
        return merge<HubAd?>(
            discovered.onEach { found.set(true) },
            flow<HubAd?> {
                delay(FALLBACK_MS)
                if (!found.get()) emit(null)
            },
            retryAt.transformLatest<Long?, HubAd?> { at ->
                if (at == null) return@transformLatest
                delay((at - now()).coerceAtLeast(0L))
                emit(null)
            },
        )
    }

    suspend fun observe(
        network: String?,
        address: String,
        id: String,
        cursor: Long,
        ad: HubAd?,
        onLink: (String) -> Boolean,
        probe: suspend (String) -> HubReply,
    ): HubContact? = mutex.withLock {
        if (network == null) return null
        if (ad != null && (if (id.isBlank()) ad.address != address else ad.id != id)) return null
        val key = "$network:${id.ifEmpty { address }}"
        if (scope != key) {
            scope = key
            sighting = null
            contact = null
            release()
        }
        val known = ad ?: sighting
        val target = known?.address ?: address
        if (!onLink(target)) return null
        sighting = known
        val blocked = now() < blockedUntil
        val previous = current(network, target, id)
        if (ad == null) {
            if (previous != null) return previous
            if (blocked) return null
        } else {
            if (blocked && ad.instance == blockedInstance) return null
            if (previous?.instance == ad.instance && previous.cursor == cursor) return previous
            if (previous != null && previous.instance == null && previous.cursor == cursor) {
                return previous.copy(instance = ad.instance).also { contact = it }
            }
        }
        delay((nextAllowed - now()).coerceAtLeast(0L))
        val result = try {
            probe(target)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            contact = null
            block(known?.instance)
            return null
        }
        if (id.isNotEmpty() && result.id != id || known != null && result.id != known.id) {
            contact = null
            block(known?.instance)
            return null
        }
        scope = "$network:${result.id.ifEmpty { target }}"
        retryAt.value = null
        return HubContact(network, target, result.id, known?.instance, cursor, result.changed, now() + LEASE_MS)
            .also { contact = it }
    }

    suspend fun lost(instance: String) = mutex.withLock {
        if (contact?.instance == instance) contact = null
        if (sighting?.instance == instance) sighting = null
    }

    /** Opening the app is a good moment to ask once more, whatever failed before. */
    suspend fun opened() = mutex.withLock {
        blockedUntil = 0
        retryAt.value = null
    }

    /** Any finished sync proves the PC is there, also one the reader started. */
    suspend fun succeeded() = mutex.withLock {
        release()
        if (contact?.let { now() < it.expires } != true) retryAt.value = now()
    }

    suspend fun changed(seen: HubContact, cursor: Long) = mutex.withLock {
        if (seen != contact) null else seen.copy(cursor = cursor, changed = true).also { contact = it }
    }

    suspend fun failed(seen: HubContact) = mutex.withLock {
        if (seen == contact) {
            contact = null
            block(seen.instance)
        }
    }

    suspend fun acknowledged(seen: HubContact, cursor: Long) = mutex.withLock {
        if (seen == contact) {
            contact = seen.copy(cursor = cursor, changed = false, expires = now() + LEASE_MS)
            if (SyncActivity.state.value.let { it is SyncActivity.Failed && !it.userStarted }) SyncActivity.idle()
            release()
        }
    }

    // A PC that announces itself anew is asked again after three seconds, any other after the block.
    private fun block(instance: String?) {
        blockedInstance = instance
        blockedUntil = now() + (BLOCK_MS shl failures.coerceAtMost(5)).coerceAtMost(MAX_BLOCK_MS)
        nextAllowed = now() + 3_000L
        failures++
        retryAt.value = blockedUntil
    }

    private fun release() {
        failures = 0
        blockedUntil = 0
        nextAllowed = 0
        retryAt.value = null
    }

    companion object {
        private const val LEASE_MS = 330_000L
        private const val FALLBACK_MS = 2_500L
        private const val BLOCK_MS = 30_000L
        private const val MAX_BLOCK_MS = 900_000L
    }
}
