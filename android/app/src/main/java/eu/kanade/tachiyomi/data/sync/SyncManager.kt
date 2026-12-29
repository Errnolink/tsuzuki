package eu.kanade.tachiyomi.data.sync

import android.content.Context
import dev.errnolink.tsuzuki.data.track.withoutTrackerLogins
import eu.kanade.domain.sync.SyncPreferences
import dev.errnolink.tsuzuki.data.library.UpdateFind
import dev.errnolink.tsuzuki.data.library.broughtTitles
import eu.kanade.tachiyomi.data.backup.BackupNotifier
import eu.kanade.tachiyomi.data.backup.create.BackupCreator
import eu.kanade.tachiyomi.data.backup.create.BackupOptions
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.restore.BackupRestorer
import eu.kanade.tachiyomi.data.backup.restore.RestoreOptions
import dev.errnolink.tsuzuki.sync.ExtensionSync
import dev.errnolink.tsuzuki.sync.HubContact
import dev.errnolink.tsuzuki.sync.HubLan
import dev.errnolink.tsuzuki.sync.PartialRestore
import dev.errnolink.tsuzuki.sync.SyncRestoreFailure
import dev.errnolink.tsuzuki.sync.SyncedCopies
import dev.errnolink.tsuzuki.sync.UnchangedRemoteManga
import eu.kanade.tachiyomi.data.SyncStatus
import eu.kanade.tachiyomi.data.backup.restore.restorers.CategoriesRestorer
import eu.kanade.tachiyomi.data.sync.service.GoogleDriveSyncService
import dev.errnolink.tsuzuki.data.merge.graph.OriginKey
import dev.errnolink.tsuzuki.data.merge.graph.carriedManifest
import dev.errnolink.tsuzuki.data.merge.store.MergeStoreSwitch
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.sync.merge.MergeWire
import exh.source.MERGED_SOURCE_ID
import eu.kanade.tachiyomi.data.sync.service.SyncService as SyncServiceProvider
import eu.kanade.tachiyomi.data.sync.service.SyncData
import eu.kanade.tachiyomi.data.sync.service.SyncResult
import eu.kanade.tachiyomi.data.sync.service.SyncYomiSyncService
import eu.kanade.tachiyomi.data.sync.service.WebDavSyncService
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import logcat.LogPriority
import logcat.logcat
import tachiyomi.core.common.util.system.logcat
import tachiyomi.data.DatabaseHandler
import tachiyomi.data.manga.MangaMapper.mapManga
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.manga.model.Manga
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.Date

/**
 * A manager to handle synchronization tasks in the app, such as updating
 * sync preferences and performing synchronization with a remote server.
 *
 * @property context The application context.
 */
