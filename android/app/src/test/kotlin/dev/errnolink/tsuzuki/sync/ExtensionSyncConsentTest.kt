package dev.errnolink.tsuzuki.sync

import android.content.Context
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.backup.create.creators.PreferenceBackupCreator
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.BooleanPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.StringSetPreferenceValue
import eu.kanade.tachiyomi.data.backup.restore.restorers.PreferenceRestorer
import eu.kanade.tachiyomi.data.sync.SyncManager
import eu.kanade.tachiyomi.extension.model.Extension
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import mihon.domain.extension.model.ExtensionStore
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import dev.errnolink.tsuzuki.extension.MutableTestPreferenceStore
import tachiyomi.core.common.preference.Preference
import tachiyomi.domain.category.interactor.GetCategories

class ExtensionSyncConsentTest {

    private val approvedStore = ExtensionStore(
        indexUrl = "https://example.invalid/index.pb",
        name = "Approved Store",
        badgeLabel = "Approved",
        signingKey = KEY_A,
        contact = ExtensionStore.Contact("https://example.invalid", null),
        isLegacy = false,
        extensionListUrl = null,
        isApproved = true,
    )

    private val unapprovedStore = approvedStore.copy(
        indexUrl = "https://restored.invalid/index.pb",
        name = "Restored Store",
        isApproved = false,
    )

    private fun availableExt(
        pkg: String,
        store: ExtensionStore = approvedStore,
    ): Extension.Available = Extension.Available(
        name = pkg,
        pkgName = pkg,
        versionName = "1.4.1",
        versionCode = 1,
        libVersion = 1.4,
        lang = "en",
        isNsfw = false,
        sources = emptyList(),
        apkUrl = "https://example.invalid/$pkg.apk",
        iconUrl = "https://example.invalid/$pkg.png",
        signatureHash = store.signingKey,
        storeName = store.name,
        store = store,
    )

    private fun installedExt(pkg: String): Extension.Installed = Extension.Installed(
        name = pkg,
        pkgName = pkg,
        versionName = "1.4.1",
        versionCode = 1,
        libVersion = 1.4,
        lang = "en",
        isNsfw = false,
        sources = emptyList(),
        pkgFactory = null,
        icon = null,
        isShared = false,
        signatureHash = KEY_A,
        storeName = approvedStore.name,
        store = approvedStore,
    )

    @Test
    fun `sync extension defaults are off and require explicit local opt-in`() {
        val prefs = SyncPreferences(MutableTestPreferenceStore())
        assertFalse(prefs.syncExtensions().get())
        assertFalse(prefs.syncExtensionInstallConsent().get())
        assertFalse(prefs.syncUninstalls().get())
        assertFalse(ExtensionSync.hasLocalInstallConsent(prefs))
    }

    @Test
    fun `an upgrade keeps extension sync on only where sync was set up`() {
        val prefs = SyncPreferences(MutableTestPreferenceStore())
        prefs.syncService().set(SyncManager.SyncService.SYNCYOMI.value)

        prefs.keepExtensionSyncOnUpgrade()

        assertTrue(prefs.syncExtensions().isSet() && prefs.syncExtensions().get())
        assertTrue(prefs.syncUninstalls().isSet() && prefs.syncUninstalls().get())
        // Installs still need this device's own consent.
        assertFalse(ExtensionSync.hasLocalInstallConsent(prefs))
    }

    @Test
    fun `an upgrade keeps a setting the user turned off`() {
        val prefs = SyncPreferences(MutableTestPreferenceStore())
        prefs.syncService().set(SyncManager.SyncService.SYNCYOMI.value)
        prefs.syncExtensions().set(false)

        prefs.keepExtensionSyncOnUpgrade()

        assertFalse(prefs.syncExtensions().get())
    }

    @Test
    fun `setting up sync later leaves extension sync off`() {
        val prefs = SyncPreferences(MutableTestPreferenceStore())
        prefs.keepExtensionSyncOnUpgrade()
        assertFalse(prefs.syncExtensions().isSet() || prefs.syncUninstalls().isSet())

        prefs.syncService().set(SyncManager.SyncService.SYNCYOMI.value)
        prefs.keepExtensionSyncOnUpgrade()

        assertFalse(prefs.syncExtensions().get())
        assertFalse(prefs.syncUninstalls().get())
    }

