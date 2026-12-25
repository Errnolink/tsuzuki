package dev.errnolink.tsuzuki.mangadex.covers

import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.online.all.MangaDex
import exh.md.MangaDexPreferences
import exh.md.MangaDexTestPreferences
import exh.md.handlers.MangaDexArtwork
import exh.md.handlers.MangaDexDynamicCovers
import exh.source.MERGED_SOURCE_ID
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.manga.interactor.GetCustomMangaInfo
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.manga.model.MergedMangaReference
import tachiyomi.domain.manga.repository.MangaMergeRepository
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.addSingleton
import java.io.IOException

class MangaDexDynamicCoversTest {
    init {
        // Titles ask for it once per process, so it holds nothing.
        Injekt.addSingleton(mockk<GetCustomMangaInfo> { every { this@mockk.get(any()) } returns null })
    }

    private val dexId = "f9c33607-9180-4ba6-b85c-e4b5faee7192"
    private val preferences = MangaDexPreferences(MangaDexTestPreferences()).apply { dynamicCovers().set(true) }
    private val mangas = mutableMapOf<Long, Manga>()
    private val lists = mutableMapOf<Long, List<Chapter>>()
    private val merged = mutableMapOf<Long, List<Long>>()
    private val byHand = mutableSetOf<Long>()
    private var covers = listOf(art("1"), art("2"), art("3"))
    private var savedAt: Long? = 0
    private var requests = 0
    private var answer: () -> List<MangaDexArtwork> = { covers }
    private var clock = 1_000L

    private fun art(volume: String, locale: String = "en") = MangaDexArtwork("$volume-$locale", dexId, "$volume-$locale.jpg", volume, locale, "")
    private fun url(volume: String, locale: String = "en") = art(volume, locale).url
    private fun title(id: Long, source: Long, favorite: Boolean = true, url: String = "/title/$id") =
        Manga.create().copy(id = id, source = source, url = url, favorite = favorite, ogThumbnailUrl = "first-$id").also { mangas[id] = it }

    /** Chapter 10 * v + 1 to 10 * v + 3 belong to volume v. */
    private fun chapter(manga: Long, number: Double, name: String = "Ch.$number", read: Boolean = false) =
        Chapter.create().copy(id = manga * 1000 + (number * 10).toLong(), mangaId = manga, chapterNumber = number, name = name, read = read, url = "/chapter/$manga-$number", sourceOrder = (1000 - number).toLong())

    private val chapterRepository = mockk<ChapterRepository> {
        coEvery { getChapterByMangaId(any(), any()) } answers { lists[firstArg()].orEmpty() }
    }
    private val mangaRepository = mockk<MangaRepository> {
        coEvery { getMangaById(any()) } answers { mangas.getValue(firstArg()) }
        coEvery { getFavorites() } answers { mangas.values.filter { it.favorite } }
        coEvery { update(any()) } answers { store(firstArg()); true }
        coEvery { updateAll(any()) } answers { firstArg<List<MangaUpdate>>().forEach(::store); true }
    }
    private val mergeRepository = mockk<MangaMergeRepository> {
        coEvery { getMergedManga() } answers { merged.keys.map(mangas::getValue) }
        coEvery { getMergedMangaById(any()) } answers { merged[firstArg()].orEmpty().map(mangas::getValue) }
        coEvery { getReferencesById(any()) } answers {
            merged[firstArg()].orEmpty().map { child -> mockk<MergedMangaReference> { every { mangaId } returns child } }
        }
    }
    private val dexSource = mockk<MangaDex> { every { lang } returns "en" }
    private val sources = mockk<SourceManager> {
        every { this@mockk.get(any()) } answers { if (firstArg<Long>() == Dex) dexSource else mockk<Source>() }
    }
    private val artwork = object : MangaDexDynamicCovers.Artwork {
        override fun chapters(id: String) = (1..3).flatMap { v -> (1..3).map { ChapterVolume(v * 10.0 + it, "$v") } }
        override fun chapter(id: String, chapterId: String) = chapterId.substringAfter('-').toDouble().let { number ->
            chapters(id).firstOrNull { it.number == number }?.let { it.volume to "en" }
        }
        override fun covers(id: String) = if (savedAt == null) emptyList() else covers
        override fun coversSavedAt(id: String) = savedAt
        override suspend fun fetchCovers(id: String, source: MangaDex) = answer.also { requests++ }().also { covers = it; savedAt = clock }
    }