class SyncManager(
    private val context: Context,
    private val userStarted: Boolean,
    private val handler: DatabaseHandler = Injekt.get(),
    private val syncPreferences: SyncPreferences = Injekt.get(),
    private var json: Json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    },
) {
    private val backupCreator: BackupCreator = BackupCreator(context, false)
    private val notifier: SyncNotifier = SyncNotifier(context, visible = userStarted)
    private val categoriesRestorer: CategoriesRestorer = CategoriesRestorer()

    /** Whether the server has answered in this run, so a later failure isn't just a server that is off. */
    internal var answered = false
        private set

    /** Titles of the library for which the other devices sent new chapters. */
    internal var brought: List<UpdateFind> = emptyList()
        private set

    // KMK -->
    private val syncStatus: SyncStatus = Injekt.get()
    // KMK <--

    enum class SyncService(val value: Int) {
        NONE(0),
        SYNCYOMI(1),
        GOOGLE_DRIVE(2),
        // KMK -->
        WEB_DAV(3),
        // KMK <--
        ;

        companion object {
            fun fromInt(value: Int) = entries.firstOrNull { it.value == value } ?: NONE
        }
    }

    private fun options(): BackupOptions {
        val syncOptions = syncPreferences.getSyncSettings()
        return BackupOptions(
            libraryEntries = syncOptions.libraryEntries,
            categories = syncOptions.categories,
            chapters = syncOptions.chapters,
            tracking = syncOptions.tracking,
            history = syncOptions.history,
            extensionStores = syncOptions.extensionStores,
            appSettings = syncOptions.appSettings,
            sourceSettings = syncOptions.sourceSettings,
            privateSettings = syncOptions.privateSettings,

            // SY -->
            customInfo = syncOptions.customInfo,
            readEntries = syncOptions.readEntries,
            savedSearchesFeeds = syncOptions.savedSearchesFeeds,
            // SY <--
        )

    }

    private suspend fun chapterCounts() = Injekt.get<GetLibraryManga>().await().map { it.manga to it.totalChapters }.distinctBy { it.first.id }

    internal suspend fun needsHubSync(seen: HubContact): Boolean {
        val cursor = syncPreferences.syncCursor().get()
        return seen.needsSync(cursor) {
            val work = localSyncWork(options())
            cursor == 0L && syncPreferences.lastFullSync().get() == 0L ||
                syncPreferences.fullSyncRequested().get() || work.localStamps || work.digestsChanged || work.tombstonesPending
        }
    }

    internal suspend fun syncData(seen: HubContact?) {
        handler.await(inTransaction = true) {
            mangasQueries.resetIsSyncing()
            chaptersQueries.resetIsSyncing()
            categoriesQueries.resetIsSyncing()
        }
        val backupOptions = options()

        // Handle sync based on the selected service
        val syncService = when (val syncService = SyncService.fromInt(syncPreferences.syncService().get())) {
            SyncService.SYNCYOMI -> {
                val sockets = seen?.let {
                    val lan = HubLan(context)
                    val active = lan.active()
                    if (active == null || lan.key(active) != it.network || it.id != syncPreferences.hubId.get() ||
                        it.address != syncPreferences.clientHost().get()
                    ) throw java.io.IOException("Hub network changed")
                    lan.sockets(active)
                }
                SyncYomiSyncService(
                    context,
                    json,
                    syncPreferences,
                    notifier,
                    hubSockets = sockets,
                )
            }

            SyncService.GOOGLE_DRIVE -> {
                if (!eu.kanade.tachiyomi.data.sync.service.GoogleDriveService.isConfigured(context)) {
                    syncPreferences.syncService().set(SyncService.NONE.value)
                    null
                } else {
                    GoogleDriveSyncService(context, json, syncPreferences)
                }
            }

            // KMK -->
            SyncService.WEB_DAV -> {
                WebDavSyncService(context, json, syncPreferences, notifier)
            }
            // KMK <--

            else -> {
                logcat(LogPriority.ERROR) { "Invalid sync service type: $syncService" }
                null
            }
        } ?: return

        // KMK -->
        if (syncService is SyncYomiSyncService) syncPreferences.prepareSyncIdentity()
        // R2 idle skip: when the hub's version equals our cursor and nothing local
        // needs pushing, skip the manga backup build and the merge request entirely.
        if (syncService is SyncYomiSyncService && seen == null) {
            val cursor = syncPreferences.syncCursor().get()
            val hubVersion = syncService.probeHubVersion()
            answered = hubVersion != null
            if (hubVersion != null && syncIsSkippable(hubVersion, cursor, localSyncWork(backupOptions))) {
                logcat(LogPriority.INFO) {
                    "Sync skipped: hub version $hubVersion matches cursor $cursor, nothing to push"
                }
                syncPreferences.lastSyncTimestamp().set(Date().time)
                return
            }
        }
        // KMK <--

        val identity = if (syncService is SyncYomiSyncService) syncPreferences.currentSyncIdentity() else ""
        val startCursor = syncPreferences.syncCursor().get()
        // Decided once, before anything is collected: the backup, the upload and the acknowledgement all follow it.
        val plan = uploadPlan()
        val snapshotStartedAt = plan.startedAt
        // KMK -->
        // A delta sync only rides manga with local work since the last acked push —
        // the same keeps selectSyncDelta applies, decided per manga from watermark
        // stamps (manga row stamp, or any chapter stamp: reads bump chapter rows
        // only). Building just the candidates keeps the merge request off the
        // multi-minute full-library backup path (b28 stall: PC write -> phone sat in
        // the backup build, merge reached the hub minutes late).
        val databaseManga = if (syncService is SyncYomiSyncService && !plan.full) {
            val stamped = handler.awaitList { chaptersQueries.mangaIdsWithChapterStampSince(plan.since) }.toHashSet()
            getAllMangaThatNeedsSync().filter { manga ->
                isDeltaCandidate(manga, plan.since, hasChapterStamp = manga.id in stamped)
            }
        } else {
            getAllMangaThatNeedsSync()
        }
        // KMK <--

        logcat(LogPriority.DEBUG) { "Begin create backup" }
        val backupManga = backupMangasForSync(databaseManga, backupOptions)
        val backup = Backup(
            backupManga = backupManga,
            backupCategories = backupCreator.backupCategories(backupOptions),
            backupSources = backupCreator.backupSources(backupManga),
            backupPreferences = backupCreator.backupAppPreferences(backupOptions).withoutTrackerLogins(),
            backupSourcePreferences = backupCreator.backupSourcePreferences(backupOptions),
            backupExtensionStores = backupCreator.backupExtensionStores(backupOptions),

            // SY -->
            backupSavedSearches = backupCreator.backupSavedSearches(backupOptions),
            // SY <--

            // KMK -->
            backupFeeds = backupCreator.backupFeeds(backupOptions),
            // KMK <--
        )

        // KMK -->
        backup.wantedExtensions =
            if (syncPreferences.syncExtensions().get()) ExtensionSync.buildSection() else null
        val categorySnapshot = backupCreator.backupCategories(backupOptions)
        // KMK <--
        logcat(LogPriority.DEBUG) { "End create backup" }
        // KMK -->
        if (userStarted) syncStatus.updateProgress(0.25f)
        // KMK <--

        // Create the SyncData object
        val syncData = SyncData(
            deviceId = syncPreferences.uniqueDeviceID(),
            backup = backup,
            // KMK -->
            snapshotStartedAt = snapshotStartedAt,
            identity = identity,
            fullUpload = plan.full,
            // KMK <--
            // Tsuzuki: EXCHANGE.md 3. A manifest names the whole title, so its unchanged records are needed too.
            merged = if (syncService.exchangeOn && syncService is SyncYomiSyncService && !plan.full) mergedTitles(syncService, backupOptions) else null,
        )

        val result = syncService.doSync(syncData)

        // KMK -->
        if (userStarted) syncStatus.updateProgress(0.5f)
        // KMK <--

        // KMK -->
        val held = if (result.changed) chapterCounts() else emptyList()
        val applyFailed = result.changed && applyRemoteBackup(syncService, result, categorySnapshot, backup)
        // On the first sync the whole library would be new.
        if (result.changed && held.isNotEmpty()) brought = broughtTitles(held.associate { (manga, count) -> manga.id to count }, chapterCounts())
        if (syncService is SyncYomiSyncService && syncPreferences.currentSyncIdentity() != identity) {
            logcat(LogPriority.WARN) { "Hub pairing changed during sync; result not acknowledged" }
            return
        }
        val partial = PartialRestore(syncPreferences)
        if (!applyFailed) {
            // A 304 permits replacing the file from local data alone. Never acknowledge a partial restore.
            result.webDavEtag?.let { syncPreferences.lastSyncEtag().set(it) }
            partial.clean(full = plan.full || !result.protocolV2)
        } else if (!partial.accept(startCursor)) {
            if (result.protocolV2) syncPreferences.fullSyncRequested().set(true)
            throw SyncRestoreFailure()
        }
        SyncedCopies.linksOf(context).rememberLinks(
            uploaded = backup.backupManga,
            answered = result.backup.backupManga,
            keep = result.protocolV2 && startCursor != 0L,
        )
        // Tsuzuki: the staged body is applied, so its generations are what the next sync is fenced by.
        if (!applyFailed) syncService.rememberFences()
        acknowledgeResult(result, backup)
        (syncService as? SyncYomiSyncService)?.reportSyncSuccess()
        // KMK <--
        syncPreferences.lastSyncTimestamp().set(Date().time)
        notifier.showSyncSuccess("Sync completed successfully")
    }

    /** Every record of this phone's merged titles, and of a title that was one when it last synced. */
    internal suspend fun mergedTitles(syncService: SyncServiceProvider, backupOptions: BackupOptions): Backup {
        val parts = handler.awaitList { merge_storeQueries.parents(MERGED_SOURCE_ID) }
            .flatMap { parent -> handler.awaitList { merge_storeQueries.partIdsOf(parent._id) } }
        val ids = (parts + handler.awaitList { merge_storeQueries.convertedOwnerIds() }).toHashSet()
        val fenced = syncService.fencedTitles()
        val mangas = getAllMangaThatNeedsSync().filter { it.source == MERGED_SOURCE_ID || it.id in ids || OriginKey(it.source, it.url) in fenced }
        return Backup(backupManga = backupMangasForSync(mangas, backupOptions))
    }

    /**
     * Builds backup records and carries the live owner row's version and modification stamp onto both the owner and
     * projected 6969 wrapper of converted titles, so category/favourite/state edits ride deltas and win ties against
     * old hubs and WebDAV/Drive files.
     */
    private suspend fun backupMangasForSync(mangas: List<Manga>, options: BackupOptions): List<BackupManga> {
        val records = backupCreator.backupMangas(mangas, options)
        if (!MergeStoreSwitch.ENABLED || mangas.isEmpty()) return records
        val liveByKey = mangas.associateBy { OriginKey(it.source, it.url) }
        val parentOwner = HashMap<OriginKey, Manga>()
        records.forEach { record ->
            if (record.source != MERGED_SOURCE_ID && record.memo.isNotEmpty()) {
                val live = liveByKey[OriginKey(record.source, record.url)] ?: return@forEach
                val manifest = carriedManifest(MergeWire.record(record.copy(chapters = emptyList(), history = emptyList())))
                val title = manifest?.title ?: return@forEach
                val parentKey = title.wrapper?.key ?: OriginKey(MERGED_SOURCE_ID, title.owner.url)
                parentOwner[parentKey] = live
            }
        }
        if (parentOwner.isEmpty()) return records
        return records.map { record ->
            val key = OriginKey(record.source, record.url)
            val live = if (record.source == MERGED_SOURCE_ID) parentOwner[key] else liveByKey[key]
            if (live == null) {
                record
            } else {
                val version = maxOf(record.version, live.version)
                val modifiedAt = maxOf(record.lastModifiedAt, live.lastModifiedAt)
                if (version == record.version && modifiedAt == record.lastModifiedAt) {
                    record
                } else {
                    record.copy(version = version, lastModifiedAt = modifiedAt)
                }
            }
        }
    }

    private fun uploadPlan() = planUpload(
        now = System.currentTimeMillis(),
        cursor = syncPreferences.syncCursor().get(),
        fullRequested = syncPreferences.fullSyncRequested().get(),
        lastFull = syncPreferences.lastFullSync().get(),
        lastPushed = syncPreferences.lastPushedAt().get(),
    )

    // KMK -->
    /**
     * Whether this device has anything to push, decided without building the manga
     * backup: watermark stamps on manga/chapters (the delta filter), pending category
     * tombstones, a due full upload, or any non-manga section digest change
     * (categories, app/source settings, stores, searches, feeds, wanted extensions).
     */
    private suspend fun localSyncWork(backupOptions: BackupOptions): SyncWorkState {
        val plan = uploadPlan()
        val since = plan.since
        val stamps = handler.awaitList { mangasQueries.hasSyncStampSince(since) }.first() ||
            handler.awaitList { chaptersQueries.hasSyncStampSince(since) }.first()
        val sectionsBackup = Backup(
            backupCategories = backupCreator.backupCategories(backupOptions),
            backupPreferences = backupCreator.backupAppPreferences(backupOptions).withoutTrackerLogins(),
            backupSourcePreferences = backupCreator.backupSourcePreferences(backupOptions),
            backupExtensionStores = backupCreator.backupExtensionStores(backupOptions),
            backupSavedSearches = backupCreator.backupSavedSearches(backupOptions),
            backupFeeds = backupCreator.backupFeeds(backupOptions),
            wantedExtensions = if (syncPreferences.syncExtensions().get()) ExtensionSync.buildSection() else null,
        )
        val digests = selectSyncSections(sectionsBackup, syncPreferences.sectionDigests().get(), full = false)
        return SyncWorkState(
            fullDue = plan.full,
            tombstonesPending = syncPreferences.categoryState.deleted().isNotEmpty(),
            localStamps = stamps,
            digestsChanged = digests.digests != syncPreferences.sectionDigests().get(),
        )
    }

    private suspend fun applyRemoteBackup(
        syncService: SyncServiceProvider,
        result: SyncResult,
        categorySnapshot: List<BackupCategory>,
        uploaded: Backup,
    ): Boolean {
        try {
            // KMK -->
            // The list deletes shelves only when it is whole: the hub says so with X-Sync-Categories (also when
            // it is empty), and an older hub's non-empty list is whole as it always was. An empty list from an
            // older hub says nothing, on a delta or a full sync.
            if (result.categoriesComplete || result.backup.backupCategories.isNotEmpty()) {
                val previousSync = syncPreferences.lastSyncTimestamp().get() / 1000
                val deletable = when {
                    // A hub behind our cursor needs our shelves back, not a deletion here.
                    result.acknowledgement?.fullRequested == true -> emptyList()
                    result.protocolV2 -> categorySnapshot.filter { it.lastModifiedAt < previousSync }
                    else -> categorySnapshot
                }
                // The first pairing still adopts the hub's identity for a same-name shelf.
                categoriesRestorer.applySync(result.backup.backupCategories, categorySnapshot, deletable)
            }
            // KMK <--

            val incoming = UnchangedRemoteManga.drop(result.backup, uploaded)
            // File merges echo this phone's preferences. Their shelf numbers are local, not
            // those in the merged file, and the reader may have edited them during upload.
            val restore = if (syncService is WebDavSyncService || syncService is GoogleDriveSyncService) {
                val sent = uploaded.backupPreferences.mapTo(hashSetOf()) { it.key }
                val sources = uploaded.backupSourcePreferences.associate { source ->
                    source.sourceKey to source.prefs.mapTo(hashSetOf()) { it.key }
                }
                incoming.copy(
                    backupPreferences = incoming.backupPreferences.filterNot { it.key in sent },
                    backupSourcePreferences = incoming.backupSourcePreferences.mapNotNull { source ->
                        val keys = sources[source.sourceKey] ?: return@mapNotNull source
                        val prefs = source.prefs.filterNot { it.key in keys }
                        if (prefs.isEmpty()) null else source.copy(prefs = prefs)
                    },
                )
            } else {
                incoming
            }
            val restoreErrors = BackupRestorer(context, if (userStarted) BackupNotifier(context) else null, isSync = true).restore(
                restore,
                RestoreOptions(
                    appSettings = true,
                    sourceSettings = true,
                    libraryEntries = true,
                    extensionStores = true,
                ),
            )
            if (restoreErrors.isNotEmpty()) {
                logcat(LogPriority.WARN) { "Sync restore finished with ${restoreErrors.size} per-entry errors" }
            }
            return restoreErrors.isNotEmpty()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            if (result.protocolV2) {
                // Re-deliver the unapplied response on the next sync instead of
                // acknowledging it with the cursor.
                syncPreferences.fullSyncRequested().set(true)
            }
            (syncService as? SyncYomiSyncService)?.reportSyncFailed(e.message)
            throw SyncRestoreFailure(e)
        }
    }

    /**
     * Persists protocol-v2 acknowledgement state. Only called after the remote
     * response has been applied (or there was nothing to apply). `snapshot` is the
     * full pre-trim backup this sync uploaded from; its per-manga versions and
     * chapter counts become the R3 pushed-state guard for the next delta.
     */
    private fun acknowledgeResult(result: SyncResult, snapshot: Backup) {
        val ack = result.acknowledgement ?: return
        syncPreferences.syncCursor().set(ack.cursor)
        if (ack.fullUpload) {
            syncPreferences.lastFullSync().set(System.currentTimeMillis())
        }
        syncPreferences.fullSyncRequested().set(ack.fullRequested)
        if (ack.snapshotStartedAt > 0) {
            val nowSec = System.currentTimeMillis() / 1000
            val watermark = if (ack.snapshotStartedAt > nowSec) nowSec else ack.snapshotStartedAt
            syncPreferences.lastPushedAt().set(watermark)
        }
        syncPreferences.sectionDigests().set(ack.sectionDigests)
        val pushed = snapshot.backupManga.associate(::pushedManga)
        val previous = if (ack.fullUpload) emptyMap() else decodePushedManga(syncPreferences.pushedManga().get())
        // Titles this phone didn't have are stamped as they are saved; without this they would all go back up.
        val arrived = result.backup.backupManga.associate(::pushedManga)
        syncPreferences.pushedManga().set(encodePushedManga(arrived + previous + pushed))
        // Only what this upload named: a category may be deleted before it leaves or while the server answers.
        syncPreferences.categoryState.acknowledge(ack.deletedCategories)
    }
    // KMK <--

    /**
     * Retrieves all manga from the local database that must participate in sync:
     * favorites, previously favorited (unfavorite records), merged aggregates and
     * every referenced merged child.
     *
     * @return a list of all manga stored in the database
     */
    private suspend fun getAllMangaThatNeedsSync(): List<Manga> {
        return handler.awaitList { mangasQueries.getMangasWithFavoriteTimestamp(::mapManga) }
    }
}