    @Test
    fun `backups and sync do not carry this device's extension sync choice`() {
        val store = MutableTestPreferenceStore()
        SyncPreferences(store).syncExtensions().set(true)
        SyncPreferences(store).syncUninstalls().set(true)
        store.getBoolean("some_normal_pref", false).set(true)

        val exported = PreferenceBackupCreator(sourceManager = mockk(), preferenceStore = store).createApp(true)

        assertEquals(listOf("some_normal_pref"), exported.map { it.key })
    }

    @Test
    fun `extensions that were left out are explained by reason`() {
        fun wanted(pkg: String) = BackupWantedExtension(pkgName = pkg, updatedAt = 100L)
        val resolved = ExtensionSyncRules.resolve(
            BackupWantedExtensions(
                wanted = listOf(wanted("a"), wanted("b"), wanted("c"), wanted("d")),
                tombstones = listOf(BackupExtensionTombstone("kept", deletedAt = 100L)),
            ),
        )

        val notInstalled = ExtensionSyncRules.notInstalled(
            resolved,
            listOf(
                ExtensionSyncRules.Change("a", ExtensionSyncRules.Action.SKIPPED, ExtensionSyncRules.REASON_CONSENT_REQUIRED),
                ExtensionSyncRules.Change("b", ExtensionSyncRules.Action.SKIPPED, ExtensionSyncRules.REASON_CONSENT_REQUIRED),
                ExtensionSyncRules.Change("c", ExtensionSyncRules.Action.FAILED, "HTTP 404"),
                ExtensionSyncRules.Change("d", ExtensionSyncRules.Action.INSTALLED),
                ExtensionSyncRules.Change("kept", ExtensionSyncRules.Action.SKIPPED, ExtensionSyncRules.REASON_UNINSTALLS_DISABLED),
            ),
        )

        val lines = ExtensionSyncRules.explainNotInstalled(notInstalled)
        assertEquals(2, lines.size)
        assertTrue(lines[0].startsWith("2 synced extensions") && lines[0].contains("Allow synced extension installs"))
        assertTrue(lines[1].startsWith("1 synced extension ") && lines[1].contains("failed"))
        assertTrue(ExtensionSyncRules.explainNotInstalled(emptySet()).isEmpty())
    }

    @Test
    fun `planChanges skips installs with REASON_CONSENT_REQUIRED when allowInstalls is false`() {
        val resolved = ExtensionSyncRules.resolve(
            BackupWantedExtensions(
                wanted = listOf(
                    BackupWantedExtension(
                        pkgName = "eu.kanade.tachiyomi.extension.en.sample",
                        repoIndexUrl = approvedStore.indexUrl,
                        signingFingerprint = KEY_A,
                        versionCode = 1,
                        updatedAt = 100L,
                        versionName = "1.4.1",
                    ),
                ),
            ),
        )

        val changes = ExtensionSyncRules.planChanges(
            resolved = resolved,
            installed = emptyMap(),
            catalog = mapOf(
                "eu.kanade.tachiyomi.extension.en.sample" to ExtensionSyncRules.CatalogEntry(approvedStore.indexUrl, true),
            ),
            trustedRepos = mapOf(approvedStore.indexUrl.lowercase() to KEY_A),
            syncUninstalls = false,
            allowInstalls = false,
        )

        assertEquals(
            listOf(
                ExtensionSyncRules.Change(
                    pkgName = "eu.kanade.tachiyomi.extension.en.sample",
                    action = ExtensionSyncRules.Action.SKIPPED,
                    reason = ExtensionSyncRules.REASON_CONSENT_REQUIRED,
                ),
            ),
            changes,
        )
    }

