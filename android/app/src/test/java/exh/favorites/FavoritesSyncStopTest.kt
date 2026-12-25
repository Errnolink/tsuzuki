package exh.favorites

import android.content.Context
import android.os.Looper
import dev.errnolink.tsuzuki.ehentai.EhSourceTest
import dev.errnolink.tsuzuki.extension.builtInEhSource
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.tachiyomi.data.download.TestPreference
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.awaitSuccess
import exh.eh.EHentaiUpdateHelper
import exh.eh.EHentaiUpdateWorker
import exh.source.EXH_SOURCE_ID
import exh.source.ExhPreferences
import io.mockk.coEvery
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.Runs
import io.mockk.unmockkAll
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import mihon.domain.source.interactor.UpdateMangaFromRemote
import mihon.domain.source.models.RemoteMangaUpdate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.robolectric.Shadows.shadowOf
import tachiyomi.domain.category.interactor.CreateCategoryWithName
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.SetMangaCategories
import tachiyomi.domain.category.interactor.UpdateCategory
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.chapter.interactor.GetChapter
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.manga.interactor.DeleteFavoriteEntries
import tachiyomi.domain.manga.interactor.GetCustomMangaInfo
import tachiyomi.domain.manga.interactor.GetFavoriteEntries
import tachiyomi.domain.manga.interactor.GetFavorites
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.InsertFavoriteEntries
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.FavoriteEntry
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.api.get
import java.util.concurrent.CopyOnWriteArrayList

/** A whole lenient sync against the fake site, stopped at every place the site can stop it. */
class FavoritesSyncStopTest : EhSourceTest() {
    /** Everything the sync did to the library and to its note of the last sync. */
    private val changes = CopyOnWriteArrayList<String>()
    private lateinit var helper: FavoritesSyncHelper

    @Before
    fun setUp() {
        every { Injekt.get<ExhPreferences>().exhLenientSync() } returns TestPreference(true)
        mockkStatic("dev.errnolink.tsuzuki.extension.EhSourceRegistrationKt")
        val sources = mockk<SourceManager>(relaxed = true)
        every { sources.builtInEhSource(any(), true) } returns source
        val category = { id: Long -> Category(id = id, name = "Old $id", order = id, flags = 0, hidden = false) }
        val updateFavorite = mockk<UpdateManga> {
            coEvery { awaitUpdateFavorite(any(), any()) } answers { changes += "favorite ${args[0]} ${args[1]}"; true }
        }
        val fromRemote = mockk<UpdateMangaFromRemote> {
            coEvery {
                this@mockk.invoke(
                    manga = any(),
                    fetchDetails = any(),
                    fetchChapters = any(),
                    manualFetch = any(),
                    fetchWindow = any(),
                    throttleFunc = any(),
                )
            } coAnswers {
                val asked = firstArg<Manga>()
                runCatching {
                    source.client.newCall(GET(source.baseUrl + asked.url)).awaitSuccess().close()
                    RemoteMangaUpdate(manga = asked, newChapters = emptyList())
                }
            }
        }
        Injekt.addSingleton(sources)
        Injekt.addSingleton(updateFavorite)
        Injekt.addSingleton(fromRemote)
        Injekt.addSingleton(mockk<GetLibraryManga> { coEvery { await() } returns emptyList() })
        Injekt.addSingleton(
            mockk<GetCategories> { coEvery { await() } returns listOf(category(0), category(7), category(8)) },
        )
        Injekt.addSingleton(mockk<GetManga> { coEvery { await(any(), EXH_SOURCE_ID) } answers { manga(firstArg()) }; coEvery { await(any(), neq(EXH_SOURCE_ID)) } returns null })
        Injekt.addSingleton(mockk<SetMangaCategories> { coEvery { await(any(), any()) } answers { changes += "category ${args[0]} ${args[1]}" } })
        Injekt.addSingleton(mockk<CreateCategoryWithName>())
        Injekt.addSingleton(
            mockk<UpdateCategory> { coEvery { await(any()) } answers { changes += "rename"; UpdateCategory.Result.Success } },
        )
        Injekt.addSingleton(mockk<GetChaptersByMangaId> { coEvery { await(any(), any()) } returns emptyList() })
        Injekt.addSingleton(mockk<EHentaiUpdateHelper>())
        Injekt.addSingleton(mockk<NetworkToLocalManga> { coEvery { this@mockk.invoke(any<Manga>()) } answers { manga(firstArg<Manga>().url) } })
        Injekt.addSingleton(mockk<GetChapter>())
        Injekt.addSingleton(mockk<GetCustomMangaInfo> { every { this@mockk.get(any()) } returns null })
        Injekt.addSingleton(mockk<GetFavorites>())
        Injekt.addSingleton(mockk<DeleteFavoriteEntries>())
        Injekt.addSingleton(mockk<GetFavoriteEntries>())
        Injekt.addSingleton(mockk<InsertFavoriteEntries>())
        mockkObject(EHentaiUpdateWorker.Companion)
        every { EHentaiUpdateWorker.cancelBackground(any()) } just Runs
        every { EHentaiUpdateWorker.scheduleBackground(any(), any(), any()) } just Runs
        mockkConstructor(LocalFavoritesStorage::class)
        coEvery { anyConstructed<LocalFavoritesStorage>().getChangedRemoteEntries(any()) } returns
            ChangeSet(added = entries(100, 3), removed = entries(200, 2))
        coEvery { anyConstructed<LocalFavoritesStorage>().getChangedDbEntries() } returns
            ChangeSet(added = entries(300, 3), removed = entries(400, 1))
        coEvery { anyConstructed<LocalFavoritesStorage>().snapshotEntries() } answers { changes += "snapshot" }
        helper = FavoritesSyncHelper(mockk<Context>(relaxed = true))
    }

