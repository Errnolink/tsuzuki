package dev.errnolink.tsuzuki.data.backup

import android.net.Uri
import eu.kanade.tachiyomi.data.backup.restore.BackupRestorer
import eu.kanade.tachiyomi.data.backup.restore.RestoreOptions
import kotlinx.coroutines.runBlocking
import okio.Buffer
import okio.buffer
import okio.gzip
import okio.sink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.history.interactor.GetHistory
import tachiyomi.domain.manga.interactor.GetMangaByUrlAndSourceId
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File

/**
 * A backup file from before Tsuzuki, restored into the database on the oldest and the newest Android. Its bytes are
 * written here by hand, number by number, so that a change of the app's own backup classes can not change them too.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29, 35], application = WholeApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
class OldBackupRestoreTest {

    @Test
    fun `an old backup is restored with its chapters, place, history and category`() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val file = File(app.cacheDir, "tachiyomi_2021-06-01.proto.gz")
        file.sink().gzip().buffer().use { it.write(oldBackup().readByteArray()) }

        val errors = BackupRestorer(app, notifier = null, isSync = false).restore(Uri.fromFile(file), RestoreOptions())
        assertEquals(emptyList<Any>(), errors)

        val manga = Injekt.get<GetMangaByUrlAndSourceId>().await(URL, SOURCE)!!
        assertEquals("An Old Title", manga.title)
        assertEquals("Somebody", manga.author)
        assertTrue(manga.favorite)
        assertEquals(1_600_000_000_000L, manga.dateAdded)

        val chapters = Injekt.get<GetChaptersByMangaId>().await(manga.id).sortedBy { it.url }
        assertEquals(listOf("/chapter/1", "/chapter/2"), chapters.map { it.url })
        assertEquals(listOf(true, false), chapters.map { it.read })
        assertEquals(listOf(false, true), chapters.map { it.bookmark })
        assertEquals(7L, chapters.last().lastPageRead)

        val history = Injekt.get<GetHistory>().await(manga.id).single { it.readAt != null }
        assertEquals(chapters.first().id, history.chapterId)
        assertEquals(1_600_000_500_000L, history.readAt!!.time)
        assertEquals(listOf("Old shelf"), Injekt.get<GetCategories>().await(manga.id).map { it.name })
        assertEquals(0L, manga.version)
    }

    @Test
    fun `Mihon and Komikku wire records keep flags notes progress and shelves on a repeated import`() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val file = File(app.cacheDir, "donor.tachibk")
        val bytes = message {
            for (donor in listOf("mihon", "komikku")) {
                part(1) {
                    number(1, SOURCE)
                    text(2, "/$donor")
                    text(3, donor)
                    number(13, 1_700_000_000_000)
                    part(16) {
                        text(1, "/$donor/c")
                        text(2, "One")
                        number(5, 1)
                        number(6, 9)
                        float(9, 1f)
                    }
                    number(17, 1)
                    number(100, 1)
                    number(101, 9)
                    number(103, 4)
                    part(104) { text(1, "/$donor/c"); number(2, 1_700_000_004_000); number(3, 40) }
                    text(110, "my $donor notes")
                    number(111, 1)
                    if (donor == "komikku") {
                        number(106, 1_700_000_004)
                        number(109, 4)
                        text(800, "My Komikku title")
                    } else {
                        text(114, "Alternate title")
                    }
                }
            }
            part(2) { text(1, "Shelf"); number(2, 1) }
            part(101) { text(1, "Site"); number(2, SOURCE) }
        }
        file.sink().gzip().buffer().use { it.write(bytes.readByteArray()) }
        repeat(2) {
            val errors = BackupRestorer(app, null, false).restore(Uri.fromFile(file), RestoreOptions())
            assertEquals(emptyList<Any>(), errors)
        }
        for (donor in listOf("mihon", "komikku")) {
            val manga = Injekt.get<GetMangaByUrlAndSourceId>().await("/$donor", SOURCE)!!
            assertEquals("my $donor notes", manga.notes)
            assertEquals(9L, manga.chapterFlags)
            assertEquals(4L, manga.viewerFlags)
            assertEquals(if (donor == "komikku") 4L else 0L, manga.version)
            assertEquals(listOf("Shelf"), Injekt.get<GetCategories>().await(manga.id).map { it.name })
            val chapter = Injekt.get<GetChaptersByMangaId>().await(manga.id).single()
            assertEquals(9L, chapter.lastPageRead)
            assertTrue(chapter.bookmark)
            assertEquals(1_700_000_004_000L, Injekt.get<GetHistory>().await(manga.id).single().readAt!!.time)
        }
    }

    private fun oldBackup() = message {
        part(1) {
            number(1, SOURCE)
            text(2, URL)
            text(3, "An Old Title")
            text(5, "Somebody")
            number(8, 1)
            number(13, 1_600_000_000_000L)
            part(16) { text(1, "/chapter/1"); text(2, "Chapter 1"); number(4, 1); float(9, 1f); number(10, 1) }
            part(16) { text(1, "/chapter/2"); text(2, "Chapter 2"); number(5, 1); number(6, 7); float(9, 2f) }
            number(17, 0)
            number(100, 1)
            part(104) { text(1, "/chapter/1"); number(2, 1_600_000_500_000L) }
        }
        part(2) { text(1, "Old shelf"); number(2, 0) }
        part(101) { text(1, "Gone Source"); number(2, SOURCE) }
    }

    private fun message(write: Buffer.() -> Unit) = Buffer().apply(write)
    private fun Buffer.varint(value: Long) {
        var rest = value
        while (rest and 0x7fL.inv() != 0L) {
            writeByte((rest.toInt() and 0x7f) or 0x80)
            rest = rest ushr 7
        }
        writeByte(rest.toInt())
    }
    private fun Buffer.key(field: Int, type: Int) = varint((field.toLong() shl 3) or type.toLong())
    private fun Buffer.number(field: Int, value: Long) { key(field, 0); varint(value) }
    private fun Buffer.float(field: Int, value: Float) { key(field, 5); writeIntLe(value.toRawBits()) }
    private fun Buffer.text(field: Int, value: String) = part(field) { writeUtf8(value) }
    private fun Buffer.part(field: Int, write: Buffer.() -> Unit) {
        val part = message(write)
        key(field, 2)
        varint(part.size)
        writeAll(part)
    }

    private companion object {
        const val SOURCE = 4_242_424_242L
        const val URL = "/manga/old"
    }
}