    @Test
    fun `reconcileWith blocks sync installs until explicit local consent is granted`() = runBlocking {
        val prefs = SyncPreferences(MutableTestPreferenceStore())
        prefs.syncExtensions().set(true)
        // Local install consent not granted yet.

        val pkg = "eu.kanade.tachiyomi.extension.en.sample"
        val remote = BackupWantedExtensions(
            wanted = listOf(
                BackupWantedExtension(
                    pkgName = pkg,
                    repoIndexUrl = approvedStore.indexUrl,
                    signingFingerprint = KEY_A,
                    versionCode = 1,
                    updatedAt = 100L,
                    versionName = "1.4.1",
                ),
            ),
            syncUninstalls = true,
        )

        var catalogFetched = false
        val installedCalls = mutableListOf<String>()
        val (_, changesWithoutConsent) = ExtensionSync.reconcileWith(
            local = BackupWantedExtensions(),
            remote = remote,
            installed = emptyMap(),
            stores = listOf(approvedStore),
            syncPrefs = prefs,
            fetchCatalog = {
                catalogFetched = true
                listOf(availableExt(pkg))
            },
            cachedCatalog = { emptyList() },
            uninstall = {},
            installBatch = { list ->
                installedCalls.addAll(list.map { it.pkgName })
                list.map { ExtensionSyncRules.Change(it.pkgName, ExtensionSyncRules.Action.INSTALLED) }
            },
        )

        assertFalse(catalogFetched)
        assertTrue(installedCalls.isEmpty())
        assertEquals(
            listOf(ExtensionSyncRules.Change(pkg, ExtensionSyncRules.Action.SKIPPED, ExtensionSyncRules.REASON_CONSENT_REQUIRED)),
            changesWithoutConsent,
        )

        // Grant explicit local consent on this device.
        ExtensionSync.setLocalInstallConsent(true, prefs)
        val (_, changesWithConsent) = ExtensionSync.reconcileWith(
            local = BackupWantedExtensions(),
            remote = remote,
            installed = emptyMap(),
            stores = listOf(approvedStore),
            syncPrefs = prefs,
            fetchCatalog = {
                catalogFetched = true
                listOf(availableExt(pkg))
            },
            cachedCatalog = { emptyList() },
            uninstall = {},
            installBatch = { list ->
                installedCalls.addAll(list.map { it.pkgName })
                list.map { ExtensionSyncRules.Change(it.pkgName, ExtensionSyncRules.Action.INSTALLED) }
            },
        )

        assertTrue(catalogFetched)
        assertEquals(listOf(pkg), installedCalls)
        assertEquals(
            listOf(ExtensionSyncRules.Change(pkg, ExtensionSyncRules.Action.INSTALLED)),
            changesWithConsent,
        )
    }

    @Test
    fun `reconcileWith defaults synced uninstalls off and ignores remote syncUninstalls override`() = runBlocking {
        val prefs = SyncPreferences(MutableTestPreferenceStore())
        prefs.syncExtensions().set(true)
        // Local syncUninstalls stays at its default (false).

        val pkg = "eu.kanade.tachiyomi.extension.en.keepme"
        val remoteWithUninstallsTrue = BackupWantedExtensions(
            tombstones = listOf(BackupExtensionTombstone(pkg, deletedAt = 500L)),
            syncUninstalls = true,
        )

        val uninstalled = mutableListOf<String>()
        val (_, changesDefaultOff) = ExtensionSync.reconcileWith(
            local = BackupWantedExtensions(),
            remote = remoteWithUninstallsTrue,
            installed = mapOf(pkg to installedExt(pkg)),
            stores = listOf(approvedStore),
            syncPrefs = prefs,
            fetchCatalog = { emptyList() },
            cachedCatalog = { emptyList() },
            uninstall = { uninstalled.add(it.pkgName) },
            installBatch = { emptyList() },
        )

        assertTrue(uninstalled.isEmpty())
        assertEquals(
            listOf(ExtensionSyncRules.Change(pkg, ExtensionSyncRules.Action.SKIPPED, ExtensionSyncRules.REASON_UNINSTALLS_DISABLED)),
            changesDefaultOff,
        )

        // Explicit local opt-in to synced uninstalls is honored even when remote payload says syncUninstalls = false.
        prefs.syncUninstalls().set(true)
        val remoteWithUninstallsFalse = BackupWantedExtensions(
            tombstones = listOf(BackupExtensionTombstone(pkg, deletedAt = 500L)),
            syncUninstalls = false,
        )
        val (_, changesLocalEnabled) = ExtensionSync.reconcileWith(
            local = BackupWantedExtensions(),
            remote = remoteWithUninstallsFalse,
            installed = mapOf(pkg to installedExt(pkg)),
            stores = listOf(approvedStore),
            syncPrefs = prefs,
            fetchCatalog = { emptyList() },
            cachedCatalog = { emptyList() },
            uninstall = { uninstalled.add(it.pkgName) },
            installBatch = { emptyList() },
        )

        assertEquals(listOf(pkg), uninstalled)
        assertEquals(
            listOf(ExtensionSyncRules.Change(pkg, ExtensionSyncRules.Action.UNINSTALLED)),
            changesLocalEnabled,
        )
    }

