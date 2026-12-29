package dev.errnolink.tsuzuki.data.backup

import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.manga.interactor.GetCustomMangaInfo
import tachiyomi.domain.manga.model.Manga
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.InjektModule
import uy.kohesive.injekt.api.InjektRegistrar
import uy.kohesive.injekt.api.addSingleton

class RestoredMangaMergeTest {

    companion object {
        private val injektRegistered = run {
            Injekt.importModule(object : InjektModule {
                override fun InjektRegistrar.registerInjectables() {
                    addSingleton(mockk<GetCustomMangaInfo> { every { this@mockk.get(any()) } returns null })
                }
            })
            true
        }
    }

    private fun manga(
        version: Long,
        dateAdded: Long,
        favorite: Boolean = false,
        modifiedAt: Long = 0,
        notes: String = "",
        viewerFlags: Long = 0,
        chapterFlags: Long = 0,
        title: String = "T",
        memo: kotlinx.serialization.json.JsonObject = kotlinx.serialization.json.JsonObject(emptyMap()),
    ) =
        Manga.create().copy(
            id = 3,
            url = "/manga/3",
            source = 24,
            ogTitle = title,
            version = version,
            dateAdded = dateAdded,
            favorite = favorite,
            lastModifiedAt = modifiedAt,
            notes = notes,
            viewerFlags = viewerFlags,
            chapterFlags = chapterFlags,
            memo = memo,
        )

    @Test
    fun `a losing restore entry keeps the earliest date added`() {
        val local = manga(version = 5, dateAdded = 1_700_000_000_000, favorite = true)
        val older = manga(version = 4, dateAdded = 1_600_000_000_000)

        val result = RestoredMangaMerge.merge(older, local, isSync = false)

        assertFalse(result.backupWins)
        assertEquals(1_600_000_000_000, result.manga.dateAdded)
        assertTrue(result.manga.favorite)
        assertEquals(5, result.manga.version)
    }

    @Test
    fun `a zero date added never erases the stored one`() {
        val local = manga(version = 5, dateAdded = 1_700_000_000_000)
        val older = manga(version = 4, dateAdded = 0)

        assertEquals(1_700_000_000_000, RestoredMangaMerge.merge(older, local, isSync = false).manga.dateAdded)
    }

    @Test
    fun `a winning backup entry keeps the earliest date added`() {
        val local = manga(version = 4, dateAdded = 1_700_000_000_000)
        val newer = manga(version = 5, dateAdded = 1_600_000_000_000)

        val result = RestoredMangaMerge.merge(newer, local, isSync = false)

        assertTrue(result.backupWins)
        assertEquals(1_600_000_000_000, result.manga.dateAdded)
    }

    @Test
    fun `a winning entry fills in a zero stored date added from the backup`() {
        val local = manga(version = 4, dateAdded = 0)
        val newer = manga(version = 5, dateAdded = 1_600_000_000_000)

        val result = RestoredMangaMerge.merge(newer, local, isSync = false)

        assertTrue(result.backupWins)
        assertEquals(1_600_000_000_000, result.manga.dateAdded)
    }

    @Test
    fun `a file restore never unfavourites a library entry`() {
        val local = manga(version = 4, dateAdded = 1_700_000_000_000, favorite = true)
        val newerBackup = manga(version = 5, dateAdded = 1_600_000_000_000, favorite = false)

        val result = RestoredMangaMerge.merge(newerBackup, local, isSync = false)

        assertTrue(result.backupWins)
        assertTrue(result.manga.favorite)
    }

    @Test
    fun `a sync reply keeps the stored date added outright`() {
        val local = manga(version = 5, dateAdded = 1_700_000_000_000)
        val newerHub = manga(version = 6, dateAdded = 1_600_000_000_000)

        val result = RestoredMangaMerge.merge(newerHub, local, isSync = true)

        assertTrue(result.backupWins)
        assertEquals(1_700_000_000_000, result.manga.dateAdded)
    }

    @Test
    fun `a sync reply takes the payload favourite outright`() {
        val local = manga(version = 5, dateAdded = 1_700_000_000_000, favorite = true)
        val hubUnfavourited = manga(version = 5, dateAdded = 1_700_000_000_000, favorite = false, modifiedAt = 10)

        val result = RestoredMangaMerge.merge(hubUnfavourited, local, isSync = true)

        assertTrue(result.backupWins)
        assertFalse(result.manga.favorite)
        assertEquals(5, result.manga.version)
    }

    @Test
    fun `local newer keeps editable fields local during plain restore and can restore removal`() {
        val localMemo = kotlinx.serialization.json.buildJsonObject { put("k", kotlinx.serialization.json.JsonPrimitive("local")) }
        val olderMemo = kotlinx.serialization.json.buildJsonObject { put("k", kotlinx.serialization.json.JsonPrimitive("old")) }
        val local = manga(
            version = 6,
            dateAdded = 1_700_000_000_000,
            favorite = false,
            notes = "my note",
            viewerFlags = 5L,
            chapterFlags = 9L,
            title = "Local Title",
            memo = localMemo,
        )
        val older = manga(
            version = 4,
            dateAdded = 1_600_000_000_000,
            favorite = true,
            notes = "old note",
            viewerFlags = 1L,
            chapterFlags = 2L,
            title = "Old Title",
            memo = olderMemo,
        )

        val result = RestoredMangaMerge.merge(older, local, isSync = false)

        assertFalse(result.backupWins)
        assertEquals("my note", result.manga.notes)
        assertEquals(5L, result.manga.viewerFlags)
        assertEquals(9L, result.manga.chapterFlags)
        assertEquals("Local Title", result.manga.ogTitle)
        assertEquals(localMemo, result.manga.memo)
        assertTrue(result.manga.favorite)
        assertEquals(6L, result.manga.version)
    }

