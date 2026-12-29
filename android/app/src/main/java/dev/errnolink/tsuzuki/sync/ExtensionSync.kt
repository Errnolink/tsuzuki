package dev.errnolink.tsuzuki.sync

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.ContextCompat
import dev.errnolink.tsuzuki.sync.ExtensionSyncRules.Action
import dev.errnolink.tsuzuki.sync.ExtensionSyncRules.Change
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.extension.api.ExtensionApi
import dev.errnolink.tsuzuki.extension.ExtensionApkVerifier
import eu.kanade.tachiyomi.extension.model.Extension
import eu.kanade.tachiyomi.extension.util.ExtensionLoader
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.await
import eu.kanade.tachiyomi.util.system.cancelNotification
import eu.kanade.tachiyomi.util.system.notificationBuilder
import eu.kanade.tachiyomi.util.system.notify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import logcat.LogPriority
import mihon.domain.extension.interactor.GetExtensionStores
import mihon.domain.extension.model.ExtensionStore
import okhttp3.OkHttpClient
import okhttp3.Request
import tachiyomi.core.common.i18n.pluralStringResource
import tachiyomi.core.common.util.system.logcat
import tachiyomi.i18n.kmk.KMR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File

object ExtensionSync {
    private val app: Application get() = Injekt.get<Application>()
    private val extensionManager: ExtensionManager get() = Injekt.get<ExtensionManager>()
    private val getExtensionStores: GetExtensionStores get() = Injekt.get<GetExtensionStores>()
    private val syncPreferences: SyncPreferences get() = Injekt.get<SyncPreferences>()
    private val httpClient: OkHttpClient by lazy { Injekt.get<NetworkHelper>().client }
    private val api: ExtensionApi by lazy { ExtensionApi() }