    @Test
    fun `an extension kept after a remote uninstall is not published as wanted again`() {
        val pkg = "eu.kanade.tachiyomi.extension.en.keepme"
        val held = ExtensionSync.StoreState(tombstones = mapOf(pkg to 500L))

        val (section, firstSeen) = section(held, pkg, now = 900L)

        assertTrue(section!!.wanted.isEmpty())
        assertEquals(listOf(BackupExtensionTombstone(pkg, 500L)), section.tombstones)
        assertTrue(firstSeen.isEmpty())

        // An update of the kept copy does not bring it back, and neither does a late first-seen stamp.
        assertEquals(held, held.afterUpdate(pkg, now = 900L))
        assertEquals(held, held.withFirstSeen(mapOf(pkg to 900L)))
    }

    @Test
    fun `a manual install clears the tombstone and publishes the extension`() {
        val pkg = "eu.kanade.tachiyomi.extension.en.keepme"
        val installed = ExtensionSync.StoreState(tombstones = mapOf(pkg to 500L)).afterInstall(pkg, now = 900L)

        val (section, _) = section(installed, pkg, now = 950L)

        assertTrue(section!!.tombstones.isEmpty())
        assertEquals(listOf(pkg to 900L), section.wanted.map { it.pkgName to it.updatedAt })
    }

    @Test
    fun `a manual install or uninstall during a reconcile wins over its result`() {
        val pkg = "eu.kanade.tachiyomi.extension.en.keepme"
        val tombstoned = mapOf(pkg to ExtensionSyncRules.PkgResolution.Tombstoned(500L))
        val wanted = mapOf(
            pkg to ExtensionSyncRules.PkgResolution.Wanted(BackupWantedExtension(pkgName = pkg, updatedAt = 500L)),
        )
        val installed = ExtensionSync.StoreState(tombstones = mapOf(pkg to 500L)).afterInstall(pkg, now = 900L)
        val uninstalled = ExtensionSync.StoreState(tombstones = mapOf(pkg to 900L))

        assertEquals(installed, installed.afterReconcile(tombstoned, emptySet(), setOf(pkg)))
        assertEquals(uninstalled, uninstalled.afterReconcile(wanted, emptySet(), setOf(pkg)))

        // Without a newer local event the result is taken over.
        val before = ExtensionSync.StoreState(wantedAt = mapOf(pkg to 100L))
        assertEquals(
            ExtensionSync.StoreState(tombstones = mapOf(pkg to 500L)),
            before.afterReconcile(tombstoned, emptySet(), setOf(pkg)),
        )
    }

    @Test
    fun `a cancelled uninstall is asked once per removal`() = runBlocking {
        val pkg = "eu.kanade.tachiyomi.extension.en.keepme"
        val prefs = SyncPreferences(MutableTestPreferenceStore())
        prefs.syncExtensions().set(true)
        prefs.syncUninstalls().set(true)
        // Stays installed throughout: the user cancels Android's dialog.
        val ext = installedExt(pkg).copy(isShared = true)
        var state = ExtensionSync.StoreState(wantedAt = mapOf(pkg to 100L))
        var asked = 0

        suspend fun reconcile(remoteDeletedAt: Long?) {
            val (local, _) = ExtensionSync.sectionFrom(state, listOf(ext), listOf(approvedStore), true, now = 900L)
            val (resolved, _) = ExtensionSync.reconcileWith(
                local = local!!,
                remote = remoteDeletedAt?.let {
                    BackupWantedExtensions(tombstones = listOf(BackupExtensionTombstone(pkg, it)))
                },
                installed = mapOf(pkg to ext),
                stores = listOf(approvedStore),
                syncPrefs = prefs,
                fetchCatalog = { emptyList() },
                cachedCatalog = { emptyList() },
                uninstall = { asked++ },
                installBatch = { emptyList() },
            )
            state = state.afterReconcile(resolved, emptySet(), setOf(pkg))
        }

        reconcile(remoteDeletedAt = 500L)
        assertEquals(1, asked)

        // The next app start, and a sync that brings the same removal again.
        reconcile(remoteDeletedAt = null)
        reconcile(remoteDeletedAt = 500L)
        assertEquals(1, asked)

        // A later removal is a new question.
        reconcile(remoteDeletedAt = 700L)
        assertEquals(2, asked)
    }

