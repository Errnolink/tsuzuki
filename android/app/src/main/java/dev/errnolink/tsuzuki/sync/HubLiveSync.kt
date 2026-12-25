package dev.errnolink.tsuzuki.sync

import android.content.Context
import android.net.Network
import android.os.SystemClock
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.sync.SyncDataJob
import eu.kanade.tachiyomi.data.sync.SyncManager
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.await
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.mapNotNull
import mihon.core.migration.Migrator
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.Headers
import okhttp3.OkHttpClient
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.concurrent.TimeUnit
import kotlin.random.Random

class HubLiveSync(
    private val context: Context,
    private val syncPreferences: SyncPreferences = Injekt.get(),
    private val random: Random = Random.Default,
) : DefaultLifecycleObserver {

    private var loop: Job? = null

    override fun onStart(owner: LifecycleOwner) {
        loop?.cancel()
        loop = owner.lifecycleScope.launch(Dispatchers.IO) { watch() }
    }

    override fun onStop(owner: LifecycleOwner) {
        loop?.cancel()
        loop = null
    }

    private suspend fun watch() {
        Migrator.await()
        gate.opened()
        combine(
            syncPreferences.syncService().changes(),
            syncPreferences.clientHost().changes(),
            syncPreferences.clientAPIKey().changes(),
            syncPreferences.paired.changes(),
        ) { service, host, key, _ -> Triple(service, host to key, syncPreferences.isPairedHub()) }
            .distinctUntilChanged().collectLatest { (service, _, paired) ->
            if (service != SyncManager.SyncService.SYNCYOMI.value) return@collectLatest
            if (!paired) {
                watchServer()
                return@collectLatest
            }
            val lan = HubLan(context)
            lan.networks().collectLatest { network ->
                if (network != null) {
                    contacts(lan, network, syncPreferences).collectLatest { seen ->
                        SyncDataJob.startNow(context)
                        // mDNS reports every published cursor change. Only old PCs
                        // and filtered networks need the compatibility long poll.
                        if (seen.instance == null) waitWhilePresent(lan, network, seen)
                    }
                }
            }
        }
    }

    internal suspend fun waitWhilePresent(lan: HubLan, network: Network, first: HubContact) {
        val probe = HubProbe(lan.sockets(network))
        var seen = first
        while (lan.active() == network && currentCoroutineContext().isActive) {
            if (seen.changed) {
                withTimeoutOrNull(CATCH_UP_TIMEOUT_MS) {
                    syncPreferences.syncCursor().changes().first { it != seen.cursor }
                }
            }
            // Never open a second request during the app-open check.
            delay(WAIT_SECONDS * 1000L)
            seen = gate.current(lan.key(network), first.address, first.id) ?: return
            if (seen.instance != null) return
            val cursor = syncPreferences.syncCursor().get()
            val reply = try {
                probe.version(first.address, syncPreferences.clientAPIKey().get(), cursor, hold = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (network == lan.active()) SyncHealth(syncPreferences).probeFailed(e, announced = true)
                gate.failed(seen)
                return
            }
            if (reply.id != first.id) return
            if (reply.changed) {
                val updated = gate.changed(seen, cursor)
                if (updated == null) {
                    // A reader sync may acknowledge this same PC while its held request is in flight.
                    // The contact copy is newer, not a lost hub; keep watching it.
                    seen = gate.current(lan.key(network), first.address, first.id) ?: return
                    if (seen.instance != null) return
                    continue
                }
                seen = updated
                SyncDataJob.startNow(context)
            } else {
                gate.acknowledged(seen, cursor)
            }
        }
    }

    // Plain SyncYomi servers retain their existing capability and version-wait behaviour.
    private suspend fun watchServer() {
        var failures = 0
        var capsChecked = false
        while (currentCoroutineContext().isActive && !syncPreferences.isPairedHub()) {
            if (!capsChecked && syncPreferences.syncService().get() == SyncManager.SyncService.SYNCYOMI.value) {
                capsChecked = try {
                    refreshCaps()
                    true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    false
                }
            }
            if (!liveSyncAvailable()) {
                delay(IDLE_RECHECK_MS)
                continue
            }
            val cursor = syncPreferences.syncCursor().get()
            val seq = try {
                waitForHubChange(cursor)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failures++
                delay(retryDelayMs(failures, random))
                continue
            }
            if (seq == null || seq <= cursor) {
                failures = 0
                continue
            }
            try {
                SyncDataJob.startNow(context)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failures++
                delay(retryDelayMs(failures, random))
                continue
            }
            val advanced = withTimeoutOrNull(CATCH_UP_TIMEOUT_MS) {
                syncPreferences.syncCursor().changes().first { it >= seq }
            } != null
            if (advanced) {
                failures = 0
            } else {
                failures++
                delay(retryDelayMs(failures, random))
            }
        }
    }

    private fun liveSyncAvailable(): Boolean =
        syncPreferences.syncService().get() == SyncManager.SyncService.SYNCYOMI.value &&
            syncPreferences.syncCursor().get() > 0 &&
            syncPreferences.syncCaps().get().split(',').any { it.trim() == CAP_VERSION_WAIT }

    private suspend fun refreshCaps() {
        val host = syncPreferences.clientHost().get().trim().trimEnd('/')
        val request = GET(
            url = "$host/api/sync/v2/capabilities",
            headers = Headers.Builder().add("X-API-Token", syncPreferences.clientAPIKey().get()).build(),
        )
        val caps = client.newCall(request).await().use { response ->
            check(response.isSuccessful) { "Hub capabilities failed (HTTP ${response.code})" }
            Json.parseToJsonElement(response.body.string()).jsonObject["caps"]?.jsonArray
                ?.mapNotNull { it.jsonPrimitive.contentOrNull }
                ?: return
        }
        syncPreferences.syncCaps().set(caps.joinToString(","))
    }

    private suspend fun waitForHubChange(cursor: Long): Long? {
        val host = syncPreferences.clientHost().get().trim().trimEnd('/')
        val request = GET(
            url = "$host/api/sync/v2/version?since=$cursor&wait=$WAIT_SECONDS",
            headers = Headers.Builder().add("X-API-Token", syncPreferences.clientAPIKey().get()).build(),
        )
        return client.newCall(request).await().use { response ->
            check(response.isSuccessful) { "Hub version wait failed (HTTP ${response.code})" }
            Json.parseToJsonElement(response.body.string()).jsonObject["seq"]?.jsonPrimitive?.longOrNull
        }
    }

    companion object {
        internal val gate = HubGate(SystemClock::elapsedRealtime)

        private fun contacts(lan: HubLan, network: Network, prefs: SyncPreferences): Flow<HubContact> {
            val probe = HubProbe(lan.sockets(network))
            return gate.sightings(lan.discover(network, gate::lost)).mapNotNull { ad ->
                val address = prefs.clientHost().get()
                val id = prefs.hubId.get()
                val cursor = prefs.syncCursor().get()
                val token = prefs.clientAPIKey().get()
                val seen = gate.observe(
                    lan.key(network), address, id, cursor, ad,
                    onLink = { lan.onLink(network, it) },
                    probe = { target ->
                        try {
                            probe.checkPeer(target, id, token, cursor)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            if (network == lan.active()) SyncHealth(prefs).probeFailed(e, announced = ad != null)
                            throw e
                        }
                    },
                ) ?: return@mapNotNull null
                if (!prefs.isPairedHub() || prefs.clientHost().get() != address || prefs.clientAPIKey().get() != token ||
                    network != lan.active()
                ) return@mapNotNull null
                if (seen.id.isNotEmpty() && (id != seen.id || address != seen.address)) {
                    prefs.rememberHub(seen.id, seen.address)
                }
                seen
            }.distinctUntilChanged()
        }

        /** The PC as last seen, or looked for again when that was too long ago. */
        internal suspend fun forWorker(context: Context, prefs: SyncPreferences): HubContact? {
            val lan = HubLan(context)
            val network = lan.active() ?: return null
            return gate.current(lan.key(network), prefs.clientHost().get(), prefs.hubId.get())
                ?: withTimeoutOrNull(8_000L) { contacts(lan, network, prefs).firstOrNull() }
        }

        /** Null when no paired PC can be near; otherwise how long to leave it alone before the next try. */
        internal fun pushDelayMs(context: Context): Long? {
            val lan = HubLan(context)
            return lan.active()?.let { gate.waitMs(lan.key(it)) }
        }

        private const val CAP_VERSION_WAIT = "version-wait"
        private const val WAIT_SECONDS = 25
        private const val IDLE_RECHECK_MS = 30_000L
        private const val CATCH_UP_TIMEOUT_MS = 60_000L
        private const val MAX_RETRY_MS = 60_000L

        internal fun retryDelayMs(failures: Int, random: Random): Long {
            val cap = (2_500L shl failures.coerceIn(1, 5)).coerceAtMost(MAX_RETRY_MS)
            return random.nextLong(2_500L, cap + 1)
        }

        private val client by lazy {
            OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(WAIT_SECONDS + 15L, TimeUnit.SECONDS)
                .build()
        }
    }
}
