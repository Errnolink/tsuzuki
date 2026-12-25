package dev.errnolink.tsuzuki.extension

import android.content.pm.PackageInfo
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import dev.errnolink.tsuzuki.sync.BackupWantedExtension
import dev.errnolink.tsuzuki.sync.BackupWantedExtensions
import dev.errnolink.tsuzuki.sync.ExtensionSync
import eu.kanade.domain.extension.interactor.TrustExtension
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.backup.BackupNotifier
import eu.kanade.tachiyomi.data.backup.create.creators.ExtensionStoresBackupCreator
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupExtensionStore
import eu.kanade.tachiyomi.data.backup.restore.BackupRestorer
import eu.kanade.tachiyomi.data.backup.restore.RestoreOptions
import eu.kanade.tachiyomi.data.backup.restore.restorers.ExtensionStoreRejectedException
import eu.kanade.tachiyomi.data.backup.restore.restorers.ExtensionStoreRestorer
import eu.kanade.tachiyomi.data.sync.SyncManager
import eu.kanade.tachiyomi.network.NetworkHelper
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.protobuf.ProtoBuf
import mihon.data.extension.repository.ExtensionStoreRepositoryImpl
import mihon.data.extension.service.ExtensionStoreService
import mihon.domain.extension.interactor.GetExtensionStores
import mihon.domain.extension.model.NO_SIGNING_KEY
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.data.AndroidDatabaseHandler
import tachiyomi.data.Chapters
import tachiyomi.data.Database
import tachiyomi.data.DateColumnAdapter
import tachiyomi.data.History
import tachiyomi.data.Mangas
import tachiyomi.data.MemoColumnAdapter
import tachiyomi.data.StringListColumnAdapter
import tachiyomi.data.UpdateStrategyColumnAdapter
import java.io.File
import java.util.Properties

class ExtensionStoreRestoreTrustTest {

    private lateinit var db: Database
    private lateinit var handler: AndroidDatabaseHandler
    private lateinit var repository: ExtensionStoreRepositoryImpl
    private lateinit var restorer: ExtensionStoreRestorer
    private lateinit var trustExtension: TrustExtension
    private lateinit var backupCreator: ExtensionStoresBackupCreator