    @After
    fun tearDown() = unmockkAll()

    // favorites, three galleries read, one removal, three additions
    @Test
    fun `without a stop everything is done, and the library comes last`() {
        val seen = sync(stopAt = null)
        assertEquals("${helper.status.value}", 8, seen.size)
        assertEquals(listOf("GET", "GET", "GET", "GET", "POST", "POST", "POST", "POST"), seen)
        assertEquals(3, changes.count { it.startsWith("favorite") && it.endsWith("true") })
        assertEquals(2, changes.count { it.startsWith("favorite") && it.endsWith("false") })
        assertEquals("snapshot", changes.last())
    }

    @Test
    fun `a ban anywhere ends the sync and leaves the library as it was`() = everywhere(FakeEhSite.BANNED, "Banned")

    @Test
    fun `the image limit anywhere ends the sync and leaves the library as it was`() =
        everywhere("You have exceeded your image viewing limits. You can reset them on your home page.", "ImageLimit")

    @Test
    fun `the reader can stop it anywhere at the site, and the library stays as it was`() {
        for (stop in 1..8) {
            tearDownSource()
            unmockkAll()
            setUpSource()
            setUp()
            site.seen.clear()
            changes.clear()
            val seen = sync(stopAt = stop, atStop = helper::stop)
            assertEquals("stopped at request $stop", stop, seen.size)
            assertEquals("stopped at request $stop", emptyList<String>(), changes)
            assertEquals("stopped at request $stop", FavoritesSyncStatus.Idle, helper.status.value)
        }
    }

    @Test
    fun `once the library is written it goes on to the end, also when its page goes away`() {
        val job = Job()
        coEvery { Injekt.get<UpdateCategory>().await(any()) } answers {
            changes += "rename"
            helper.stop()
            job.cancel()
            UpdateCategory.Result.Success
        }
        sync(stopAt = null, job = job)
        assertEquals(5, changes.count { it.startsWith("favorite") })
        assertEquals("snapshot", changes.last())
        assertEquals(FavoritesSyncStatus.Idle, helper.status.value)
    }

    private fun everywhere(page: String, status: String) {
        for (stop in 1..8) {
            tearDownSource()
            unmockkAll()
            setUpSource()
            setUp()
            site.seen.clear()
            changes.clear()
            val seen = sync(stop, page)
            assertEquals("stopped at request $stop", stop, seen.size)
            assertEquals("stopped at request $stop", emptyList<String>(), changes)
            assertEquals("stopped at request $stop", status, helper.status.value.toString())
        }
    }

    /** The methods of the requests the site saw. */
    private fun sync(stopAt: Int?, page: String = "", job: Job = Job(), atStop: (() -> Unit)? = null): List<String> {
        site.answer = { n ->
            if (n == stopAt) atStop?.invoke()
            when {
                atStop != null -> page(if (request.method == "POST") FakeEhSite.DONE else FAVORITES)
                n == stopAt -> page(page)
                request.method == "POST" -> page(FakeEhSite.DONE)
                else -> page(FAVORITES)
            }
        }
        helper.runSync(CoroutineScope(job))
        // The sync ends with a toast, which needs this very thread
        val end = System.nanoTime() + 60_000_000_000
        while (job.children.any { !it.isCompleted }) {
            check(System.nanoTime() < end) { "The sync never ended: ${helper.status.value}" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        assertTrue("answers left open", site.open.get() == 0)
        return site.seen.map { it.request.method }
    }

    private fun entries(from: Int, count: Int) =
        List(count) { FavoriteEntry(title = "Gallery $it", gid = "${from + it}", token = "t", category = 1) }

    private fun manga(url: String) = Manga.create().copy(
        id = Regex("/g/(\\d+)/").find(url)!!.groupValues[1].toLong(),
        url = url,
        source = EXH_SOURCE_ID,
        favorite = true,
    )

    private companion object {
        const val FAVORITES = "<div class=\"fp\"><div>0</div><div></div><div>New one</div></div>" +
            "<div class=\"fp\"><div>0</div><div></div><div>New two</div></div>"
    }
}
