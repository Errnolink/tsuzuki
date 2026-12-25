package dev.errnolink.tsuzuki.data.backup

import android.net.Uri
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupMergedMangaReference
import eu.kanade.tachiyomi.data.backup.restore.BackupRestorer
import eu.kanade.tachiyomi.data.backup.restore.RestoreOptions
import exh.source.MERGED_SOURCE_ID
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import okio.buffer
import okio.gzip
import okio.sink
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import tachiyomi.data.DatabaseHandler
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** A whole backup file with a merged title in it, restored into the database of the app, with the new merges on and off. */
@OptIn(ExperimentalSerializationApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = WholeApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
class MergeFileRestoreTest {

    /** The parts and the merged title lie more than a hundred entries apart, which is how much is read at once. */
    private val entries = listOf(part(1001L, "/a", read = true)) +
        (1..230).map { BackupManga(source = 7L, url = "/plain/$it", title = "Plain $it", chapters = listOf(BackupChapter(url = "/1", name = "Ch 1"))) } +
        part(2002L, "/b", read = false) + parent()

    private fun part(source: Long, url: String, read: Boolean) = BackupManga(
        source = source, url = url, title = "Part $url", favorite = false,
        chapters = listOf(BackupChapter(url = "/1", name = "Ch 1", read = read, lastPageRead = if (read) 0 else 4)),
    )

    private fun parent() = BackupManga(
        source = MERGED_SOURCE_ID, url = "/a", title = "Merged", favorite = true,
        mergedMangaReferences = listOf(
            reference(MERGED_SOURCE_ID, "/a", -1), reference(1001L, "/a", 0).copy(isInfoManga = true), reference(2002L, "/b", 1),
        ),
    )

    private fun reference(source: Long, url: String, priority: Int) = BackupMergedMangaReference(
        isInfoManga = false, getChapterUpdates = true, chapterSortMode = 0, chapterPriority = priority, downloadChapters = true,
        mergeUrl = "/a", mangaUrl = url, mangaSourceId = source,
    )

    private suspend fun restore(on: Boolean): List<Any> {
        val app = RuntimeEnvironment.getApplication()
        val file = File(app.cacheDir, "tsuzuki_merged.proto.gz")
        file.sink().gzip().buffer().use { it.write(ProtoBuf.encodeToByteArray(Backup.serializer(), Backup(backupManga = entries))) }
        return BackupRestorer(app, notifier = null, isSync = false, mergeStoreOn = on).restore(Uri.fromFile(file), RestoreOptions())
    }

    private suspend fun library() = Injekt.get<DatabaseHandler>().awaitList { mangasQueries.getFavorites() }.map { it.source to it.url }

    @Test
    fun `with the new merges on a file brings back every title and the merged one once`() = runBlocking {
        assertEquals(emptyList<Any>(), restore(on = true))
        val handler = Injekt.get<DatabaseHandler>()
        val library = library()
        assertEquals(231, library.size)
        assertEquals(listOf(1001L to "/a"), library.filter { it.first != 7L })
        val owner = handler.awaitList { merge_storeQueries.convertedOwnerIds() }.single()
        val chapters = handler.awaitList { merge_storeQueries.chapterRows(owner) }
        val origins = handler.awaitList { merge_storeQueries.originsOf(owner) }.associate { it._id to it.source }
        assertEquals(setOf(Triple(1001L, true, 0L), Triple(2002L, false, 4L)), chapters.map { Triple(origins[it.origin_id], it.read, it.last_page_read) }.toSet())
    }

    @Test
    fun `with the new merges off the same file is restored as before`() = runBlocking {
        assertEquals(emptyList<Any>(), restore(on = false))
        assertEquals(231, library().size)
        assertEquals(listOf(MERGED_SOURCE_ID to "/a"), library().filter { it.first != 7L })
        assertEquals(0, Injekt.get<DatabaseHandler>().awaitList { merge_storeQueries.convertedOwnerIds() }.size)
    }
}
