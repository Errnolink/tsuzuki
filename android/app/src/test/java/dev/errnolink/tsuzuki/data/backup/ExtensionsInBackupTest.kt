package dev.errnolink.tsuzuki.data.backup

import android.app.Application
import android.net.Uri
import dev.errnolink.tsuzuki.extension.MutableTestPreferenceStore
import dev.errnolink.tsuzuki.sync.BackupWantedExtensions
import dev.errnolink.tsuzuki.sync.ExtensionSync
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.backup.BackupFileValidator
import eu.kanade.tachiyomi.data.backup.create.BackupCreator
import eu.kanade.tachiyomi.data.backup.create.BackupOptions
import eu.kanade.tachiyomi.data.backup.create.creators.ExtensionStoresBackupCreator
import eu.kanade.tachiyomi.data.backup.create.creators.PreferenceBackupCreator
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.BooleanPreferenceValue
import eu.kanade.tachiyomi.data.sync.SyncManager
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.extension.model.Extension
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.unmockkAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.protobuf.ProtoBuf
import mihon.domain.extension.interactor.GetExtensionStores
import mihon.domain.extension.model.ExtensionStore
import okio.buffer
import okio.gzip
import okio.source
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.InjektScope
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.api.get
import uy.kohesive.injekt.registry.default.DefaultRegistrar
import java.io.File

/** Writes real backup files and reads back which extensions they name. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class ExtensionsInBackupTest {
    private val previous = Injekt
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val sync = SyncPreferences(MutableTestPreferenceStore())
    private var stores = listOf(store("one", KEY_A), store("two", KEY_B))
    private val installed = MutableStateFlow(listOf(extension("ext.one", KEY_A), extension("ext.two", KEY_B)))

    @Before
    fun setUp() {
        Injekt = InjektScope(DefaultRegistrar())
        Injekt.addSingleton<Application>(app)
        Injekt.addSingleton(sync)
        Injekt.addSingleton<SourceManager>(mockk(relaxed = true))
        Injekt.addSingleton<TrackerManager>(mockk(relaxed = true))
        Injekt.addSingleton<ExtensionManager>(mockk { every { installedExtensionsFlow } returns installed })
        Injekt.addSingleton<GetExtensionStores>(mockk { coEvery { get() } answers { stores } })
        mockkConstructor(BackupFileValidator::class)
        every { anyConstructed<BackupFileValidator>().validate(any<Uri>()) } returns mockk()
    }

    @After
    fun tearDown() {
        Injekt = previous
        unmockkAll()
    }

    @Test
    fun `a backup names every installed extension when sync was never set up`() = runBlocking {
        sync.keepExtensionSyncOnUpgrade()

        val section = backup()!!

        assertEquals(listOf("ext.one", "ext.two"), section.names())
        assertEquals(listOf("https://one.invalid/index.pb", "https://two.invalid/index.pb"), section.wanted.map { it.repoIndexUrl })
        assertEquals(listOf(KEY_A, KEY_B), section.wanted.map { it.signingFingerprint })
    }

    @Test
    fun `a backup names every installed extension when sync is set up, with extension sync off or on`() = runBlocking {
        sync.syncService().set(SyncManager.SyncService.SYNCYOMI.value)
        sync.syncExtensions().set(false)
        assertEquals(listOf("ext.one", "ext.two"), backup()!!.names())

        sync.syncExtensions().set(true)
        assertEquals(listOf("ext.one", "ext.two"), backup()!!.names())
    }

    @Test
    fun `a backup names an extension whose store waits for approval, a sync does not`() = runBlocking {
        stores = listOf(store("one", KEY_A), store("two", KEY_B, approved = false))

        assertEquals(listOf("ext.one", "ext.two"), backup()!!.names())
        assertEquals(listOf("ext.one"), ExtensionSync.buildSection()!!.names())
    }

    @Test
    fun `a backup names an extension that is still here after another device removed it, a sync does not`() = runBlocking {
        ExtensionSync.recordUninstall("ext.one")
        ExtensionSync.recordUninstall("ext.gone")

        val file = backup()!!
        assertEquals(listOf("ext.one", "ext.two"), file.names())
        assertEquals(listOf("ext.gone"), file.tombstones.map { it.pkgName })

        val synced = ExtensionSync.buildSection()!!
        assertEquals(listOf("ext.two"), synced.names())
        assertEquals(setOf("ext.one", "ext.gone"), synced.tombstones.map { it.pkgName }.toSet())
    }

    @Test
    fun `a backup file carries a store that waits for approval, a sync does not`() = runBlocking {
        stores = listOf(store("one", KEY_A), store("two", KEY_B, approved = false))

        assertEquals(listOf("one", "two"), written().backupExtensionStores.map { it.name })
        assertEquals(listOf("one"), creator().backupExtensionStores(BackupOptions()).map { it.name })
    }

    @Test
    fun `a backup without app settings names no extensions`() = runBlocking {
        assertNull(backup(BackupOptions(appSettings = false)))
    }

    private fun BackupWantedExtensions.names() = wanted.map { it.pkgName }.sorted()

    private suspend fun backup(options: BackupOptions = BackupOptions()) = written(options).wantedExtensions

    private suspend fun written(options: BackupOptions = BackupOptions()): Backup {
        val file = File(app.cacheDir, "extensions.tachibk").apply { createNewFile() }
        creator().backup(Uri.fromFile(file), options)
        return file.source().gzip().buffer().use {
            ProtoBuf.decodeFromByteArray(Backup.serializer(), it.readByteArray())
        }
    }

    private fun creator() = BackupCreator(
        context = app,
        isAutoBackup = false,
        parser = ProtoBuf,
        getFavorites = mockk { coEvery { await() } returns emptyList() },
        backupPreferences = mockk(),
        mangaRepository = mockk { coEvery { getReadMangaNotInLibrary() } returns emptyList() },
        categoriesBackupCreator = mockk {
            coEvery { this@mockk.invoke() } returns
                listOf(BackupCategory(name = "Reading"))
        },
        mangaBackupCreator = mockk { coEvery { this@mockk.invoke(any(), any()) } returns emptyList() },
        preferenceBackupCreator = mockk<PreferenceBackupCreator> {
            every { createApp(any()) } returns listOf(BackupPreference("a", BooleanPreferenceValue(true)))
            every { createSource(any()) } returns emptyList()
        },
        extensionStoresBackupCreator = ExtensionStoresBackupCreator(Injekt.get()),
        sourcesBackupCreator = mockk { every { this@mockk.invoke(any()) } returns emptyList() },
        feedBackupCreator = mockk { coEvery { this@mockk.invoke() } returns emptyList() },
        savedSearchBackupCreator = mockk { coEvery { this@mockk.invoke() } returns emptyList() },
        getMergedManga = mockk { coEvery { await() } returns emptyList() },
    )

    private fun store(id: String, key: String, approved: Boolean = true) = ExtensionStore(
        indexUrl = "https://$id.invalid/index.pb",
        name = id,
        badgeLabel = id,
        signingKey = key,
        contact = ExtensionStore.Contact("https://$id.invalid", null),
        isLegacy = false,
        extensionListUrl = null,
        isApproved = approved,
    )

    private fun extension(pkg: String, key: String) = Extension.Installed(
        name = pkg, pkgName = pkg, versionName = "1.4.1", versionCode = 1, libVersion = 1.4, lang = "en",
        isNsfw = false, signatureHash = key, storeName = null, pkgFactory = null, sources = emptyList(),
        icon = null, isShared = false,
    )

    private companion object {
        val KEY_A = "a".repeat(64)
        val KEY_B = "b".repeat(64)
    }
}
