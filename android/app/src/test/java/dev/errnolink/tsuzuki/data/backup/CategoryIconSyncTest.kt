package dev.errnolink.tsuzuki.data.backup

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import dev.errnolink.tsuzuki.extension.MutableTestPreferenceStore
import dev.errnolink.tsuzuki.sync.SyncedCopies
import eu.kanade.tachiyomi.data.backup.create.creators.CategoriesBackupCreator
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.restore.restorers.CategoriesRestorer
import eu.kanade.tachiyomi.data.sync.selectSyncSections
import eu.kanade.tachiyomi.data.sync.service.SyncData
import eu.kanade.tachiyomi.data.sync.service.SyncService
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.serialization.protobuf.ProtoNumber
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import tachiyomi.data.AndroidDatabaseHandler
import tachiyomi.data.Chapters
import tachiyomi.data.Database
import tachiyomi.data.DateColumnAdapter
import tachiyomi.data.History
import tachiyomi.data.Mangas
import tachiyomi.data.MemoColumnAdapter
import tachiyomi.data.StringListColumnAdapter
import tachiyomi.data.UpdateStrategyColumnAdapter
import tachiyomi.data.category.CategoryRepositoryImpl
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.RenameCategory
import tachiyomi.domain.category.interactor.SetCategoryIcon
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.library.service.LibraryPreferences
import java.io.File

/** The icon of a category in a backup and between devices, each with a database of its own, through the bytes that are sent. */
class CategoryIconSyncTest {
    private val devices = mutableListOf<Device>()

    private inner class Device {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { Database.Schema.create(it) }
        private val handler = AndroidDatabaseHandler(
            Database(
                driver,
                Chapters.Adapter(MemoColumnAdapter),
                History.Adapter(DateColumnAdapter),
                Mangas.Adapter(StringListColumnAdapter, UpdateStrategyColumnAdapter, MemoColumnAdapter),
            ),
            driver,
        )
        val categories = CategoryRepositoryImpl(handler)
        private val getCategories = GetCategories(categories)
        val restorer = CategoriesRestorer(
            handler,
            getCategories,
            LibraryPreferences(MutableTestPreferenceStore()),
            DownloadPreferences(MutableTestPreferenceStore()),
        )

        init { devices += this }

        suspend fun add(name: String, icon: String? = null) = categories.insert(Category(0, name, 1, 0, hidden = false, icon = icon))
        suspend fun all() = getCategories.await().filterNot(Category::isSystemCategory)
        suspend fun one() = all().single()
        suspend fun backup() = CategoriesBackupCreator(getCategories)()
        suspend fun bytes() = ProtoBuf.encodeToByteArray(Backup.serializer(), Backup(backupCategories = backup()))
        suspend fun setIcon(icon: String) = SetCategoryIcon(categories).await(one(), icon)
        suspend fun sync(from: ByteArray) = restorer.applySync(read(from), backup())
    }

    private fun read(bytes: ByteArray) = ProtoBuf.decodeFromByteArray(Backup.serializer(), bytes).backupCategories

    @AfterEach
    fun tearDown() = devices.forEach { it.driver.close() }

    /** A category as the version before this one wrote it. */
    @Serializable
    private class OldCategory(
        @ProtoNumber(1) val name: String = "",
        @ProtoNumber(2) val order: Long = 0,
        @ProtoNumber(3) val id: Long = 0,
        @ProtoNumber(100) val flags: Long = 0,
        @ProtoNumber(601) val version: Long = 0,
        @ProtoNumber(602) val uid: Long = 0,
        @ProtoNumber(603) val lastModifiedAt: Long = 0,
        @ProtoNumber(900) val hidden: Boolean = false,
    )

    @Serializable
    private class OldBackup(@ProtoNumber(2) val categories: List<OldCategory> = emptyList())

    /** What an older version or another app makes of [bytes]. */
    private fun throughOldVersion(bytes: ByteArray, change: (OldCategory) -> OldCategory = { it }): ByteArray {
        val old = ProtoBuf { encodeDefaults = false }
        val read = old.decodeFromByteArray(OldBackup.serializer(), bytes)
        return old.encodeToByteArray(OldBackup.serializer(), OldBackup(read.categories.map(change)))
    }

    @Test
    fun `a backup brings the icons back, also one that this version does not know`() = runBlocking {
        val from = Device().apply { add("Reading", "crown"); add("Later"); add("Odd", "from_a_newer_app") }
        val to = Device()
        to.restorer(read(from.bytes()))
        assertEquals(listOf("Reading" to "crown", "Later" to null, "Odd" to "from_a_newer_app"), to.all().map { it.name to it.icon })
    }