    @BeforeEach
    fun setUp() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { Database.Schema.create(it) }
        db = database(driver)
        handler = AndroidDatabaseHandler(db, driver, Dispatchers.IO)
        val service = ExtensionStoreService(
            network = mockk<NetworkHelper>(relaxed = true),
            json = Json { ignoreUnknownKeys = true },
            protoBuf = ProtoBuf,
        )
        repository = ExtensionStoreRepositoryImpl(service = service, handler = handler)
        restorer = ExtensionStoreRestorer(database = db)
        trustExtension = TrustExtension(
            repository = repository,
            preferences = SourcePreferences(MutableTestPreferenceStore()),
        )
        backupCreator = ExtensionStoresBackupCreator(GetExtensionStores(repository))
    }

    @Test
    fun `restored store starts unapproved and is untrusted until independently approved`() = runBlocking {
        val restored = BackupExtensionStore(
            indexUrl = "https://backup.invalid/index.json",
            name = "Backup Store",
            badgeLabel = "Backup",
            signingKey = KEY_A,
            contactWebsite = "https://backup.invalid",
            contactDiscord = null,
            isLegacy = false,
            extensionListUrl = null,
        )

        restorer(restored)

        val storesBefore = repository.getAll()
        assertEquals(1, storesBefore.size)
        assertFalse(storesBefore.single().isApproved)
        assertFalse(storesBefore.single().isTrustedForExtensions)

        val pkgInfo = PackageInfo().apply {
            packageName = "eu.kanade.tachiyomi.extension.en.test"
            @Suppress("DEPRECATION")
            versionCode = 1
        }
        assertFalse(trustExtension.isTrustedStrict(pkgInfo, listOf(KEY_A), storesBefore))
        assertTrue(ExtensionSync.trustedReposFrom(storesBefore).isEmpty())
        // A backup carries it along, a sync hands on only what was approved here.
        assertEquals(listOf(restored.indexUrl), backupCreator().map { it.indexUrl })
        assertTrue(backupCreator(approvedOnly = true).isEmpty())

        // Independent local approval trusts the store and pins its signing key.
        assertTrue(repository.approve(restored.indexUrl, restored.signingKey).isSuccess)
        val storesAfter = repository.getAll()
        assertTrue(storesAfter.single().isApproved)
        assertTrue(trustExtension.isTrustedStrict(pkgInfo, listOf(KEY_A), storesAfter))
        assertEquals(mapOf(restored.indexUrl.lowercase() to KEY_A), ExtensionSync.trustedReposFrom(storesAfter))
        assertEquals(1, backupCreator().size)
    }

    @Test
    fun `a store that waits for approval survives backup and restore and still waits`() = runBlocking {
        val waiting = BackupExtensionStore(
            indexUrl = "https://backup.invalid/index.json",
            name = "Backup Store",
            badgeLabel = "Backup",
            signingKey = KEY_A,
            contactWebsite = "https://backup.invalid",
            isLegacy = false,
        )
        restorer(waiting)
        db.extension_storeQueries.upsert(
            indexUrl = "https://keyless.invalid/index.json",
            name = "Keyless",
            badgeLabel = "Keyless",
            signingKey = NO_SIGNING_KEY,
            contactWebsite = "https://keyless.invalid",
            contactDiscord = null,
            isLegacy = false,
            extensionListUrl = null,
            approved = false,
        )

        // A restore refuses a store without a key, so a backup does not name it.
        val backup = backupCreator()
        assertEquals(listOf(waiting.indexUrl), backup.map { it.indexUrl })

        setUp()
        backup.forEach { restorer(it) }
        assertEquals(waiting.indexUrl, repository.getAll().single().indexUrl)
        assertFalse(repository.getAll().single().isApproved)
    }

    @Test
    fun `restore rejects pinned signing key change for existing approved store and retains previous row`() = runBlocking {
        val url = "https://approved.invalid/index.json"
        db.extension_storeQueries.upsert(
            indexUrl = url,
            name = "Approved Store",
            badgeLabel = "Approved",
            signingKey = KEY_A,
            contactWebsite = "https://approved.invalid",
            contactDiscord = null,
            isLegacy = false,
            extensionListUrl = null,
            approved = true,
        )

        val maliciousRestore = BackupExtensionStore(
            indexUrl = url,
            name = "Evil Overwrite",
            badgeLabel = "Evil",
            signingKey = KEY_B,
            contactWebsite = "https://evil.invalid",
            contactDiscord = null,
            isLegacy = false,
            extensionListUrl = null,
        )

        assertThrows(ExtensionStoreRejectedException::class.java) {
            runBlocking { restorer(maliciousRestore) }
        }

        val retained = repository.getAll().single()
        assertEquals("Approved Store", retained.name)
        assertEquals(KEY_A, retained.signingKey)
        assertTrue(retained.isApproved)
    }

    @Test
    fun `restore matching existing approved store retains approval`() = runBlocking {
        val url = "https://approved.invalid/index.json"
        db.extension_storeQueries.upsert(
            indexUrl = url,
            name = "Approved Store",
            badgeLabel = "Approved",
            signingKey = KEY_A,
            contactWebsite = "https://approved.invalid",
            contactDiscord = null,
            isLegacy = false,
            extensionListUrl = null,
            approved = true,
        )

        restorer(
            BackupExtensionStore(
                indexUrl = url,
                name = "Same Store",
                badgeLabel = "Same",
                signingKey = KEY_A.uppercase(),
                contactWebsite = "https://approved.invalid",
                contactDiscord = null,
                isLegacy = false,
                extensionListUrl = null,
            ),
        )

        val retained = repository.getAll().single()
        assertEquals("Approved Store", retained.name)
        assertEquals(KEY_A, retained.signingKey)
        assertTrue(retained.isApproved)
    }

    @Test
    fun `restore rejects store with missing or placeholder signing key`() {
        val blankKey = BackupExtensionStore(
            indexUrl = "https://bad.invalid/index.json",
            name = "Blank Key Store",
            signingKey = "",
            contactWebsite = "https://bad.invalid",
            isLegacy = false,
        )
        val placeholderKey = BackupExtensionStore(
            indexUrl = "https://bad2.invalid/index.json",
            name = "Placeholder Key Store",
            signingKey = NO_SIGNING_KEY,
            contactWebsite = "https://bad2.invalid",
            isLegacy = false,
        )

        assertThrows(ExtensionStoreRejectedException::class.java) { runBlocking { restorer(blankKey) } }
        assertThrows(ExtensionStoreRejectedException::class.java) { runBlocking { restorer(placeholderKey) } }
        assertTrue(runBlocking { repository.getAll() }.isEmpty())
    }

    @Test
    fun `a rejected store is an error in a user's restore but not in a sync`() = runBlocking {
        val backup = Backup(
            backupManga = emptyList(),
            backupExtensionStores = listOf(
                BackupExtensionStore(
                    indexUrl = "https://bad.invalid/index.json",
                    name = "Placeholder Key Store",
                    signingKey = NO_SIGNING_KEY,
                    contactWebsite = "https://bad.invalid",
                    isLegacy = false,
                ),
                BackupExtensionStore(
                    indexUrl = "https://good.invalid/index.json",
                    name = "Good Store",
                    signingKey = KEY_A,
                    contactWebsite = "https://good.invalid",
                    isLegacy = false,
                ),
            ),
        )

        assertEquals(0, backupRestorer(isSync = true).restore(backup, storesOnly).size)
        assertEquals(listOf("Good Store"), repository.getAll().map { it.name })

        val errors = backupRestorer(isSync = false).restore(backup, storesOnly)
        assertEquals(1, errors.size)
        assertTrue(errors.single().second.contains("Placeholder Key Store"))
    }

    @Test
    fun `a store that fails to save is still an error in a sync`() = runBlocking {
        val failing = mockk<ExtensionStoreRestorer> {
            coEvery { this@mockk.invoke(any()) } throws java.io.IOException("disk full")
        }
        val backup = Backup(
            backupManga = emptyList(),
            backupExtensionStores = listOf(
                BackupExtensionStore(
                    indexUrl = "https://good.invalid/index.json",
                    name = "Good Store",
                    signingKey = KEY_A,
                    contactWebsite = "https://good.invalid",
                    isLegacy = false,
                ),
            ),
        )

        assertEquals(1, backupRestorer(isSync = true, storeRestorer = failing).restore(backup, storesOnly).size)
    }

    @Test
    fun `a restore never undoes an approval made between its check and its write`(@TempDir dir: File) {
        val url = "https://pending.invalid/index.json"
        // Two connections to one file, like the approval screen and a sync. No wait for a lock.
        fun connect() = JdbcSqliteDriver(
            "jdbc:sqlite:${File(dir, "stores.db").absolutePath}",
            Properties().apply { put("busy_timeout", "0") },
        )
        val restoreDriver = connect().also { Database.Schema.create(it) }
        val approvalDriver = connect()
        val approvals = database(approvalDriver)
        approvals.extension_storeQueries.upsert(
            indexUrl = url,
            name = "Pending Store",
            badgeLabel = "Pending",
            signingKey = KEY_A,
            contactWebsite = "https://pending.invalid",
            contactDiscord = null,
            isLegacy = false,
            extensionListUrl = null,
            approved = false,
        )

        var approved: Boolean? = null
        val approvesAfterFirstRead = object : SqlDriver by restoreDriver {
            override fun <R> executeQuery(
                identifier: Int?,
                sql: String,
                mapper: (SqlCursor) -> QueryResult<R>,
                parameters: Int,
                binders: (SqlPreparedStatement.() -> Unit)?,
            ): QueryResult<R> {
                val result = restoreDriver.executeQuery(identifier, sql, mapper, parameters, binders)
                if (approved == null) {
                    approved = runCatching { approvals.extension_storeQueries.approve(url, KEY_A) }.isSuccess
                }
                return result
            }
        }

        runBlocking {
            ExtensionStoreRestorer(database(approvesAfterFirstRead))(
                BackupExtensionStore(
                    indexUrl = url,
                    name = "Replacement",
                    signingKey = KEY_B,
                    contactWebsite = "https://pending.invalid",
                    isLegacy = false,
                ),
            )
        }

        // The approval either waits for the restore, or stands. It must not succeed and then vanish.
        val row = approvals.extension_storeQueries.get(url).executeAsOne()
        assertEquals(false, approved)
        assertEquals(KEY_B, row.signing_key)
        assertFalse(row.approved)
        restoreDriver.close()
        approvalDriver.close()
    }

    private fun database(driver: SqlDriver) = Database(
        driver,
        Chapters.Adapter(MemoColumnAdapter),
        History.Adapter(DateColumnAdapter),
        Mangas.Adapter(StringListColumnAdapter, UpdateStrategyColumnAdapter, MemoColumnAdapter),
    )

    @Test
    fun `a restore says where to turn on extension sync when it skipped extensions`() = runBlocking {
        val backup = Backup(
            wantedExtensions = BackupWantedExtensions(wanted = listOf(BackupWantedExtension(pkgName = "ext"))),
        )
        val prefs = SyncPreferences(MutableTestPreferenceStore())

        suspend fun noteAfterRestore(
            backup: Backup,
            isSync: Boolean = false,
            installed: Set<String> = emptySet(),
        ): String? {
            val notifier = mockk<BackupNotifier>(relaxed = true)
            val note = mutableListOf<String?>()
            every { notifier.showRestoreComplete(any(), any(), any(), any(), any(), captureNullable(note)) } returns Unit
            backupRestorer(isSync, notifier = notifier, syncPreferences = prefs, installed = installed)
                .restore(backup, storesOnly)
            return note.single()
        }

        assertTrue(noteAfterRestore(backup)!!.contains("Set up sync"))
        prefs.syncService().set(SyncManager.SyncService.SYNCYOMI.value)
        assertTrue(noteAfterRestore(backup)!!.contains("Backup & sync"))

        // Every backup names its extensions, so there is nothing to say when they are all here.
        assertNull(noteAfterRestore(backup, installed = setOf("ext")))
        assertNull(noteAfterRestore(backup, isSync = true))
        assertNull(noteAfterRestore(Backup()))
        prefs.syncExtensions().set(true)
        assertNull(noteAfterRestore(backup))
    }

    private val storesOnly = RestoreOptions(
        libraryEntries = false,
        categories = false,
        appSettings = false,
        extensionStores = true,
        sourceSettings = false,
        savedSearchesFeeds = false,
    )

    private fun backupRestorer(
        isSync: Boolean,
        storeRestorer: ExtensionStoreRestorer = restorer,
        notifier: BackupNotifier = mockk(relaxed = true),
        syncPreferences: SyncPreferences = SyncPreferences(MutableTestPreferenceStore()),
        installed: Set<String> = emptySet(),
    ) = BackupRestorer(
        context = mockk(relaxed = true),
        notifier = notifier,
        isSync = isSync,
        categoriesRestorer = mockk(),
        preferenceRestorer = mockk(),
        extensionStoreRestorer = storeRestorer,
        mangaRestorer = mockk(),
        savedSearchRestorer = mockk(),
        feedRestorer = mockk(),
        handler = handler,
        syncPreferences = syncPreferences,
        installedPackages = { installed },
    )

    private companion object {
        const val KEY_A = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        const val KEY_B = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
    }
}
