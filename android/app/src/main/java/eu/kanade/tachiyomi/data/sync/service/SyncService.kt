package eu.kanade.tachiyomi.data.sync.service

import android.content.Context
import dev.errnolink.tsuzuki.data.merge.graph.OriginKey
import dev.errnolink.tsuzuki.data.merge.store.MergeStoreSwitch
import dev.errnolink.tsuzuki.data.track.withoutTrackerLogins
import dev.errnolink.tsuzuki.mangadex.backup.NekoBackupMapper
import dev.errnolink.tsuzuki.sync.FileMergeRules
import dev.errnolink.tsuzuki.sync.MergeFences
import dev.errnolink.tsuzuki.sync.NekoMergeExchange
import dev.errnolink.tsuzuki.sync.SyncedCopies
import eu.kanade.tachiyomi.data.sync.merge.Arrived
import eu.kanade.tachiyomi.data.sync.merge.MergeWire
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.BackupSavedSearch
import eu.kanade.tachiyomi.data.backup.models.BackupSource
import eu.kanade.tachiyomi.data.backup.models.BackupSourcePreferences
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import logcat.LogPriority
import logcat.logcat

@Serializable
data class SyncData(
    val deviceId: String = "",
    val backup: Backup? = null,
    val snapshotStartedAt: Long = 0,
    val identity: String = "",
    val fullUpload: Boolean = false,
    // Tsuzuki: with the exchange of EXCHANGE.md on, every record of the merged titles when [backup] holds only what changed.
    val merged: Backup? = null,
)

data class SyncResult(
    val backup: Backup,
    val changed: Boolean,
    val acknowledgement: SyncAcknowledgement? = null,
    // KMK -->
    /** The request advertised chapter-delta, so uncapped category echo rules do not apply. */
    val chapterDelta: Boolean = false,
    // KMK <--
) {
    val protocolV2: Boolean get() = acknowledgement != null
}

data class SyncAcknowledgement(
    val cursor: Long,
    val fullRequested: Boolean,
    val fullUpload: Boolean,
    val deletedCategories: Set<String>,
    val snapshotStartedAt: Long,
    val sectionDigests: Set<String>,
)

