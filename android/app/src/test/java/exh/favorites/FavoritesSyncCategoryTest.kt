package exh.favorites

import android.content.Context
import dev.errnolink.tsuzuki.ehentai.EhStop
import dev.errnolink.tsuzuki.ehentai.EhTraffic
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.data.download.TestPreference
import eu.kanade.tachiyomi.source.online.all.EHentai
import exh.GalleryAddEvent
import exh.GalleryAdder
import exh.eh.ChapterChain
import exh.eh.EHentaiUpdateHelper
import exh.source.EXH_SOURCE_ID
import exh.source.ExhPreferences
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.spyk
import io.mockk.unmockkAll
import kotlinx.coroutines.runBlocking
import mihon.domain.source.interactor.UpdateMangaFromRemote
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.SetMangaCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.chapter.interactor.GetChapter
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.interactor.GetCustomMangaInfo
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.FavoriteEntry
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.InjektScope
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.registry.default.DefaultRegistrar

class FavoritesSyncCategoryTest {
    private val previous = Injekt
    private val lenient = TestPreference(false)
    private val getCategories = mockk<GetCategories>()
    private val setMangaCategories = mockk<SetMangaCategories>(relaxed = true)
    private val getChapters = mockk<GetChaptersByMangaId>()
    private val updateHelper = mockk<EHentaiUpdateHelper>()
    private val added = gallery(20, "/g/2000/new/")
    private val chapters = listOf(Chapter.create().copy(id = 1, mangaId = 20, url = "/g/1000/old/"))

    @BeforeEach
    fun setUp() {
        Injekt = InjektScope(DefaultRegistrar())
        Injekt.addSingleton(getCategories)
        Injekt.addSingleton(setMangaCategories)
        Injekt.addSingleton(getChapters)
        Injekt.addSingleton(updateHelper)
        Injekt.addSingleton(spyk(ExhPreferences(InMemoryPreferenceStore())) { every { exhLenientSync() } returns lenient })
        Injekt.addSingleton(mockk<UpdateManga>(relaxed = true))
        Injekt.addSingleton(mockk<UpdateMangaFromRemote>())
        Injekt.addSingleton(mockk<NetworkToLocalManga>())
        Injekt.addSingleton(mockk<GetChapter>())
        Injekt.addSingleton(mockk<GetCustomMangaInfo> { every { this@mockk.get(any()) } returns null })
        Injekt.addSingleton(mockk<SourceManager>())
        Injekt.addSingleton(mockk<SourcePreferences>())
        coEvery { getCategories.await() } returns listOf(category(0), category(7), category(8))
        mockkConstructor(GalleryAdder::class)
        coEvery { anyConstructed<GalleryAdder>().addGallery(any(), any(), any(), any(), any(), any()) } returns
            mockk<GalleryAddEvent.Success> { every { manga } returns added }
    }

    @AfterEach
    fun tearDown() {
        Injekt = previous
        unmockkAll()
    }

    @Test
    fun `a new version gives its category to the gallery already in the library`() {
        val root = gallery(5, "/g/1000/old/")
        coEvery { getChapters.await(20, any()) } returns chapters
        coEvery { updateHelper.findAcceptedRootAndDiscardOthers(EXH_SOURCE_ID, chapters) } returns
            Triple(ChapterChain(root, chapters, emptyList()), emptyList(), emptyList())

        sync()

        coVerify(exactly = 1) { setMangaCategories.await(5, listOf(8)) }
        coVerify(exactly = 0) { setMangaCategories.await(20, any()) }
    }

    @Test
    fun `a gallery without chapters keeps its own category`() {
        coEvery { getChapters.await(20, any()) } returns emptyList()
        sync()
        coVerify(exactly = 1) { setMangaCategories.await(20, listOf(8)) }
    }

    @Test
    fun `a ban while galleries are read ends a lenient sync`() {
        lenient.set(true)
        coEvery { anyConstructed<GalleryAdder>().addGallery(any(), any(), any(), any(), any(), any()) } answers {
            EhTraffic.shared.pause(EhStop.BANNED, 60_000)
            GalleryAddEvent.Fail.Error("", "banned")
        }
        try {
            assertThrows<FavoritesSyncHelper.IgnoredException> { sync(count = 5) }
        } finally {
            EhTraffic.shared.resume(EhStop.BANNED)
        }
        coVerify(exactly = 1) { anyConstructed<GalleryAdder>().addGallery(any(), any(), any(), any(), any(), any()) }
        assertEquals(FavoritesSyncStatus.SyncError.Banned, helper.status.value)
    }

    private lateinit var helper: FavoritesSyncHelper

    private fun sync(count: Int = 1) = runBlocking {
        helper = FavoritesSyncHelper(mockk<Context>(relaxed = true))
        FavoritesSyncHelper::class.java.getDeclaredField("exh").apply { isAccessible = true }
            .set(helper, mockk<EHentai> { every { baseUrl } returns "https://exhentai.org" })
        val added = List(count) { FavoriteEntry(title = "New", gid = "${2000 + it}", token = "new", category = 1) }
        helper.applyChangeSetToLocal(emptyList(), helper.readGalleries(mutableListOf(), added))
    }

    private fun gallery(id: Long, url: String) = Manga.create().copy(id = id, source = EXH_SOURCE_ID, url = url)

    private fun category(id: Long) = Category(id = id, name = "$id", order = id, flags = 0, hidden = false)
}
