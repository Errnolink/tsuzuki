package eu.kanade.domain.sync

import eu.kanade.domain.sync.models.SyncSettings
import eu.kanade.tachiyomi.data.sync.SyncManager
import eu.kanade.tachiyomi.data.sync.models.SyncTriggerOptions
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.domain.sync.SyncCategoryState
import java.security.MessageDigest
import java.util.UUID

class SyncPreferences(
    private val preferenceStore: PreferenceStore,
) {
    private fun deviceString(key: String, default: String = ""): Preference<String> {
        val local = preferenceStore.getString(Preference.appStateKey(key), default)
        val legacy = preferenceStore.getString(key, default)
        if (legacy.isSet()) {
            if (!local.isSet()) local.set(legacy.get())
            legacy.delete()
        }
        return local
    }

    private val host = deviceString("connection_sync_client_host", "https://sync.tachiyomi.org")
    private val token = deviceString("connection_sync_client_api_key")
    val pairedPcName = deviceString("sync_paired_pc_name")
    val hubId = preferenceStore.getString(Preference.appStateKey("sync_hub_id"), "")
    // Older QR pairings persisted this key even when the optional name was empty.
    internal val paired = preferenceStore.getBoolean(Preference.appStateKey("sync_hub_paired"), pairedPcName.isSet())
    private val saved = preferenceStore.getString(Preference.appStateKey("sync_v2_identity"), "")

    fun clientHost() = host
    fun clientAPIKey() = token

    // Only a PC on the local network can be looked for. One reached by name, through Tailscale or
    // over the internet stays an ordinary server, also when it was marked as paired before.
    fun isPairedHub() = syncService().get() == SyncManager.SyncService.SYNCYOMI.value && paired.get() && isLanAddress(host.get())

    // How automatic sync fares, kept on this phone only. Written by SyncHealth.
    val syncFailures = preferenceStore.getInt(Preference.appStateKey("sync_failures"), 0)
    val syncTrouble = preferenceStore.getString(Preference.appStateKey("sync_trouble"), "")
    val titlesMissing = preferenceStore.getBoolean(Preference.appStateKey("sync_titles_missing"), false)
    val restoreFailedAt = preferenceStore.getLong(Preference.appStateKey("sync_restore_failed_at"), -1L)

    fun forgetTrouble() {
        syncFailures.delete()
        syncTrouble.delete()
        titlesMissing.delete()
        restoreFailedAt.delete()
    }

    @Synchronized
    fun configureServer(address: String = host.get(), key: String = token.get(), pcName: String? = null) {
        if (pcName == null && host.get() == address && token.get() == key) return
        if (host.get() != address || token.get() != key) {
            hubId.delete()
        }
        if (pcName == null) pairedPcName.delete() else pairedPcName.set(pcName)
        paired.set(pcName != null)
        host.set(address)
        token.set(key)
        forgetTrouble()
        prepareSyncIdentity()
    }

    // Only an authenticated response from the configured endpoint may bootstrap the id.
    // A DNS-SD record alone is never enough to change either identity or address.
    @Synchronized
    fun rememberHub(id: String, address: String) {
        if (!id.matches(Regex("[0-9a-f]{32}"))) return
        val firstContact = hubId.get().isEmpty()
        if (firstContact && address != host.get()) return
        if (firstContact && saved.get().isNotEmpty()) prepareSyncIdentity()
        hubId.set(id)
        if (isLanAddress(address)) paired.set(true)
        host.set(address)
        if (firstContact) saved.set(currentSyncIdentity()) else prepareSyncIdentity()
    }

    private fun isLanAddress(address: String): Boolean {
        val parts = address.trim().toHttpUrlOrNull()?.host?.split('.')?.map { it.toIntOrNull() ?: return false } ?: return false
        if (parts.size != 4) return false
        val (a, b) = parts
        return a == 10 || a == 172 && b in 16..31 || a == 192 && b == 168 || a == 169 && b == 254
    }

    fun lastSyncTimestamp() = preferenceStore.getLong(Preference.appStateKey("last_sync_timestamp"), 0L)

    fun lastSyncEtag() = preferenceStore.getString("sync_etag", "")

    fun syncInterval() = preferenceStore.getInt("sync_interval", 0)
    fun syncService() = preferenceStore.getInt("sync_service", 0)

    val categoryState = SyncCategoryState(preferenceStore)

    fun syncCursor() = preferenceStore.getLong(Preference.appStateKey("sync_v2_cursor"), 0)
    fun fullSyncRequested() = preferenceStore.getBoolean(Preference.appStateKey("sync_v2_full_requested"), true)
    fun lastFullSync() = preferenceStore.getLong(Preference.appStateKey("sync_v2_last_full"), 0)
    fun lastPushedAt() = preferenceStore.getLong(Preference.appStateKey("sync_v2_last_pushed"), 0)
    fun capabilities() = preferenceStore.getInt(Preference.appStateKey("sync_v2_capabilities"), 0)
    fun syncCaps() = preferenceStore.getString(Preference.appStateKey("sync_v2_caps"), "")
    fun capabilitiesProbedAt() = preferenceStore.getLong(Preference.appStateKey("sync_v2_caps_probed_at"), 0L)
    fun sectionDigests() = preferenceStore.getStringSet(Preference.appStateKey("sync_v2_sections"), emptySet())
    fun pushedManga() = preferenceStore.getString(Preference.appStateKey("sync_v2_pushed_manga"), "")

    @Synchronized
    fun prepareSyncIdentity(): String {
        val identity = currentSyncIdentity()
        if (saved.get() != identity) {
            syncCursor().delete()
            fullSyncRequested().delete()
            lastFullSync().delete()
            lastPushedAt().delete()
            capabilities().delete()
            syncCaps().delete()
            capabilitiesProbedAt().delete()
            sectionDigests().delete()
            pushedManga().delete()
            if (saved.get().isNotEmpty()) categoryState.reset()
            saved.set(identity)
        }
        return identity
    }

    fun currentSyncIdentity(): String {
        val server = hubId.get().ifEmpty { host.get().trim().trimEnd('/') }
        return MessageDigest.getInstance("SHA-256")
            .digest("$server\n${token.get().trim()}".toByteArray())
            .joinToString("") { "%02x".format(it) }
    }

    // KMK -->
    fun webDavUrl() = preferenceStore.getString("connection_webdav_url", "")
    fun webDavUsername() = preferenceStore.getString("connection_webdav_username", "")
    fun webDavPassword() = preferenceStore.getString("connection_webdav_password", "")
    fun webDavFolder() = preferenceStore.getString("connection_webdav_folder", "komikku")
    // KMK <--

    fun googleDriveAccessToken() = preferenceStore.getString(
        Preference.appStateKey("connection_google_drive_access_token"),
        "",
    )

    fun googleDriveRefreshToken() = preferenceStore.getString(
        Preference.appStateKey("connection_google_drive_refresh_token"),
        "",
    )

    fun uniqueDeviceID(): String {
        val uniqueIDPreference = preferenceStore.getString(Preference.appStateKey("unique_device_id"), "")

        // Retrieve the current value of the preference
        var uniqueID = uniqueIDPreference.get()
        if (uniqueID.isBlank()) {
            uniqueID = UUID.randomUUID().toString()
            uniqueIDPreference.set(uniqueID)
        }

        return uniqueID
    }

    fun isSyncEnabled(): Boolean {
        return syncService().get() != SyncManager.SyncService.NONE.value
    }

    fun getSyncSettings(): SyncSettings {
        return SyncSettings(
            libraryEntries = preferenceStore.getBoolean("sync_library_entries", true).get(),
            categories = preferenceStore.getBoolean("sync_categories", true).get(),
            chapters = preferenceStore.getBoolean("sync_chapters", true).get(),
            tracking = preferenceStore.getBoolean("sync_tracking", true).get(),
            history = preferenceStore.getBoolean("sync_history", true).get(),
            appSettings = preferenceStore.getBoolean("sync_appSettings", true).get(),
            extensionStores = preferenceStore.getBoolean("sync_extensionStores", true).get(),
            sourceSettings = preferenceStore.getBoolean("sync_sourceSettings", true).get(),
            privateSettings = preferenceStore.getBoolean("sync_privateSettings", true).get(),

            // SY -->
            customInfo = preferenceStore.getBoolean("sync_customInfo", true).get(),
            readEntries = preferenceStore.getBoolean("sync_readEntries", true).get(),
            savedSearchesFeeds = preferenceStore.getBoolean("sync_savedSearchesFeeds", true).get(),
            // SY <--
        )
    }

    fun setSyncSettings(syncSettings: SyncSettings) {
        preferenceStore.getBoolean("sync_library_entries", true).set(syncSettings.libraryEntries)
        preferenceStore.getBoolean("sync_categories", true).set(syncSettings.categories)
        preferenceStore.getBoolean("sync_chapters", true).set(syncSettings.chapters)
        preferenceStore.getBoolean("sync_tracking", true).set(syncSettings.tracking)
        preferenceStore.getBoolean("sync_history", true).set(syncSettings.history)
        preferenceStore.getBoolean("sync_appSettings", true).set(syncSettings.appSettings)
        preferenceStore.getBoolean("sync_extensionStores", true).set(syncSettings.extensionStores)
        preferenceStore.getBoolean("sync_sourceSettings", true).set(syncSettings.sourceSettings)
        preferenceStore.getBoolean("sync_privateSettings", true).set(syncSettings.privateSettings)

        // SY -->
        preferenceStore.getBoolean("sync_customInfo", true).set(syncSettings.customInfo)
        preferenceStore.getBoolean("sync_readEntries", true).set(syncSettings.readEntries)
        preferenceStore.getBoolean("sync_savedSearchesFeeds", true).set(syncSettings.savedSearchesFeeds)
        // SY <--
    }

    fun getSyncTriggerOptions(): SyncTriggerOptions {
        return SyncTriggerOptions(
            syncOnChapterRead = preferenceStore.getBoolean("sync_on_chapter_read", true).get(),
            syncOnChapterOpen = preferenceStore.getBoolean("sync_on_chapter_open", true).get(),
            syncOnAppStart = preferenceStore.getBoolean("sync_on_app_start", true).get(),
            syncOnAppResume = preferenceStore.getBoolean("sync_on_app_resume", true).get(),
            syncOnReaderPause = preferenceStore.getBoolean("sync_on_reader_pause", true).get(),
            syncOnReaderExit = preferenceStore.getBoolean("sync_on_reader_exit", true).get(),
            syncOnPageChange = preferenceStore.getBoolean("sync_on_page_change", true).get(),
        )
    }

    fun setSyncTriggerOptions(syncTriggerOptions: SyncTriggerOptions) {
        preferenceStore.getBoolean("sync_on_chapter_read", true)
            .set(syncTriggerOptions.syncOnChapterRead)
        preferenceStore.getBoolean("sync_on_chapter_open", true)
            .set(syncTriggerOptions.syncOnChapterOpen)
        preferenceStore.getBoolean("sync_on_app_start", true)
            .set(syncTriggerOptions.syncOnAppStart)
        preferenceStore.getBoolean("sync_on_app_resume", true)
            .set(syncTriggerOptions.syncOnAppResume)
        preferenceStore.getBoolean("sync_on_reader_pause", true).set(syncTriggerOptions.syncOnReaderPause)
        preferenceStore.getBoolean("sync_on_reader_exit", true).set(syncTriggerOptions.syncOnReaderExit)
        preferenceStore.getBoolean("sync_on_page_change", true).set(syncTriggerOptions.syncOnPageChange)
    }

    // KMK -->
    fun showSyncingProgressBanner() = preferenceStore.getBoolean(
        Preference.appStateKey("pref_show_syncing_progress_banner_key"),
        true,
    )
    fun syncExtensions() = preferenceStore.getBoolean(PREF_SYNC_EXTENSIONS, false)
    fun syncExtensionInstallConsent() = preferenceStore.getBoolean(
        Preference.appStateKey(PREF_SYNC_EXTENSION_INSTALL_CONSENT),
        false,
    )
    fun syncUninstalls() = preferenceStore.getBoolean(PREF_SYNC_UNINSTALLS, false)

    /** `REASON:package` for each wanted extension that the last reconcile left out. */
    fun extensionsNotInstalled() = preferenceStore.getStringSet(
        Preference.appStateKey("sync_extensions_not_installed"),
        emptySet(),
    )

    /**
     * Both defaults were on until they became opt-in. On the first start with this version, a device
     * that already has sync set up gets them written down as on. The marker keeps a device that sets
     * up sync later on the new defaults.
     */
    fun keepExtensionSyncOnUpgrade() {
        val checked = preferenceStore.getBoolean(Preference.appStateKey("extension_sync_upgrade_checked"), false)
        if (checked.get()) return
        if (isSyncEnabled()) {
            listOf(syncExtensions(), syncUninstalls()).forEach { if (!it.isSet()) it.set(true) }
        }
        checked.set(true)
    }
    // KMK <--

    companion object {
        const val PREF_SYNC_EXTENSIONS = "pref_sync_extensions"
        const val PREF_SYNC_UNINSTALLS = "pref_sync_uninstalls"
        const val PREF_SYNC_EXTENSION_INSTALL_CONSENT = "pref_sync_extension_install_consent"

        val LOCAL_ONLY_PREF_KEYS = setOf(
            PREF_SYNC_EXTENSIONS,
            PREF_SYNC_UNINSTALLS,
        )
    }
}