    private fun section(state: ExtensionSync.StoreState, pkg: String, now: Long) = ExtensionSync.sectionFrom(
        state = state,
        installed = listOf(installedExt(pkg)),
        stores = listOf(approvedStore),
        syncUninstalls = false,
        now = now,
    )

    @Test
    fun `reconcileWith skips extensions from unapproved restored store even with local consent`() = runBlocking {
        val prefs = SyncPreferences(MutableTestPreferenceStore())
        prefs.syncExtensions().set(true)
        ExtensionSync.setLocalInstallConsent(true, prefs)

        val pkg = "eu.kanade.tachiyomi.extension.en.restored"
        val remote = BackupWantedExtensions(
            wanted = listOf(
                BackupWantedExtension(
                    pkgName = pkg,
                    repoIndexUrl = unapprovedStore.indexUrl,
                    signingFingerprint = KEY_A,
                    versionCode = 1,
                    updatedAt = 100L,
                    versionName = "1.4.1",
                ),
            ),
        )

        val installedCalls = mutableListOf<String>()
        val (_, changes) = ExtensionSync.reconcileWith(
            local = BackupWantedExtensions(),
            remote = remote,
            installed = emptyMap(),
            stores = listOf(unapprovedStore),
            syncPrefs = prefs,
            fetchCatalog = { listOf(availableExt(pkg, store = unapprovedStore)) },
            cachedCatalog = { emptyList() },
            uninstall = {},
            installBatch = { list ->
                installedCalls.addAll(list.map { it.pkgName })
                emptyList()
            },
        )

        assertTrue(installedCalls.isEmpty())
        assertEquals(
            listOf(ExtensionSyncRules.Change(pkg, ExtensionSyncRules.Action.SKIPPED, ExtensionSyncRules.REASON_UNTRUSTED_REPO)),
            changes,
        )
    }

    @Test
    fun `PreferenceRestorer refuses to overwrite local sync consent, uninstall toggle, or appState trusted extensions`() = runBlocking {
        val store = MutableTestPreferenceStore()
        val syncPrefs = SyncPreferences(store)
        val sourcePrefs = SourcePreferences(store)

        val restorer = PreferenceRestorer(
            context = mockk<Context>(relaxed = true),
            getCategories = mockk<GetCategories>(relaxed = true),
            preferenceStore = store,
        )

        val craftedBackupPrefs = listOf(
            BackupPreference(SyncPreferences.PREF_SYNC_EXTENSIONS, BooleanPreferenceValue(true)),
            BackupPreference(SyncPreferences.PREF_SYNC_UNINSTALLS, BooleanPreferenceValue(true)),
            BackupPreference(
                Preference.appStateKey(SyncPreferences.PREF_SYNC_EXTENSION_INSTALL_CONSENT),
                BooleanPreferenceValue(true),
            ),
            BackupPreference(
                Preference.appStateKey("trusted_extensions"),
                StringSetPreferenceValue(setOf("evil.pkg:1:deadbeef")),
            ),
            BackupPreference("some_normal_pref", BooleanPreferenceValue(true)),
        )

        restorer.restorePreferences(craftedBackupPrefs, store)

        assertFalse(syncPrefs.syncExtensions().get())
        assertFalse(syncPrefs.syncUninstalls().get())
        assertFalse(syncPrefs.syncExtensionInstallConsent().get())
        assertTrue(sourcePrefs.trustedExtensions().get().isEmpty())
        assertTrue(store.getBoolean("some_normal_pref", false).get())
    }

    private companion object {
        const val KEY_A = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
    }
}