abstract class SyncService(
    val context: Context,
    val json: Json,
    val syncPreferences: SyncPreferences,
) {
    abstract suspend fun doSync(syncData: SyncData): SyncResult

    /** The titles in the file as this phone last left it, which tell what either side changed since. */
    protected open val lastSynced by lazy { SyncedCopies.titlesOf(context) }

    // Tsuzuki: the exchange of docs/neko-merge/EXCHANGE.md. Nothing of it runs while the switch is off.
    private val mergeFences by lazy { MergeFences.of(context) }

    /** The switch, as the service reads it. Without the storage of the new shape nothing could hold what arrives. Only tests turn it on. */
    internal var exchangeOn: Boolean = NekoMergeExchange.ENABLED && MergeStoreSwitch.ENABLED

    /** The titles the last staged body brought; kept in the fence file once the body is applied. */
    private var mergeArrived: List<Arrived> = emptyList()

    /** This device's merged titles whole. A small upload holds only what changed, which says nothing of the rest of a title. */
    private fun mergedOf(syncData: SyncData): Backup = syncData.merged ?: requireNotNull(syncData.backup)

    private fun held(syncData: SyncData) = MergeWire.held(mergedOf(syncData), mergeFences.load(), NekoMergeExchange.convertedGeneration)

    /** The owners of the merged titles this device remembers from a sync or an edit. */
    internal fun fencedTitles(): Set<OriginKey> = mergeFences.load().keys

    /** What goes to a partner that knows the contract: the merged titles of [riding] in the native form, the rest as it is. */
    protected fun toNative(syncData: SyncData, riding: Backup): Backup =
        if (exchangeOn) MergeWire.outgoing(mergedOf(syncData), riding, mergeFences.load(), NekoMergeExchange.convertedGeneration) else riding

    /**
     * What goes to the store from an arrived answer: every merged title fenced by generation, in the native form.
     * [since] is the last time this device's changes went out, in seconds.
     */
    protected fun stage(arrived: Backup, syncData: SyncData, since: Long): Backup {
        if (!exchangeOn) return arrived
        return MergeWire.stage(arrived, held(syncData), since).also { mergeArrived = it.remembered }.backup
    }

    /** What goes to a file on WebDAV or Google Drive when there is nothing to merge: the old form, so the present app reads it. */
    protected fun toFile(syncData: SyncData): SyncData =
        if (exchangeOn) syncData.copy(backup = MergeWire.legacy(requireNotNull(syncData.backup), held(syncData))) else syncData

    /** The ordinary merge of a file. A title in the new shape is agreed on before it, because this merge goes record by record. */
    protected fun mergeFile(syncData: SyncData, remote: SyncData): SyncData {
        if (!exchangeOn) return mergeSyncData(syncData, remote)
        val (local, file) = MergeWire.align(requireNotNull(syncData.backup), requireNotNull(remote.backup), held(syncData))
        return mergeSyncData(syncData.copy(backup = local), remote.copy(backup = file))
    }

    /** What a merged file leaves for the store. */
    protected fun fromFile(merged: Backup): Backup {
        if (!exchangeOn) return merged
        return MergeWire.native(merged).also { mergeArrived = it.remembered }.backup
    }

    /** Called once the staged body is applied, so the generations it was fenced by are the next sync's. */
    fun rememberFences() {
        if (mergeArrived.isNotEmpty()) mergeFences.remember(mergeArrived)
        mergeArrived = emptyList()
    }

    /**
     * Merges the local and remote sync data into a single JSON string.
     *
     * @param localSyncData The SData containing the local sync data.
     * @param remoteSyncData The SData containing the remote sync data.
     * @return The JSON string containing the merged sync data.
     */
    protected fun mergeSyncData(localSyncData: SyncData, remoteSyncData: SyncData): SyncData {
        val mergedCategoriesList =
            mergeCategoriesLists(localSyncData.backup?.backupCategories, remoteSyncData.backup?.backupCategories)

        val mergedMangaList = mergeMangaLists(
            localSyncData.backup?.backupManga,
            remoteSyncData.backup?.backupManga,
            localSyncData.backup?.backupCategories ?: emptyList(),
            remoteSyncData.backup?.backupCategories ?: emptyList(),
            mergedCategoriesList,
        )

        val mergedSourcesList =
            mergeSourcesLists(localSyncData.backup?.backupSources, remoteSyncData.backup?.backupSources)
        val mergedPreferencesList =
            mergePreferencesLists(localSyncData.backup?.backupPreferences, remoteSyncData.backup?.backupPreferences?.withoutTrackerLogins())
        val mergedSourcePreferencesList = mergeSourcePreferencesLists(
            localSyncData.backup?.backupSourcePreferences,
            remoteSyncData.backup?.backupSourcePreferences,
        )

        // SY -->
        val mergedSavedSearchesList = mergeSavedSearchesLists(
            localSyncData.backup?.backupSavedSearches,
            remoteSyncData.backup?.backupSavedSearches,
        )
        // SY <--

        // Create the merged Backup object
        val mergedBackup = Backup(
            backupManga = mergedMangaList,
            backupCategories = mergedCategoriesList,
            backupSources = mergedSourcesList,
            backupPreferences = mergedPreferencesList,
            backupSourcePreferences = mergedSourcePreferencesList,

            // SY -->
            backupSavedSearches = mergedSavedSearchesList,
            // SY <--
        )

        // Create the merged SData object
        return SyncData(
            deviceId = syncPreferences.uniqueDeviceID(),
            backup = mergedBackup,
        )
    }

    /**
     * Merges two lists of BackupManga objects. [FileMergeRules] says what stays of a title that both hold.
     *
     * @param localMangaList The list of local BackupManga objects or null.
     * @param remoteMangaList The list of remote BackupManga objects or null.
     * @return A list of BackupManga objects, one for each title that either side holds.
     */
    private fun mergeMangaLists(
        localMangaList: List<BackupManga>?,
        remoteMangaList: List<BackupManga>?,
        localCategories: List<BackupCategory>,
        remoteCategories: List<BackupCategory>,
        mergedCategories: List<BackupCategory>,
    ): List<BackupManga> {
        val logTag = "MergeMangaLists"
        val rules = FileMergeRules(lastSynced.titles())

        val localMangaListSafe = localMangaList.orEmpty()
        val remoteMangaListSafe = NekoBackupMapper.withPlainUrls(remoteMangaList.orEmpty(), localMangaListSafe)

        logcat(LogPriority.DEBUG, logTag) {
            "Starting merge. Local list size: ${localMangaListSafe.size}, Remote list size: ${remoteMangaListSafe.size}"
        }

        fun mangaCompositeKey(manga: BackupManga): String {
            return "${manga.source}|${manga.url}|${manga.title.lowercase().trim()}|${manga.author?.lowercase()?.trim()}"
        }

        // Create maps using composite keys
        val localMangaMap = localMangaListSafe.associateBy { mangaCompositeKey(it) }
        // Tsuzuki: the file can hold a MangaDex title under both of its addresses, which are one now
        val remoteMangaMap = remoteMangaListSafe.groupingBy { mangaCompositeKey(it) }.reduce { _, first, second ->
            val (newer, older) = if (first.version > second.version) first to second else second to first
            newer.apply { chapters = mergeChapters(chapters, older.chapters, FileMergeRules::combined) }
        }

        val localCategoriesMapByOrder = localCategories.associateBy { it.order }
        val remoteCategoriesMapByOrder = remoteCategories.associateBy { it.order }
        val mergedCategoriesMapByName = mergedCategories.associateBy { it.name }

        fun updateCategories(theManga: BackupManga, theMap: Map<Long, BackupCategory>) {
            theManga.categories = theManga.categories.mapNotNull {
                theMap[it]?.let { category ->
                    mergedCategoriesMapByName[category.name]?.order
                }
            }
        }

        logcat(LogPriority.DEBUG, logTag) {
            "Starting merge. Local list size: ${localMangaListSafe.size}, Remote list size: ${remoteMangaListSafe.size}"
        }

        val mergedList = (localMangaMap.keys + remoteMangaMap.keys).distinct().mapNotNull { compositeKey ->
            val local = localMangaMap[compositeKey]
            val remote = remoteMangaMap[compositeKey]

            // New version comparison logic
            when {
                local != null && remote == null -> {
                    updateCategories(local, localCategoriesMapByOrder)
                    local
                }
                local == null && remote != null -> {
                    updateCategories(remote, remoteCategoriesMapByOrder)
                    remote
                }
                local != null && remote != null -> {
                    val chapters = mergeChapters(local.chapters, remote.chapters) { here, there -> rules.chapter(local, here, there) }
                    updateCategories(local, localCategoriesMapByOrder)
                    updateCategories(remote, remoteCategoriesMapByOrder)
                    rules.title(local, remote).copy(chapters = chapters)
                }
                else -> null // No manga found for key
            }
        }

        // Counting favorites and non-favorites
        val (favorites, nonFavorites) = mergedList.partition { it.favorite }

        logcat(LogPriority.DEBUG, logTag) {
            "Merge completed. Total merged manga: ${mergedList.size}, Favorites: ${favorites.size}, " +
                "Non-Favorites: ${nonFavorites.size}"
        }

        return mergedList
    }

    /**
     * Merges two lists of chapters of one title. The address alone says which chapters are the same: the name and
     * the number change when a source renames a chapter. [choose] makes one of a chapter that both lists hold.
     */
    private fun mergeChapters(
        localChapters: List<BackupChapter>,
        remoteChapters: List<BackupChapter>,
        choose: (BackupChapter, BackupChapter) -> BackupChapter,
    ): List<BackupChapter> {
        // A file written by an older version can hold a renamed chapter twice.
        fun byAddress(chapters: List<BackupChapter>) =
            chapters.groupingBy { it.url }.reduce { _, first, second -> FileMergeRules.combined(first, second) }

        val local = byAddress(localChapters)
        val remote = byAddress(remoteChapters)
        return (local.keys + remote.keys).map { url ->
            val here = local[url]
            val there = remote[url]
            if (here == null || there == null) return@map checkNotNull(here ?: there)
            val chosen = choose(here, there)
            // The longer list knows the order better.
            if (localChapters.size < remoteChapters.size) chosen.copy(sourceOrder = there.sourceOrder) else chosen
        }
    }

    /**
     * Merges two lists of SyncCategory objects, prioritizing the one that was changed more often, and between
     * equals the one with the most recent order value.
     *
     * @param localCategoriesList The list of local SyncCategory objects.
     * @param remoteCategoriesList The list of remote SyncCategory objects.
     * @return The merged list of SyncCategory objects.
     */
    private fun mergeCategoriesLists(
        localCategoriesList: List<BackupCategory>?,
        remoteCategoriesList: List<BackupCategory>?,
    ): List<BackupCategory> {
        if (localCategoriesList == null) return remoteCategoriesList ?: emptyList()
        if (remoteCategoriesList == null) return localCategoriesList
        val localCategoriesMap = localCategoriesList.associateBy { it.name }
        val remoteCategoriesMap = remoteCategoriesList.associateBy { it.name }

        val mergedCategoriesMap = mutableMapOf<String, BackupCategory>()

        localCategoriesMap.forEach { (name, localCategory) ->
            val remoteCategory = remoteCategoriesMap[name]
            if (remoteCategory != null) {
                // Compare and merge local and remote categories
                // Two categories that only share their name count their changes apart, so those say nothing.
                val sameCategory = localCategory.uid != 0L && localCategory.uid == remoteCategory.uid
                val localWins = if (sameCategory && localCategory.version != remoteCategory.version) {
                    localCategory.version > remoteCategory.version
                } else {
                    localCategory.order > remoteCategory.order
                }
                val (winner, other) = if (localWins) localCategory to remoteCategory else remoteCategory to localCategory
                // A device without icons says nothing about this one.
                if (winner.icon == null) winner.icon = other.icon
                mergedCategoriesMap[name] = winner
            } else {
                // If the category is only in the local list, add it to the merged list
                mergedCategoriesMap[name] = localCategory
            }
        }

        // Add any categories from the remote list that are not in the local list
        remoteCategoriesMap.forEach { (name, remoteCategory) ->
            if (!mergedCategoriesMap.containsKey(name)) {
                mergedCategoriesMap[name] = remoteCategory
            }
        }

        return mergedCategoriesMap.values.toList()
    }

    private fun mergeSourcesLists(
        localSources: List<BackupSource>?,
        remoteSources: List<BackupSource>?,
    ): List<BackupSource> {
        val logTag = "MergeSources"

        // Create maps using sourceId as key
        val localSourceMap = localSources?.associateBy { it.sourceId } ?: emptyMap()
        val remoteSourceMap = remoteSources?.associateBy { it.sourceId } ?: emptyMap()

        logcat(LogPriority.DEBUG, logTag) {
            "Starting source merge. Local sources: ${localSources?.size}, Remote sources: ${remoteSources?.size}"
        }

        // Merge both source maps
        val mergedSources = (localSourceMap.keys + remoteSourceMap.keys).distinct().mapNotNull { sourceId ->
            val localSource = localSourceMap[sourceId]
            val remoteSource = remoteSourceMap[sourceId]

            logcat(LogPriority.DEBUG, logTag) {
                "Processing source ID: $sourceId. Local source: ${localSource != null}, " +
                    "Remote source: ${remoteSource != null}"
            }

            when {
                localSource != null && remoteSource == null -> {
                    logcat(LogPriority.DEBUG, logTag) { "Using local source: ${localSource.name}." }
                    localSource
                }
                remoteSource != null && localSource == null -> {
                    logcat(LogPriority.DEBUG, logTag) { "Using remote source: ${remoteSource.name}." }
                    remoteSource
                }
                else -> {
                    logcat(LogPriority.DEBUG, logTag) { "Remote and local is not empty: $sourceId. Skipping." }
                    null
                }
            }
        }

        logcat(LogPriority.DEBUG, logTag) { "Source merge completed. Total merged sources: ${mergedSources.size}" }

        return mergedSources
    }

    private fun mergePreferencesLists(
        localPreferences: List<BackupPreference>?,
        remotePreferences: List<BackupPreference>?,
    ): List<BackupPreference> {
        val logTag = "MergePreferences"

        // Create maps using key as the unique identifier
        val localPreferencesMap = localPreferences?.associateBy { it.key } ?: emptyMap()
        val remotePreferencesMap = remotePreferences?.associateBy { it.key } ?: emptyMap()

        logcat(LogPriority.DEBUG, logTag) {
            "Starting preferences merge. Local preferences: ${localPreferences?.size}, " +
                "Remote preferences: ${remotePreferences?.size}"
        }

        // Merge both preferences maps
        val mergedPreferences = (localPreferencesMap.keys + remotePreferencesMap.keys).distinct().mapNotNull { key ->
            val localPreference = localPreferencesMap[key]
            val remotePreference = remotePreferencesMap[key]

            logcat(LogPriority.DEBUG, logTag) {
                "Processing preference key: $key. Local preference: ${localPreference != null}, " +
                    "Remote preference: ${remotePreference != null}"
            }

            when {
                localPreference != null && remotePreference == null -> {
                    logcat(LogPriority.DEBUG, logTag) { "Using local preference: ${localPreference.key}." }
                    localPreference
                }
                remotePreference != null && localPreference == null -> {
                    logcat(LogPriority.DEBUG, logTag) { "Using remote preference: ${remotePreference.key}." }
                    remotePreference
                }
                else -> {
                    logcat(LogPriority.DEBUG, logTag) { "Both remote and local have keys. Skipping: $key" }
                    null
                }
            }
        }

        logcat(LogPriority.DEBUG, logTag) {
            "Preferences merge completed. Total merged preferences: ${mergedPreferences.size}"
        }

        return mergedPreferences
    }

    private fun mergeSourcePreferencesLists(
        localPreferences: List<BackupSourcePreferences>?,
        remotePreferences: List<BackupSourcePreferences>?,
    ): List<BackupSourcePreferences> {
        val logTag = "MergeSourcePreferences"

        // Create maps using sourceKey as the unique identifier
        val localPreferencesMap = localPreferences?.associateBy { it.sourceKey } ?: emptyMap()
        val remotePreferencesMap = remotePreferences?.associateBy { it.sourceKey } ?: emptyMap()

        logcat(LogPriority.DEBUG, logTag) {
            "Starting source preferences merge. Local source preferences: ${localPreferences?.size}, " +
                "Remote source preferences: ${remotePreferences?.size}"
        }

        // Merge both source preferences maps
        val mergedSourcePreferences = (localPreferencesMap.keys + remotePreferencesMap.keys).distinct()
            .mapNotNull { sourceKey ->
                val localSourcePreference = localPreferencesMap[sourceKey]
                val remoteSourcePreference = remotePreferencesMap[sourceKey]

                logcat(LogPriority.DEBUG, logTag) {
                    "Processing source preference key: $sourceKey. " +
                        "Local source preference: ${localSourcePreference != null}, " +
                        "Remote source preference: ${remoteSourcePreference != null}"
                }

                when {
                    localSourcePreference != null && remoteSourcePreference == null -> {
                        logcat(LogPriority.DEBUG, logTag) {
                            "Using local source preference: ${localSourcePreference.sourceKey}."
                        }
                        localSourcePreference
                    }
                    remoteSourcePreference != null && localSourcePreference == null -> {
                        logcat(LogPriority.DEBUG, logTag) {
                            "Using remote source preference: ${remoteSourcePreference.sourceKey}."
                        }
                        remoteSourcePreference
                    }
                    localSourcePreference != null && remoteSourcePreference != null -> {
                        // Merge the individual preferences within the source preferences
                        val mergedPrefs =
                            mergeIndividualPreferences(localSourcePreference.prefs, remoteSourcePreference.prefs)
                        BackupSourcePreferences(sourceKey, mergedPrefs)
                    }
                    else -> null
                }
            }

        logcat(LogPriority.DEBUG, logTag) {
            "Source preferences merge completed. Total merged source preferences: ${mergedSourcePreferences.size}"
        }

        return mergedSourcePreferences
    }

    private fun mergeIndividualPreferences(
        localPrefs: List<BackupPreference>,
        remotePrefs: List<BackupPreference>,
    ): List<BackupPreference> {
        val mergedPrefsMap = (localPrefs + remotePrefs).associateBy { it.key }
        return mergedPrefsMap.values.toList()
    }

    // SY -->
    private fun mergeSavedSearchesLists(
        localSearches: List<BackupSavedSearch>?,
        remoteSearches: List<BackupSavedSearch>?,
    ): List<BackupSavedSearch> {
        val logTag = "MergeSavedSearches"

        // Define a function to create a composite key from a BackupSavedSearch
        fun searchCompositeKey(search: BackupSavedSearch): String {
            return "${search.name}|${search.source}"
        }

        // Create maps using the composite key
        val localSearchMap = localSearches?.associateBy { searchCompositeKey(it) } ?: emptyMap()
        val remoteSearchMap = remoteSearches?.associateBy { searchCompositeKey(it) } ?: emptyMap()

        logcat(LogPriority.DEBUG, logTag) {
            "Starting saved searches merge. Local saved searches: ${localSearches?.size}, " +
                "Remote saved searches: ${remoteSearches?.size}"
        }

        // Merge both saved searches maps
        val mergedSearches = (localSearchMap.keys + remoteSearchMap.keys).distinct().mapNotNull { compositeKey ->
            val localSearch = localSearchMap[compositeKey]
            val remoteSearch = remoteSearchMap[compositeKey]

            logcat(LogPriority.DEBUG, logTag) {
                "Processing saved search key: $compositeKey. Local search: ${localSearch != null}, " +
                    "Remote search: ${remoteSearch != null}"
            }

            when {
                localSearch != null && remoteSearch == null -> {
                    logcat(LogPriority.DEBUG, logTag) { "Using local saved search: ${localSearch.name}." }
                    localSearch
                }
                remoteSearch != null && localSearch == null -> {
                    logcat(LogPriority.DEBUG, logTag) { "Using remote saved search: ${remoteSearch.name}." }
                    remoteSearch
                }

                else -> {
                    logcat(LogPriority.DEBUG, logTag) {
                        "No saved search found for composite key: $compositeKey. Skipping."
                    }
                    null
                }
            }
        }

        logcat(LogPriority.DEBUG, logTag) {
            "Saved searches merge completed. Total merged saved searches: ${mergedSearches.size}"
        }

        return mergedSearches
    }
    // SY <--
}