    @Test
    fun `a backup without the field is read with the tag, and an older version reads a new one`() = runBlocking {
        val from = Device().apply { add("Reading", "crown"); add("Later") }
        val old = throughOldVersion(from.bytes())
        assertEquals(listOf(null, null), read(old).map { it.icon })
        val to = Device()
        to.restorer(read(old))
        assertEquals(listOf("Reading" to null, "Later" to null), to.all().map { it.name to it.icon })
    }

    @Test
    fun `a restore leaves a category that is there already with its icon`() = runBlocking {
        val here = Device().apply { add("Reading", "crown") }
        here.restorer(read(Device().apply { add("Reading", "skull") }.bytes()))
        assertEquals("crown", here.one().icon)
    }

    @Test
    fun `an icon alone goes to the other device and back to the tag, and then nothing is left to send`() = runBlocking {
        val phone = Device().apply { add("Reading") }
        val tablet = Device().apply { sync(phone.bytes()) }
        assertEquals(phone.one().uid, tablet.one().uid)

        for (icon in listOf("crown", Category.TAG_ICON)) {
            val before = phone.one()
            val digests = selectSyncSections(Backup(backupCategories = phone.backup()), emptySet(), full = true).digests
            phone.setIcon(icon)
            assertEquals(before.version + 1, phone.one().version)
            assertNotEquals(
                digests,
                selectSyncSections(Backup(backupCategories = phone.backup()), digests, full = false).digests,
                "the change of $icon would be skipped",
            )

            tablet.sync(phone.bytes())
            assertEquals(icon.takeUnless { it == Category.TAG_ICON }, tablet.one().icon)
            // Taking it over is no change of the tablet's own.
            assertEquals(phone.one().version, tablet.one().version)
            assertEquals(ProtoBuf.encodeToByteArray(BackupCategory.serializer(), tablet.backup().single()).toList(), ProtoBuf.encodeToByteArray(BackupCategory.serializer(), phone.backup().single()).toList())
        }
    }

    @Test
    fun `a rename on another device keeps the icon, whether that device knows icons or not`() = runBlocking {
        val phone = Device().apply { add("Reading", "crown") }
        val tablet = Device().apply { sync(phone.bytes()) }
        RenameCategory(tablet.categories).await(tablet.one().id, "Read now")
        phone.sync(tablet.bytes())
        assertEquals("Read now" to "crown", phone.one().let { it.name to it.icon })

        phone.sync(
            throughOldVersion(phone.bytes()) {
                OldCategory("Weekend", it.order, it.id, it.flags, it.version + 1, it.uid, it.lastModifiedAt + 1, it.hidden)
            },
        )
        assertEquals("Weekend" to "crown", phone.one().let { it.name to it.icon })
        assertEquals("crown", read(phone.bytes()).single().icon)
    }

    @Test
    fun `an icon chosen while a sync is on its way is not overwritten by it`() = runBlocking {
        val phone = Device().apply { add("Reading") }
        val sent = phone.backup()
        val answer = phone.bytes()
        phone.setIcon("crown")
        phone.restorer.applySync(read(answer), sent)
        assertEquals("crown", phone.one().icon)
    }

    private class Merge : SyncService(mockk(relaxed = true), Json, mockk(relaxed = true)) {
        override val lastSynced = SyncedCopies(File("never synced"))

        override suspend fun doSync(syncData: SyncData) = error("not used")
        fun merge(local: BackupCategory, remote: BackupCategory) = mergeSyncData(
            SyncData(backup = Backup(backupCategories = listOf(local))),
            SyncData(backup = Backup(backupCategories = listOf(remote))),
        ).backup!!.backupCategories.single()
    }

    /** WebDAV and Google Drive, where the phone merges the file itself. */
    @Test
    fun `an icon alone wins over the older file, and a file without icons takes none away`() {
        fun category(icon: String?, version: Long, order: Long = 1, uid: Long = 7) =
            BackupCategory("Reading", order, version = version, uid = uid, icon = icon)

        assertEquals("crown", Merge().merge(category("crown", 2), category("sell", 1)).icon)
        assertEquals("skull", Merge().merge(category("crown", 2), category("skull", 3)).icon)
        assertEquals("crown", Merge().merge(category("crown", 2), category(null, 3)).icon)
        assertEquals("crown", Merge().merge(category(null, 3), category("crown", 2)).icon)
        assertNull(Merge().merge(category(null, 1), category(null, 1)).icon)
        // Two that only share the name: by their order, as before.
        assertEquals("skull", Merge().merge(category("crown", 9, uid = 1), category("skull", 1, uid = 2)).icon)
    }
}
