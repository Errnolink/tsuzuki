package dev.errnolink.tsuzuki.mangadex

import dev.errnolink.tsuzuki.sync.SyncedCopies
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupMergedMangaReference
import eu.kanade.tachiyomi.data.sync.service.SyncData
import eu.kanade.tachiyomi.data.sync.service.SyncService
import exh.source.MERGED_SOURCE_ID
import io.mockk.mockk
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/** The file on WebDAV or Google Drive still has the addresses that this device has cleaned. */
class PlainUrlSyncTest {

    private class Merge : SyncService(mockk(relaxed = true), Json, mockk(relaxed = true)) {
        override val lastSynced = SyncedCopies(File("never synced"))

        override suspend fun doSync(syncData: SyncData) = error("not used")
        fun merge(local: List<BackupManga>, remote: List<BackupManga>) =
            mergeSyncData(SyncData(backup = Backup(backupManga = local)), SyncData(backup = Backup(backupManga = remote)))
                .backup!!.backupManga
    }

    private fun manga(url: String, version: Long, vararg chapters: BackupChapter, source: Long = MANGADEX) =
        BackupManga(source = source, url = url, title = "A", favorite = true, version = version, chapters = chapters.toList())

    private fun chapter(url: String, read: Boolean, version: Long) =
        BackupChapter(url = url, name = url, read = read, version = version)

    private fun BackupManga.read() = chapters.filter { it.read }.map { it.url }.toSet()

    @Test
    fun `a title whose address was cleaned stays one title, with what was read elsewhere`() {
        val merged = Merge().merge(
            local = listOf(manga("/manga/a", 2, chapter("/1", true, 2), chapter("/2", false, 1))),
            remote = listOf(manga("/manga/a/", 1, chapter("/1", false, 1), chapter("/2", true, 2))),
        )

        assertEquals(listOf("/manga/a"), merged.map { it.url })
        assertEquals(setOf("/1", "/2"), merged.single().read())
    }

    @Test
    fun `a file that already holds both addresses becomes one title, in either order, without losing progress`() {
        val old = { manga("/manga/a/", 1, chapter("/1", true, 2), chapter("/2", false, 1)) }
        val new = { manga("/manga/a", 2, chapter("/1", false, 1), chapter("/2", true, 2)) }

        for (remote in listOf(listOf(old(), new()), listOf(new(), old()))) {
            // This device has the title, or is new and has nothing yet
            for (local in listOf(emptyList(), listOf(manga("/manga/a", 2, chapter("/1", false, 1), chapter("/2", false, 1))))) {
                val merged = Merge().merge(local, remote.map { it.copy() })

                assertEquals(listOf("/manga/a"), merged.map { it.url })
                assertEquals(setOf("/1", "/2"), merged.single().read())
                assertEquals(2, merged.single().version)
            }
        }
    }

    @Test
    fun `both copies stay when this device kept both`() {
        val both = { listOf(manga("/manga/a/", 1), manga("/manga/a", 1)) }

        assertEquals(listOf("/manga/a/", "/manga/a"), Merge().merge(both(), both()).map { it.url })
    }

    @Test
    fun `a merged title in the file names its part by the clean address`() {
        val reference = BackupMergedMangaReference(mangaSourceId = MANGADEX, mangaUrl = "/manga/a/")
        val merged = manga("/merged", 1, source = MERGED_SOURCE_ID).copy(mergedMangaReferences = listOf(reference))

        val result = Merge().merge(listOf(manga("/manga/a", 1)), listOf(merged))

        assertEquals("/manga/a", result.single { it.source == MERGED_SOURCE_ID }.mergedMangaReferences.single().mangaUrl)
    }

    @Test
    fun `titles of other sources keep their address`() {
        val merged = Merge().merge(listOf(manga("/manga/a", 1, source = 5)), listOf(manga("/manga/a/", 1, source = 5)))

        assertTrue(merged.map { it.url }.containsAll(listOf("/manga/a", "/manga/a/")))
    }

    private companion object {
        const val MANGADEX = 2499283573021220255L
    }
}