    private fun store(update: MangaUpdate) {
        mangas[update.id] = mangas.getValue(update.id).copy(ogThumbnailUrl = update.thumbnailUrl, coverLastModified = update.coverLastModified!!)
    }

    private fun follower() = MangaDexDynamicCovers(
        chapterRepository, mangaRepository, mergeRepository, sources, preferences, artwork,
        setByHand = { it.id in byHand }, originalLanguage = { "ja" }, now = { clock }, refresh = { refreshed += it.id },
    )

    private val refreshed = mutableListOf<Long>()
    private var covering = follower()
    private fun cover(id: Long = 1) = mangas.getValue(id).ogThumbnailUrl

    /** Reads a chapter as the reader does: the page moves, then the chapter is done. */
    private fun read(manga: Long, number: Double) = runBlocking {
        val chapter = lists.getValue(manga).first { it.chapterNumber == number }
        covering.follow(mangas.getValue(manga), listOf(chapter.copy(lastPageRead = 3)))
        lists[manga] = lists.getValue(manga).map { if (it.id == chapter.id) it.copy(read = true) else it }
        covering.follow(mangas.getValue(manga), listOf(chapter.copy(read = true)))
    }

    private fun dexTitle(id: Long = 1, favorite: Boolean = true) {
        title(id, Dex, favorite, "/manga/$dexId")
        lists[id] = (1..3).flatMap { v -> (1..3).map { chapter(id, v * 10.0 + it) } } + chapter(id, 15.0) + chapter(id, 45.0)
    }

    @Test
    fun `it is off by default and then does nothing`() {
        assertFalse(MangaDexPreferences(MangaDexTestPreferences()).dynamicCovers().get())
        dexTitle()
        preferences.dynamicCovers().set(false)
        read(1, 11.0)
        assertEquals("first-1", cover())
    }

    @Test
    fun `the cover follows the volume, also through chapters without one, and asks for nothing`() {
        dexTitle()
        read(1, 11.0)
        assertEquals(url("1"), cover())
        read(1, 15.0)
        assertEquals(url("1"), cover())
        read(1, 21.0)
        assertEquals(url("2"), cover())
        read(1, 45.0)
        assertEquals(url("3"), cover())
        assertEquals(0, requests)
        assertEquals(url("3"), preferences.dynamicCoverUrl(dexId).get())
    }

    @Test
    fun `an unnumbered chapter stands where the list has it`() {
        dexTitle()
        val extra = chapter(1, -1.0).copy(id = 5, url = "/chapter/1-99", sourceOrder = 1000 - 22, name = "Omake")
        lists[1] = lists.getValue(1) + extra
        runBlocking { covering.follow(mangas.getValue(1), listOf(extra.copy(read = true))) }
        assertEquals(url("2"), cover())
    }

    @Test
    fun `a volume without a cover keeps the last fitting one and asks once a day`() {
        dexTitle()
        covers = listOf(art("1"), art("2"))
        clock = Day * 3
        read(1, 21.0)
        read(1, 31.0)
        read(1, 32.0)
        assertEquals(url("2"), cover())
        assertEquals(1, requests)
        clock += Day
        answer = { covers + art("3") }
        read(1, 33.0)
        assertEquals(url("3"), cover())
        assertEquals(2, requests)
    }

    @Test
    fun `unknown covers are fetched once, and a failure leaves the cover and tries again later`() {
        dexTitle()
        savedAt = null
        val known = covers
        answer = { throw IOException("offline") }
        read(1, 11.0)
        assertEquals("first-1", cover())
        answer = { known }
        read(1, 12.0)
        assertEquals(url("1"), cover())
        read(1, 13.0)
        assertEquals(2, requests)
    }

    @Test
    fun `the reader's language, then the original, then any`() {
        dexTitle()
        covers = listOf(art("1", "fr"), art("1", "ja"), art("1", "en"), art("2", "fr"), art("2", "ja"), art("3", "fr"))
        read(1, 11.0)
        assertEquals(url("1", "en"), cover())
        read(1, 21.0)
        assertEquals(url("2", "ja"), cover())
        read(1, 31.0)
        assertEquals(url("3", "fr"), cover())
    }