    @Test
    fun `local newer keeps editable fields and local removal during sync`() {
        val localMemo = kotlinx.serialization.json.buildJsonObject { put("k", kotlinx.serialization.json.JsonPrimitive("local")) }
        val olderMemo = kotlinx.serialization.json.buildJsonObject { put("k", kotlinx.serialization.json.JsonPrimitive("old")) }
        val local = manga(
            version = 6,
            dateAdded = 1_700_000_000_000,
            favorite = false,
            notes = "my note",
            viewerFlags = 5L,
            chapterFlags = 9L,
            title = "Local Title",
            memo = localMemo,
        )
        val older = manga(
            version = 4,
            dateAdded = 1_600_000_000_000,
            favorite = true,
            notes = "old note",
            viewerFlags = 1L,
            chapterFlags = 2L,
            title = "Old Title",
            memo = olderMemo,
        )

        val result = RestoredMangaMerge.merge(older, local, isSync = true)

        assertFalse(result.backupWins)
        assertEquals("my note", result.manga.notes)
        assertEquals(5L, result.manga.viewerFlags)
        assertEquals(9L, result.manga.chapterFlags)
        assertEquals("Local Title", result.manga.ogTitle)
        assertEquals(localMemo, result.manga.memo)
        assertFalse(result.manga.favorite)
    }

    @Test
    fun `backup newer applies editable fields while keeping library membership on plain restore`() {
        val localMemo = kotlinx.serialization.json.buildJsonObject { put("k", kotlinx.serialization.json.JsonPrimitive("local")) }
        val newerMemo = kotlinx.serialization.json.buildJsonObject { put("k", kotlinx.serialization.json.JsonPrimitive("new")) }
        val local = manga(version = 4, dateAdded = 1_700_000_000_000, favorite = true, notes = "old", viewerFlags = 1L, chapterFlags = 2L, title = "Old", memo = localMemo)
        val newer = manga(version = 6, dateAdded = 1_600_000_000_000, favorite = false, notes = "new", viewerFlags = 7L, chapterFlags = 11L, title = "New", memo = newerMemo)

        val plain = RestoredMangaMerge.merge(newer, local, isSync = false)
        assertTrue(plain.backupWins)
        assertEquals("new", plain.manga.notes)
        assertEquals(7L, plain.manga.viewerFlags)
        assertEquals(11L, plain.manga.chapterFlags)
        assertEquals("New", plain.manga.ogTitle)
        assertEquals(newerMemo, plain.manga.memo)
        assertTrue(plain.manga.favorite)

        val sync = RestoredMangaMerge.merge(newer, local, isSync = true)
        assertTrue(sync.backupWins)
        assertEquals("new", sync.manga.notes)
        assertFalse(sync.manga.favorite)
    }

    @Test
    fun `equal versions break ties by lastModifiedAt and then by sync mode`() {
        val localOlder = manga(version = 5, dateAdded = 1_700_000_000_000, modifiedAt = 100, notes = "local")
        val incomingNewer = manga(version = 5, dateAdded = 1_700_000_000_000, modifiedAt = 200, notes = "incoming")
        assertTrue(RestoredMangaMerge.merge(incomingNewer, localOlder, isSync = false).backupWins)
        assertEquals("incoming", RestoredMangaMerge.merge(incomingNewer, localOlder, isSync = false).manga.notes)

        val localNewer = manga(version = 5, dateAdded = 1_700_000_000_000, modifiedAt = 300, notes = "local")
        val incomingOlder = manga(version = 5, dateAdded = 1_700_000_000_000, modifiedAt = 200, notes = "incoming")
        assertFalse(RestoredMangaMerge.merge(incomingOlder, localNewer, isSync = false).backupWins)
        assertEquals("local", RestoredMangaMerge.merge(incomingOlder, localNewer, isSync = false).manga.notes)

        val tiedLocal = manga(version = 5, dateAdded = 1_700_000_000_000, modifiedAt = 200, notes = "local", favorite = false)
        val tiedIncoming = manga(version = 5, dateAdded = 1_700_000_000_000, modifiedAt = 200, notes = "incoming", favorite = true)
        val plainTie = RestoredMangaMerge.merge(tiedIncoming, tiedLocal, isSync = false)
        assertFalse(plainTie.backupWins)
        assertEquals("local", plainTie.manga.notes)
        assertTrue(plainTie.manga.favorite)

        val syncTie = RestoredMangaMerge.merge(tiedIncoming, tiedLocal, isSync = true)
        assertTrue(syncTie.backupWins)
        assertEquals("incoming", syncTie.manga.notes)
        assertTrue(syncTie.manga.favorite)
    }
}
