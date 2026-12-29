package eu.kanade.tachiyomi.data.backup.restore

import android.content.Context
import android.net.Uri
import dev.errnolink.tsuzuki.data.merge.store.MergeBackup
import dev.errnolink.tsuzuki.data.merge.store.MergeStoreSwitch
import dev.errnolink.tsuzuki.data.track.withoutTrackerLogins
import dev.errnolink.tsuzuki.mangadex.backup.NekoBackupMapper
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.flow.chunked
import kotlin.coroutines.coroutineContext
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import eu.kanade.tachiyomi.data.backup.BackupDecoder
import eu.kanade.tachiyomi.data.backup.BackupNotifier
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupExtensionStore
import eu.kanade.tachiyomi.data.backup.models.BackupFeed
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.BackupSavedSearch
import eu.kanade.tachiyomi.data.backup.models.BackupSourcePreferences
import eu.kanade.tachiyomi.data.backup.restore.restorers.CategoriesRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.ExtensionStoreRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.FeedRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.MangaRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.PreferenceRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.ExtensionStoreRejectedException
import eu.kanade.tachiyomi.data.backup.restore.restorers.SavedSearchRestorer
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.util.system.createFileInCacheDir
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.MR
import tachiyomi.data.DatabaseHandler
import tachiyomi.i18n.kmk.KMR
import dev.errnolink.tsuzuki.sync.ExtensionSync
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import java.io.File
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