    @Test
    fun `looking into an old chapter keeps the cover, going on from it moves it`() {
        dexTitle()
        listOf(11.0, 12.0, 13.0, 21.0, 31.0).forEach { read(1, it) }
        assertEquals(url("3"), cover())
        read(1, 11.0)
        assertEquals(url("3"), cover())
        read(1, 21.0)
        assertEquals(url("3"), cover())
        read(1, 12.0)
        read(1, 13.0)
        assertEquals(url("1"), cover())
    }

    @Test
    fun `a cover set by hand always wins`() {
        dexTitle()
        byHand += 1
        read(1, 11.0)
        assertEquals("first-1", cover())
        byHand.clear()
        mangas[1] = mockk { every { id } returns 1; every { source } returns Dex; every { favorite } returns true; every { url } returns "/manga/$dexId"; every { ogThumbnailUrl } returns "first-1"; every { thumbnailUrl } returns "https://site/typed-in.jpg" }
        read(1, 12.0)
        assertEquals("first-1", cover())
        dexTitle()
        preferences.manualCover(1).set(true)
        read(1, 21.0)
        assertEquals("first-1", cover())
        assertEquals("", preferences.dynamicCoverUrl(dexId).get())
    }

    @Test
    fun `a merged title follows its MangaDex part, whichever source is read`() {
        title(1, MERGED_SOURCE_ID)
        dexTitle(2, favorite = false)
        title(3, 7L, favorite = false)
        lists[3] = listOf(chapter(3, 11.0), chapter(3, 21.0), chapter(3, 24.0))
        merged[1] = listOf(3, 2)
        read(3, 24.0)
        assertEquals(url("2"), cover(1))
        assertEquals(url("2"), cover(2))
        assertEquals("first-3", cover(3))
        // What a refresh of the merged title is given, although its details come from the other source.
        assertEquals(url("2"), MangaDexDynamicCovers.followed(1, preferences))
        read(2, 31.0)
        assertEquals(url("3"), cover(1))
    }

    @Test
    fun `a title of another source alone is left alone`() {
        title(3, 7L)
        lists[3] = listOf(chapter(3, 11.0))
        read(3, 11.0)
        assertEquals("first-3", cover(3))
    }

    @Test
    fun `the first cover comes back, also for all titles at once`() = runBlocking {
        dexTitle()
        read(1, 11.0)
        read(1, 21.0)
        assertTrue(covering.restore(1))
        assertEquals("first-1", cover())
        assertEquals("", preferences.dynamicCoverUrl(dexId).get())
        assertNull(MangaDexDynamicCovers.followed(1, preferences))

        covering.followNow(1)
        assertEquals(url("2"), cover())
        covering = follower()
        covering.restoreAll()
        assertEquals("first-1", cover())
        assertTrue(preferences.titlesWithCoverTrail().get().isEmpty())
    }

    @Test
    fun `a cover from before this version can't be given back from memory`() = runBlocking {
        dexTitle()
        mangas[1] = mangas.getValue(1).copy(ogThumbnailUrl = url("2"))
        preferences.dynamicCoverUrl(dexId).set(url("2"))
        assertFalse(covering.restore(1))
    }

    @Test
    fun `the volume cover an older version left is never taken for the first cover`() = runBlocking {
        dexTitle()
        mangas[1] = mangas.getValue(1).copy(ogThumbnailUrl = url("1"))
        preferences.dynamicCoverUrl(dexId).set(url("1"))
        read(1, 21.0)
        assertEquals(url("2"), cover())
        assertFalse(covering.restore(1), "only the source knows the first cover")
    }

    @Test
    fun `switching it off also asks the source for titles that followed in an older version`() = runBlocking {
        dexTitle()
        mangas[1] = mangas.getValue(1).copy(ogThumbnailUrl = url("1"))
        preferences.dynamicCoverUrl(dexId).set(url("1"))
        covering.restoreAll()
        assertEquals(listOf(1L), refreshed)
        assertEquals("", preferences.dynamicCoverUrl(dexId).get())
    }

    private companion object {
        const val Dex = 42L
        const val Day = 24 * 60 * 60 * 1000L
    }
}