    private val preferences: SharedPreferences
        get() = app.getSharedPreferences("extension_sync", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val storeLock = Any()

    @Serializable
    internal data class StoreState(
        val wantedAt: Map<String, Long> = emptyMap(),
        val tombstones: Map<String, Long> = emptyMap(),
        val fleetWanted: Map<String, BackupWantedExtension> = emptyMap(),
    ) {
        fun afterInstall(pkgName: String, now: Long) = copy(
            wantedAt = wantedAt + (pkgName to now),
            tombstones = tombstones - pkgName,
            fleetWanted = fleetWanted - pkgName,
        )

        /** An update is not a decision to keep an extension that another device removed. */
        fun afterUpdate(pkgName: String, now: Long) =
            if (pkgName in tombstones) this else afterInstall(pkgName, now)

        /** Stamps extensions seen for the first time; one that was removed meanwhile stays removed. */
        fun withFirstSeen(firstSeen: Map<String, Long>) =
            copy(wantedAt = firstSeen.filterKeys { it !in tombstones } + wantedAt)

        /**
         * Takes over what a reconcile resolved. Installs and uninstalls recorded while it ran are
         * newer than its result and win over it.
         */
        fun afterReconcile(
            resolved: Map<String, ExtensionSyncRules.PkgResolution>,
            installedBySync: Set<String>,
            installedBefore: Set<String>,
        ): StoreState {
            val wantedAt = wantedAt.toMutableMap()
            val tombstones = tombstones.toMutableMap()
            val fleetWanted = fleetWanted.toMutableMap()
            resolved.forEach { (pkg, resolution) ->
                when (resolution) {
                    is ExtensionSyncRules.PkgResolution.Wanted -> {
                        if ((tombstones[pkg] ?: 0L) > resolution.entry.updatedAt) return@forEach
                        fleetWanted[pkg] = resolution.entry
                        tombstones.remove(pkg)
                        if (pkg in installedBySync) {
                            wantedAt[pkg] = resolution.entry.updatedAt
                        } else if (pkg in installedBefore) {
                            wantedAt[pkg] = maxOf(wantedAt[pkg] ?: 0L, resolution.entry.updatedAt)
                        }
                    }

                    is ExtensionSyncRules.PkgResolution.Tombstoned -> {
                        if ((wantedAt[pkg] ?: 0L) > resolution.deletedAt) return@forEach
                        tombstones[pkg] = maxOf(tombstones[pkg] ?: 0L, resolution.deletedAt)
                        fleetWanted.remove(pkg)
                        wantedAt.remove(pkg)
                    }
                }
            }
            return StoreState(wantedAt, tombstones, fleetWanted)
        }
    }

    fun isEnabled(): Boolean = syncPreferences.syncExtensions().get()

    fun hasLocalInstallConsent(prefs: SyncPreferences = syncPreferences): Boolean =
        prefs.syncExtensions().get() && prefs.syncExtensionInstallConsent().get()

    fun setLocalInstallConsent(granted: Boolean, prefs: SyncPreferences = syncPreferences) {
        prefs.syncExtensionInstallConsent().set(granted)
    }

    fun launchReconcile() {
        if (!isEnabled()) return
        scope.launch {
            runCatching { reconcile(null) }
                .onFailure { logcat(LogPriority.WARN, it) { "Wanted-extension reconcile failed" } }
        }
    }

    private fun readStore(): StoreState =
        runCatching {
            preferences.getString("state", null)?.let { json.decodeFromString(StoreState.serializer(), it) }
        }.getOrNull() ?: StoreState()

    private fun writeStore(state: StoreState) {
        preferences.edit().putString("state", json.encodeToString(StoreState.serializer(), state)).apply()
    }

    internal fun trustedReposFrom(stores: List<ExtensionStore>): Map<String, String> =
        stores
            .filter { it.isTrustedForExtensions }
            .associate { it.indexUrl.lowercase() to it.signingKey }

    suspend fun trustedRepos(): Map<String, String> = trustedReposFrom(getExtensionStores.get())

    /** The section for a sync. */
    suspend fun buildSection(): BackupWantedExtensions? = buildSection(forFile = false)

    /**
     * The section for a backup file: every installed extension, whether or not extensions sync. It only
     * names them; what a restore does with it is still up to the device that restores.
     */
    suspend fun buildFileSection(): BackupWantedExtensions? = buildSection(forFile = true)

    private suspend fun buildSection(forFile: Boolean): BackupWantedExtensions? {
        val (section, firstSeen) = sectionFrom(
            state = synchronized(storeLock) { readStore() },
            installed = extensionManager.installedExtensionsFlow.value,
            stores = getExtensionStores.get(),
            syncUninstalls = syncPreferences.syncUninstalls().get(),
            now = System.currentTimeMillis(),
            forFile = forFile,
        )
        if (firstSeen.isNotEmpty()) {
            synchronized(storeLock) { writeStore(readStore().withFirstSeen(firstSeen)) }
        }
        return section
    }

    /**
     * The section to publish, and the time stamps of extensions it lists for the first time.
     *
     * With [forFile] it also lists an installed extension that another device removed, or whose store
     * still waits for approval here.
     */
    internal fun sectionFrom(
        state: StoreState,
        installed: List<Extension.Installed>,
        stores: List<ExtensionStore>,
        syncUninstalls: Boolean,
        now: Long,
        forFile: Boolean = false,
    ): Pair<BackupWantedExtensions?, Map<String, Long>> {
        val installedPkgs = installed.map { it.pkgName }.toSet()
        val firstSeen = mutableMapOf<String, Long>()
        val wanted =
            installed
                .asSequence()
                .filterNot { ExtensionSyncRules.isBuiltIn(it.pkgName) }
                // Another device removed it and it is still here only because this device keeps
                // its extensions. Publishing it would undo that removal everywhere.
                .filterNot { !forFile && it.pkgName in state.tombstones }
                .mapNotNull { ext ->
                    val store = storeFor(ext, stores, forFile) ?: return@mapNotNull null
                    val pkg = ext.pkgName
                    val at = state.wantedAt[pkg] ?: now.also { firstSeen[pkg] = it }
                    BackupWantedExtension(
                        pkgName = pkg,
                        repoIndexUrl = store.indexUrl,
                        signingFingerprint = store.signingKey,
                        versionCode = ext.versionCode,
                        updatedAt = at,
                        versionName = ext.versionName,
                    )
                }.associateBy { it.pkgName }

        val fleetOnly =
            state.fleetWanted.filterKeys {
                it !in installedPkgs && !ExtensionSyncRules.isBuiltIn(it)
            }
        val allWanted = (wanted + fleetOnly).values.toList()

        val tombstones = state.tombstones - wanted.keys

        if (allWanted.isEmpty() && tombstones.isEmpty()) return null to firstSeen
        return BackupWantedExtensions(
            wanted = allWanted,
            tombstones = tombstones.map { BackupExtensionTombstone(it.key, it.value) },
            syncUninstalls = syncUninstalls,
        ) to firstSeen
    }

    private fun storeFor(
        extension: Extension.Installed,
        stores: List<ExtensionStore>,
        orWaiting: Boolean,
    ): ExtensionStore? {
        extension.store?.takeIf { it.isTrustedForExtensions }?.let { return it }
        val signedBy = stores.filter { it.signingKey.equals(extension.signatureHash, ignoreCase = true) }
        return signedBy.firstOrNull { it.isTrustedForExtensions }
            ?: signedBy.firstOrNull { orWaiting && it.hasValidSigningKey }
    }

    fun recordInstall(pkgName: String) {
        if (ExtensionSyncRules.isBuiltIn(pkgName)) return
        synchronized(storeLock) {
            writeStore(readStore().afterInstall(pkgName, System.currentTimeMillis()))
        }
    }

    fun recordUpdate(pkgName: String) {
        if (ExtensionSyncRules.isBuiltIn(pkgName)) return
        synchronized(storeLock) {
            writeStore(readStore().afterUpdate(pkgName, System.currentTimeMillis()))
        }
    }

    fun recordUninstall(pkgName: String) {
        if (ExtensionSyncRules.isBuiltIn(pkgName)) return
        synchronized(storeLock) {
            val state = readStore()
            writeStore(
                state.copy(
                    wantedAt = state.wantedAt - pkgName,
                    tombstones = state.tombstones + (pkgName to System.currentTimeMillis()),
                    fleetWanted = state.fleetWanted - pkgName,
                ),
            )
        }
    }

    suspend fun reconcile(remote: BackupWantedExtensions?): List<Change> {
        if (!isEnabled()) return emptyList()
        return mutex.withLock {
            val local = buildSection() ?: BackupWantedExtensions()
            val installed = extensionManager.installedExtensionsFlow.value.associateBy { it.pkgName }
            val stores = getExtensionStores.get()
            val (resolved, changes) = reconcileWith(
                local = local,
                remote = remote,
                installed = installed,
                stores = stores,
                syncPrefs = syncPreferences,
                fetchCatalog = {
                    runCatching { api.findExtensions() }.getOrElse {
                        logcat(LogPriority.WARN, it) { "Extension catalog refresh failed" }
                        extensionManager.availableExtensionsFlow.value
                    }
                },
                cachedCatalog = { extensionManager.availableExtensionsFlow.value },
                uninstall = { ext -> extensionManager.uninstallExtension(ext) },
                installBatch = { candidates ->
                    val batchChanges = mutableListOf<Change>()
                    showInstallProgress(candidates.size, 0)
                    candidates.forEachIndexed { index, availableExt ->
                        batchChanges.add(installPrivately(availableExt, stores))
                        showInstallProgress(candidates.size, index + 1)
                    }
                    app.cancelNotification(Notifications.ID_EXTENSION_SYNC)
                    batchChanges
                },
            )

            updateStoreFromResolution(resolved, changes, installed.keys)
            syncPreferences.extensionsNotInstalled().set(ExtensionSyncRules.notInstalled(resolved, changes))

            logcat(LogPriority.INFO) {
                "Wanted-extension reconcile: " +
                    changes.joinToString { "${it.action} ${it.pkgName}${it.reason?.let { r -> " ($r)" }.orEmpty()}" }
                        .ifEmpty { "no changes" }
            }
            changes
        }
    }

    internal suspend fun reconcileWith(
        local: BackupWantedExtensions,
        remote: BackupWantedExtensions?,
        installed: Map<String, Extension.Installed>,
        stores: List<ExtensionStore>,
        syncPrefs: SyncPreferences,
        fetchCatalog: suspend () -> List<Extension.Available>,
        cachedCatalog: () -> List<Extension.Available>,
        uninstall: suspend (Extension.Installed) -> Unit,
        installBatch: suspend (List<Extension.Available>) -> List<Change>,
    ): Pair<Map<String, ExtensionSyncRules.PkgResolution>, List<Change>> {
        if (!syncPrefs.syncExtensions().get()) {
            return emptyMap<String, ExtensionSyncRules.PkgResolution>() to emptyList()
        }
        val resolved = ExtensionSyncRules.mergeSections(local, remote)
        val installedForRules = installed.values.associate {
            it.pkgName to ExtensionSyncRules.InstalledExtension(it.pkgName, it.versionCode)
        }
        val trusted = trustedReposFrom(stores)
        val allowInstalls = hasLocalInstallConsent(syncPrefs)
        // Always honor this device's explicit local preference; never let remote payload force uninstalls.
        val allowUninstalls = syncPrefs.syncUninstalls().get()

        val needsCatalog = allowInstalls && resolved.any { (pkg, state) ->
            state is ExtensionSyncRules.PkgResolution.Wanted &&
                pkg !in installed &&
                !ExtensionSyncRules.isBuiltIn(pkg)
        }
        val available = if (needsCatalog) fetchCatalog() else cachedCatalog()
        val catalog = available.associate {
            it.pkgName to ExtensionSyncRules.CatalogEntry(
                storeIndexUrl = it.store.indexUrl,
                hasDownloadUrl = it.apkUrl.isNotBlank(),
            )
        }

        val planned =
            ExtensionSyncRules.planChanges(
                resolved = resolved,
                installed = installedForRules,
                catalog = catalog,
                trustedRepos = trusted,
                syncUninstalls = allowUninstalls,
                allowInstalls = allowInstalls,
            ).associateBy { it.pkgName }

        val heldTombstones = local.tombstones.associate { it.pkgName to it.deletedAt }
        val changes = mutableListOf<Change>()
        val installCandidates = mutableListOf<Extension.Available>()

        resolved.forEach { (pkg, state) ->
            when (state) {
                is ExtensionSyncRules.PkgResolution.Wanted -> {
                    if (!installed.containsKey(pkg) && !ExtensionSyncRules.isBuiltIn(pkg)) {
                        val plan = planned[pkg]
                        if (plan != null) {
                            changes.add(plan)
                        } else if (!allowInstalls) {
                            changes.add(Change(pkg, Action.SKIPPED, ExtensionSyncRules.REASON_CONSENT_REQUIRED))
                        } else {
                            val candidate = available.firstOrNull {
                                it.pkgName == pkg &&
                                    it.store.isTrustedForExtensions &&
                                    it.store.indexUrl.equals(state.entry.repoIndexUrl, ignoreCase = true)
                            }
                            if (candidate != null) {
                                installCandidates.add(candidate)
                            } else {
                                changes.add(Change(pkg, Action.SKIPPED, ExtensionSyncRules.REASON_NOT_IN_REPO))
                            }
                        }
                    }
                }

                is ExtensionSyncRules.PkgResolution.Tombstoned -> {
                    val ext = installed[pkg]
                    if (ext != null && !ExtensionSyncRules.isBuiltIn(pkg)) {
                        val plan = planned[pkg]
                        if (plan != null) {
                            changes.add(plan)
                        } else if (!allowUninstalls) {
                            changes.add(Change(pkg, Action.SKIPPED, ExtensionSyncRules.REASON_UNINSTALLS_DISABLED))
                        } else if (ext.isShared && (heldTombstones[pkg] ?: 0L) >= state.deletedAt) {
                            // Android asks the user about a shared extension. This removal is already
                            // known here, so asking again would repeat a dialog the user cancelled.
                            changes.add(Change(pkg, Action.SKIPPED, ExtensionSyncRules.REASON_UNINSTALL_ALREADY_ASKED))
                        } else {
                            changes.add(
                                runCatching { uninstall(ext) }
                                    .fold(
                                        { Change(pkg, Action.UNINSTALLED) },
                                        { e ->
                                            logcat(LogPriority.WARN, e) { "Failed to uninstall tombstoned extension $pkg" }
                                            Change(pkg, Action.FAILED, e.message)
                                        },
                                    ),
                            )
                        }
                    }
                }
            }
        }

        if (allowInstalls && installCandidates.isNotEmpty()) {
            changes.addAll(installBatch(installCandidates))
        }

        return resolved to changes
    }

    private fun updateStoreFromResolution(
        resolved: Map<String, ExtensionSyncRules.PkgResolution>,
        changes: List<Change>,
        installedBefore: Set<String>,
    ) {
        val installedBySync = changes.filter { it.action == Action.INSTALLED }.map { it.pkgName }.toSet()
        synchronized(storeLock) {
            writeStore(readStore().afterReconcile(resolved, installedBySync, installedBefore))
        }
    }

    private suspend fun installPrivately(
        available: Extension.Available,
        approvedStores: List<ExtensionStore>,
    ): Change = installPrivatelyWith(
        context = app,
        client = httpClient,
        available = available,
        approvedStores = approvedStores,
    )

    internal suspend fun installPrivatelyWith(
        context: Context,
        client: OkHttpClient,
        available: Extension.Available,
        approvedStores: List<ExtensionStore>,
    ): Change {
        if (!ExtensionApkVerifier.canStage(available.pkgName, available.pkgName)) {
            return Change(available.pkgName, Action.FAILED, ExtensionSyncRules.REASON_INSTALL_FAILED)
        }
        val tmpFile = File(context.cacheDir, "ext_sync_${available.pkgName}.apk")
        return try {
            val request = Request.Builder().url(available.apkUrl).build()
            client.newCall(request).await().use { response ->
                if (!response.isSuccessful) {
                    return Change(available.pkgName, Action.FAILED, "HTTP ${response.code}")
                }
                response.body.byteStream().use { input ->
                    tmpFile.outputStream().use { input.copyTo(it) }
                }
            }
            if (
                ExtensionLoader.installPrivateExtensionFile(
                    context = context,
                    file = tmpFile,
                    expectedPkgName = available.pkgName,
                    expectedSigningKey = available.store.signingKey,
                    expectedStoreIndexUrl = available.store.indexUrl,
                    approvedStores = approvedStores,
                )
            ) {
                Change(available.pkgName, Action.INSTALLED)
            } else {
                Change(available.pkgName, Action.FAILED, ExtensionSyncRules.REASON_INSTALL_FAILED)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "Failed to install wanted extension ${available.pkgName}" }
            Change(available.pkgName, Action.FAILED, e.message)
        } finally {
            tmpFile.delete()
        }
    }

    private fun showInstallProgress(total: Int, progress: Int) {
        val builder = app.notificationBuilder(Notifications.CHANNEL_EXT_SYNC) {
            setSmallIcon(R.drawable.ic_tsuzuki)
            setColor(ContextCompat.getColor(app, R.color.ic_launcher))
            setContentTitle(app.pluralStringResource(KMR.plurals.ext_sync_installing, total, total))
            setProgress(total, progress, false)
            setOngoing(true)
            setOnlyAlertOnce(true)
        }
        app.notify(Notifications.ID_EXTENSION_SYNC, builder.build())
    }
}