class BackupRestorer(
    private val context: Context,
    private val notifier: BackupNotifier?,
    private val isSync: Boolean,

    private val categoriesRestorer: CategoriesRestorer = CategoriesRestorer(),
    private val preferenceRestorer: PreferenceRestorer = PreferenceRestorer(context),
    private val extensionStoreRestorer: ExtensionStoreRestorer = ExtensionStoreRestorer(),
    private val mangaRestorer: MangaRestorer = MangaRestorer(isSync),
    // SY -->
    private val savedSearchRestorer: SavedSearchRestorer = SavedSearchRestorer(),
    // SY <--
    // KMK -->
    private val feedRestorer: FeedRestorer = FeedRestorer(),
    // KMK <--
    private val handler: DatabaseHandler = Injekt.get(),
    private val syncPreferences: SyncPreferences = Injekt.get(),
    // KMK -->
    private val installedPackages: () -> Set<String> = {
        Injekt.get<ExtensionManager>().installedExtensionsFlow.value.mapTo(mutableSetOf()) { it.pkgName }
    },
    /** Only tests turn it on. */
    private val mergeStoreOn: Boolean = MergeStoreSwitch.ENABLED,
    // KMK <--
) {

    // The parts of a backup are restored side by side and all of them count and report here.
    private val restoreAmount = AtomicInteger()
    private val restoreProgress = AtomicInteger()
    private val errors: MutableList<Pair<Date, String>> = Collections.synchronizedList(mutableListOf())
    private var skippedExtensionsNote: String? = null

    /**
     * Mapping of source ID to source name from backup data
     */
    private var sourceMapping: Map<Long, String> = emptyMap()

    // KMK -->
    // Entries that were restored but need the reader's attention. Logged with the errors, not returned.
    private val warnings: MutableSet<Pair<Date, String>> = Collections.synchronizedSet(mutableSetOf())
    // KMK <--

    suspend fun restore(uri: Uri, options: RestoreOptions): List<Pair<Date, String>> {
        // KMK -->
        // Kotatsu backup compatibility: convert the zip into the app's own
        // Backup model and run the normal pipeline (dev.errnolink.tsuzuki.backup.kotatsu)
        if (dev.errnolink.tsuzuki.backup.kotatsu.KotatsuRestoreSupport.isKotatsuBackup(context, uri)) {
            val conversion = dev.errnolink.tsuzuki.backup.kotatsu.KotatsuRestoreSupport.convert(context, uri)
            errors.addAll(conversion.warnings.map { Date() to it })
            return restoreWith(options, afterSave = {
                if (options.libraryEntries) {
                    dev.errnolink.tsuzuki.backup.kotatsu.KotatsuRestoreSupport.fetchChapters(conversion.awaitingChapters) {
                        errors += Date() to it
                    }
                }
            }) {
                if (options.libraryEntries && conversion.missingSources.isNotEmpty()) {
                    handler.await(inTransaction = true) {
                        conversion.missingSources.forEach { source ->
                            if (source.name.isNotBlank() && sourcesQueries.findOne(source.id).executeAsOneOrNull() == null) {
                                sourcesQueries.upsert(source.id, source.lang, source.name)
                            }
                        }
                    }
                }
                restoreBackup(conversion.backup, conversion.backup.backupManga.size, null, options)
            }
        }
        // KMK <--
        val metadata = BackupDecoder(context).decodeMetadata(uri)
        return restoreWith(options) { restoreBackup(metadata.backup, metadata.entryCount, uri, options) }
    }

    suspend fun restore(backup: Backup, options: RestoreOptions): List<Pair<Date, String>> =
        restoreWith(options) { restoreBackup(backup, backup.backupManga.size, null, options) }

    private suspend fun restoreWith(
        options: RestoreOptions,
        afterSave: suspend () -> Unit = {},
        body: suspend () -> Unit,
    ): List<Pair<Date, String>> {
        val startTime = System.currentTimeMillis()

        // KMK -->
        try {
            handler.holdingSubscriptions { body() }
        } finally {
            // A restore stopped halfway keeps the titles it finished. Left marked as syncing, their next
            // read chapters would not be stamped and a sync would miss them.
            if (options.libraryEntries && !isSync) {
                withContext(NonCancellable) {
                    handler.await(inTransaction = true) {
                        mangasQueries.resetIsSyncing()
                        chaptersQueries.resetIsSyncing()
                    }
                    // Restored titles may predate the last upload, including on an interrupted import.
                    syncPreferences.fullSyncRequested().set(true)
                }
            }
        }
        // KMK <--

        afterSave()
        val time = System.currentTimeMillis() - startTime

        if (options.libraryEntries) {
            dev.errnolink.tsuzuki.mangadex.AutoTrackBackfillJob.tryStart(context)
        }

        val logFile = writeErrorLog()

        notifier?.showRestoreComplete(
            time,
            errors.size,
            logFile.parent,
            logFile.name,
            isSync,
            skippedExtensionsNote,
        )

        // KMK -->
        return errors.filterNot { it in warnings }
        // KMK <--
    }

    private suspend fun restoreBackup(backup: Backup, entryCount: Int, uri: Uri?, options: RestoreOptions) {
        // Store source mapping for error messages
        val backupMaps = backup.backupSources
        sourceMapping = backupMaps.associate { it.sourceId to it.name }

        if (options.libraryEntries) {
            restoreAmount.addAndGet(entryCount)
        }
        if (options.categories) {
            restoreAmount.addAndGet(1)
        }
        // SY -->
        if (options.savedSearchesFeeds) {
            restoreAmount.addAndGet(1)
        }
        // SY <--
        if (options.appSettings) {
            restoreAmount.addAndGet(1)
        }
        if (options.extensionStores) {
            restoreAmount.addAndGet(backup.backupExtensionStores.size)
        }
        if (options.sourceSettings) {
            restoreAmount.addAndGet(1)
        }

        coroutineScope {
            if (options.categories) {
                restoreCategories(backup.backupCategories)
            }
            // SY -->
            if (options.savedSearchesFeeds) {
                restoreSavedSearches(
                    backup.backupSavedSearches,
                    // KMK -->
                    backup.backupFeeds,
                    // KMK <--
                )
            }
            // SY <--
            if (options.appSettings) {
                restoreAppPreferences(backup.backupPreferences, backup.backupCategories.takeIf { options.categories })
            }
            if (options.sourceSettings) {
                restoreSourcePreferences(backup.backupSourcePreferences)
            }
            if (options.libraryEntries) {
                restoreManga(uri, backup.backupManga, if (options.categories) backup.backupCategories else emptyList())
            }
            if (options.extensionStores) {
                restoreExtensionStores(backup.backupExtensionStores)
            }

            // TODO: optionally trigger online library + tracker update
        }

        if (options.libraryEntries) {
            handler.await(inTransaction = true) {
                mergedQueries.bindUnresolved()
            }
        }

        // KMK -->
        val named = backup.wantedExtensions?.wanted.orEmpty().map { it.pkgName }
        if (!isSync && !syncPreferences.syncExtensions().get() &&
            named.isNotEmpty() && !installedPackages().containsAll(named)
        ) {
            // The switch is only listed once a sync service is set up.
            val turnOn = if (syncPreferences.isSyncEnabled()) "Turn on" else "Set up sync and turn on"
            skippedExtensionsNote = "The extensions in this backup were skipped. " +
                "$turnOn “Sync extensions” in Settings > Backup & sync, then restore again."
        }
        if (options.appSettings) {
            runCatching { ExtensionSync.reconcile(backup.wantedExtensions) }
                .onFailure {
                    if (it is CancellationException) throw it
                    logcat(LogPriority.WARN, it) { "Wanted-extension reconcile failed" }
                }
        }
        // KMK <--
    }

    /** The records the ordinary restore takes, already migrated. */
    private suspend fun restoreRecords(records: List<BackupManga>, backupCategories: List<BackupCategory>) {
        mangaRestorer.sortByNew(records)
            .forEach {
                coroutineContext.ensureActive()

                try {
                    mangaRestorer.restore(it, backupCategories)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    val sourceName = sourceMapping[it.source] ?: it.source.toString()
                    errors.add(Date() to "${it.title} [$sourceName]: ${e.message}")
                }

                val progress = restoreProgress.incrementAndGet()
                notifier?.run {
                    showRestoreProgress(it.title, progress, restoreAmount.get(), isSync)
                        // KMK -->
                        .show(Notifications.ID_RESTORE_PROGRESS)
                }
            }
    }

    context(scope: CoroutineScope)
    private /* KMK --> */suspend /* KMK <-- */ fun restoreCategories(backupCategories: List<BackupCategory>) {
        scope.ensureActive()
        categoriesRestorer(backupCategories)

        val progress = restoreProgress.incrementAndGet()
        notifier?.run {
            showRestoreProgress(
                context.stringResource(MR.strings.categories),
                progress,
                restoreAmount.get(),
                isSync,
            )
                // KMK -->
                .show(Notifications.ID_RESTORE_PROGRESS)
            // KMK <--
        }
    }

    // SY -->
    private fun CoroutineScope.restoreSavedSearches(
        backupSavedSearches: List<BackupSavedSearch>,
        // KMK -->
        backupFeeds: List<BackupFeed>,
        // KMK <--
    ) = launch {
        ensureActive()
        savedSearchRestorer.restoreSavedSearches(backupSavedSearches)
        // KMK -->
        feedRestorer.restoreFeeds(backupFeeds)
        // KMK <--

        val progress = restoreProgress.incrementAndGet()
        notifier?.run {
            showRestoreProgress(
                context.stringResource(KMR.strings.saved_searches_feeds),
                progress,
                restoreAmount.get(),
                isSync,
            )
                // KMK -->
                .show(Notifications.ID_RESTORE_PROGRESS)
            // KMK <--
        }
    }
    // SY <--

    private fun CoroutineScope.restoreManga(
        uri: Uri?,
        backupMangas: List<BackupManga>,
        backupCategories: List<BackupCategory>,
    ) = launch {
        val sources = Injekt.get<SourceManager>()
        sources.isInitialized.first { it }
        val sourceIdentities = (sources.getAll() + sources.getStubSources()).distinctBy { it.id }.map {
            NekoBackupMapper.SourceIdentity(it.id, it.name, it.lang, (it as? HttpSource)?.baseUrl)
        }
        if (uri != null && mergeStoreOn) {
            // A title of several listings must be seen whole, with every record of its group: not in batches of a stream.
            // What came with the metadata has no entries, so they are read here.
            val entries = BackupDecoder(context).decodeEntries(
                uri = uri,
                onDamagedEntry = { e -> errors.add(Date() to "Damaged backup entry skipped: ${e.message}") },
            ).toList()
            restoreMangaBatch(entries, backupCategories, sourceIdentities)
        } else if (uri != null) {
            BackupDecoder(context).decodeEntries(
                uri = uri,
                onDamagedEntry = { e -> errors.add(Date() to "Damaged backup entry skipped: ${e.message}") },
            )
                .chunked(100)
                .collect { chunk -> restoreMangaBatch(chunk, backupCategories, sourceIdentities) }
        } else {
            restoreMangaBatch(backupMangas, backupCategories, sourceIdentities)
        }
    }

    private suspend fun restoreMangaBatch(
        batch: List<BackupManga>,
        backupCategories: List<BackupCategory>,
        sourceIdentities: List<NekoBackupMapper.SourceIdentity>,
    ) {
        val migration = NekoBackupMapper.migrate(batch, sourceIdentities)
        migration.warnings.map { Date() to it }.let {
            errors.addAll(it)
            warnings.addAll(it)
        }
        // Titles of several listings are written as they are; the rest goes on as before.
        if (mergeStoreOn) {
            val left = MergeBackup.forHandler(handler).restore(migration.manga, backupCategories, isSync) { title, e ->
                errors.add(Date() to "$title: ${e.message}")
            }
            restoreAmount.addAndGet(left.size - batch.size)
            restoreRecords(left, backupCategories)
            return
        }
        restoreAmount.addAndGet(migration.manga.size - batch.size)
        mangaRestorer.sortByNew(migration.manga)
            .forEach {
                coroutineContext.ensureActive()

                try {
                    mangaRestorer.restore(it, backupCategories)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    val sourceName = sourceMapping[it.source] ?: it.source.toString()
                    errors.add(Date() to "${it.title} [$sourceName]: ${e.message}")
                }

                val progress = restoreProgress.incrementAndGet()
                notifier?.run {
                    showRestoreProgress(it.title, progress, restoreAmount.get(), isSync)
                        // KMK -->
                        .show(Notifications.ID_RESTORE_PROGRESS)
                    // KMK <--
                }
            }
    }

    private fun CoroutineScope.restoreAppPreferences(
        preferences: List<BackupPreference>,
        categories: List<BackupCategory>?,
    ) = launch {
        ensureActive()
        preferenceRestorer.restoreApp(
            if (isSync) preferences.withoutTrackerLogins() else preferences,
            categories,
        )

        val progress = restoreProgress.incrementAndGet()
        notifier?.run {
            showRestoreProgress(
                context.stringResource(MR.strings.app_settings),
                progress,
                restoreAmount.get(),
                isSync,
            )
                // KMK -->
                .show(Notifications.ID_RESTORE_PROGRESS)
            // KMK <--
        }
    }

    private fun CoroutineScope.restoreSourcePreferences(preferences: List<BackupSourcePreferences>) = launch {
        ensureActive()
        preferenceRestorer.restoreSource(preferences)

        val progress = restoreProgress.incrementAndGet()
        notifier?.run {
            showRestoreProgress(
                context.stringResource(MR.strings.source_settings),
                progress,
                restoreAmount.get(),
                isSync,
            )
                // KMK -->
                .show(Notifications.ID_RESTORE_PROGRESS)
            // KMK <--
        }
    }

    private fun CoroutineScope.restoreExtensionStores(
        backupExtensionStores: List<BackupExtensionStore>,
    ) = launch {
        backupExtensionStores
            .forEach {
                ensureActive()

                try {
                    extensionStoreRestorer(it)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    // A sync error makes the next sync a full one, which cannot cure a rejected entry.
                    if (isSync && e is ExtensionStoreRejectedException) {
                        logcat(LogPriority.WARN) { "Skipped synced extension store: ${e.message}" }
                    } else {
                        errors.add(Date() to "Error adding extension store: ${it.name} : ${e.message}")
                    }
                }

                val progress = restoreProgress.incrementAndGet()
                // KMK -->
                notifier?.run {
                    // KMK <--
                    showRestoreProgress(
                        context.stringResource(MR.strings.extensionStores),
                        progress,
                        restoreAmount.get(),
                        isSync,
                    )
                        // KMK -->
                        .show(Notifications.ID_RESTORE_PROGRESS)
                    // KMK <--
                }
            }
    }

    private fun writeErrorLog(): File {
        try {
            if (errors.isNotEmpty()) {
                val file = context.createFileInCacheDir("komikku_restore_error.txt")
                val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.getDefault())

                file.bufferedWriter().use { out ->
                    errors.forEach { (date, message) ->
                        out.write("[${sdf.format(date)}] $message\n")
                    }
                }
                return file
            }
        } catch (_: Exception) {
            // Empty
        }
        return File("")
    }
}
