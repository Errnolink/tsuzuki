package exh.favorites

import android.content.Context
import dev.errnolink.tsuzuki.extension.builtInEhSource
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.tachiyomi.source.online.all.EHentai
import eu.kanade.tachiyomi.data.download.TestPreference
import exh.eh.EHentaiUpdateHelper
import exh.source.ExhPreferences
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.spyk
import io.mockk.unmockkAll
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.domain.category.interactor.CreateCategoryWithName
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.SetMangaCategories
import tachiyomi.domain.category.interactor.UpdateCategory
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.FavoriteEntry
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.InjektScope
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.registry.default.DefaultRegistrar
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** The sync's writes to the E-Hentai account, with a fake site and virtual time. */
@OptIn(ExperimentalCoroutinesApi::class)
@Timeout(90)
class FavoritesWriteRetryTest {
    private val previous = Injekt
    private val lenient = TestPreference(false)
    private val loggedIn = TestPreference(false)
    private val exhPreferences = spyk(ExhPreferences(InMemoryPreferenceStore())) {
        every { exhLenientSync() } returns lenient
        every { enableExhentai() } returns loggedIn
    }
    private val sources = mockk<SourceManager>()
    private val library = mockk<GetLibraryManga>()
    private val errors = mutableListOf<FavoritesSyncStatus.SyncError.GallerySyncError>()
    private lateinit var site: FakeEhSite
    private lateinit var helper: FavoritesSyncHelper

    @BeforeEach
    fun setUp() {
        Injekt = InjektScope(DefaultRegistrar())
        Injekt.addSingleton(exhPreferences)
        Injekt.addSingleton(sources)
        Injekt.addSingleton(library)
        Injekt.addSingleton(mockk<GetCategories>())
        Injekt.addSingleton(mockk<GetManga>())
        Injekt.addSingleton(mockk<UpdateManga>())
        Injekt.addSingleton(mockk<SetMangaCategories>())
        Injekt.addSingleton(mockk<CreateCategoryWithName>())
        Injekt.addSingleton(mockk<UpdateCategory>())
        Injekt.addSingleton(mockk<GetChaptersByMangaId>())
        Injekt.addSingleton(mockk<EHentaiUpdateHelper>())
    }

    @AfterEach
    fun tearDown() {
        Injekt = previous
        unmockkAll()
    }

    @Test
    fun `a write that always fails stops after three attempts with growing waits`() = sync {
        site.answer = { page("Bad gateway", 502) }
        assertTrue(add(1).isFailure)

        val waits = site.times.zipWithNext { a, b -> b - a }
        assertEquals(3, site.seen.size)
        assertTrue(waits[0] >= 1_000) { "$waits" }
        assertTrue(waits[1] > waits[0]) { "$waits" }
        assertTrue(status().startsWith("UnableToAddGalleryToRemote"), status())
    }

    @Test
    fun `a dropped connection is tried again, with the same request`() = sync {
        site.answer = { n -> if (n == 1) throw IOException("connection reset") else page(FakeEhSite.DONE) }
        add(1).getOrThrow()

        assertEquals(2, site.seen.size)
        assertTrue(site.times[1] > site.times[0])
        assertEquals(site.seen[0].request.url, site.seen[1].request.url)
    }

    @Test
    fun `success on the second attempt counts as success`() = sync {
        site.answer = { n -> if (n == 1) page("", 503) else page(FakeEhSite.DONE) }
        add(1).getOrThrow()

        assertEquals(2, site.seen.size)
        assertTrue(site.times[1] > site.times[0])
        assertTrue(errors.isEmpty())
    }

    @Test
    fun `retry-after in seconds is obeyed`() = sync {
        site.answer = { n -> if (n == 1) page("", 429, retryAfter = "40") else page(FakeEhSite.DONE) }
        add(1).getOrThrow()

        assertEquals(2, site.seen.size)
        assertTrue(site.times[1] - site.times[0] in 40_000..60_000) { "${site.times}" }
    }

    @Test
    fun `retry-after as a date is obeyed`() = sync {
        val date = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("GMT") }
            .format(Date(System.currentTimeMillis() + 45_000))
        site.answer = { n -> if (n == 1) page("", 503, retryAfter = date) else page(FakeEhSite.DONE) }
        add(1).getOrThrow()

        assertEquals(2, site.seen.size)
        assertTrue(site.times[1] - site.times[0] in 35_000..60_000) { "${site.times}" }
    }

    @Test
    fun `a long retry-after stops the whole sync, also a lenient one`() = sync {
        lenient.set(true)
        site.answer = { page("", 503, retryAfter = "3600") }
        assertTrue(add(3).isFailure)

        assertEquals(1, site.seen.size)
        assertEquals(0, currentTime)
        assertEquals("AskedToWait(minutes=60)", status())
    }

    @Test
    fun `too many requests three times stops the whole sync, also a lenient one`() = sync {
        lenient.set(true)
        site.answer = { page("", 429) }
        assertTrue(add(3).isFailure)

        assertEquals(3, site.seen.size)
        assertEquals("AskedToWait(minutes=null)", status())
    }

    @ParameterizedTest
    @ValueSource(ints = [200, 403, 429, 503])
    fun `a ban page stops the whole sync with no further writes`(code: Int) = sync {
        lenient.set(true)
        site.answer = { n -> if (n == 1) page(FakeEhSite.DONE) else page(FakeEhSite.BANNED, code) }
        assertTrue(add(4).isFailure)

        assertEquals(2, site.seen.size)
        assertEquals("Banned", status())
    }

    @Test
    fun `the image limit in place of an answer stops the whole sync`() = sync {
        lenient.set(true)
        site.answer = { n -> if (n == 1) page(FakeEhSite.DONE) else page("You have exceeded your image viewing limits.") }
        assertTrue(add(4).isFailure)

        assertEquals(2, site.seen.size)
        assertEquals("ImageLimit", status())
    }

    @Test
    fun `a ban on the removals lets no addition out`() = sync {
        lenient.set(true)
        site.answer = { page(FakeEhSite.BANNED) }
        assertTrue(change(ChangeSet(added = galleries(2), removed = galleries(2))).isFailure)

        assertEquals(1, site.seen.size)
        assertEquals("Banned", status())
    }

    @ParameterizedTest
    @ValueSource(strings = ["Please note: your account is under review.", "<html><body><h1>Warning</h1><p>Slow down</p></body></html>"])
    fun `a page the app does not know does not count as saved`(body: String) = sync {
        lenient.set(true)
        site.answer = { page(body) }
        assertTrue(add(3).isFailure)

        assertEquals(1, site.seen.size)
        assertTrue(status().startsWith("Unexpected"), status())
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "<script>if(window.opener.document.getElementById(\"favoritelink\")) { } window.close();</script>",
            "<form id='galpop'><input name='favcat' type='radio'></form>",
            "<div class='fp'>Favorites 0</div>",
            "<form action='https://exhentai.org/favorites.php' method='post'><select name='ddact'></select></form>",
        ],
    )
    fun `every known answer counts as saved`(body: String) = sync {
        site.answer = { page(body) }
        change(ChangeSet(added = galleries(1), removed = galleries(1))).getOrThrow()
        assertEquals(2, site.seen.size)
    }

    @Test
    fun `a gallery called after a ban is no ban`() = sync {
        site.answer = {
            page("<html><body><div class='fp'>Favorites</div><a>Your IP address has been temporarily banned</a></body></html>")
        }
        change(ChangeSet(added = emptyList(), removed = galleries(1))).getOrThrow()
        assertEquals(1, site.seen.size)
    }

    @ParameterizedTest
    @ValueSource(ints = [400, 401, 403, 404])
    fun `a refusal is not tried again and ends the sync`(code: Int) = sync {
        lenient.set(true)
        site.answer = { page("No", code) }
        assertTrue(add(3).isFailure)

        assertEquals(1, site.seen.size)
        assertEquals("Refused(code=$code)", status())
    }

    @ParameterizedTest
    @ValueSource(strings = [FakeEhSite.LOGIN, "", "<form><input name='UserName'><input name='PassWord'></form>"])
    fun `a login page ends the sync`(body: String) = sync {
        lenient.set(true)
        site.answer = { page(body) }
        assertTrue(add(3).isFailure)

        assertEquals(1, site.seen.size)
        assertEquals("NotLoggedInSyncError", status())
    }

    @Test
    fun `a lenient sync goes on after a gallery that failed three times, once the wait is over`() = sync {
        lenient.set(true)
        site.answer = { n -> if (n <= 3) page("", 502) else page(FakeEhSite.DONE) }
        add(2).getOrThrow()

        assertEquals(4, site.seen.size)
        assertEquals(1, errors.size)
        val waits = site.times.zipWithNext { a, b -> b - a }
        assertTrue(waits[0] > 0 && waits[1] > waits[0]) { "$waits" }
    }

    @Test
    fun `cancelling during a wait stops at once`() = sync {
        site.answer = { page("", 502) }
        val job = launch { change(ChangeSet(galleries(3), emptyList())).getOrThrow() }
        // Yielding keeps virtual time where it is, so the wait for the second attempt cannot pass meanwhile
        var closedAt = 0L
        val end = System.nanoTime() + 5_000_000_000
        while (closedAt == 0L || System.nanoTime() < closedAt + 100_000_000) {
            check(System.nanoTime() < end) { "The answer was never closed" }
            if (closedAt == 0L && site.seen.size == 1 && site.open.get() == 0) closedAt = System.nanoTime()
            yield()
        }
        job.cancelAndJoin()

        assertTrue(job.isCancelled)
        assertEquals(1, site.seen.size)
        assertEquals(0, currentTime)
        assertEquals("Processing", helper.status.value.javaClass.superclass.simpleName)
    }

    @Test
    fun `cancelling while a request is out stops at once`() = sync {
        val arrived = CompletableDeferred<Unit>()
        site.answer = {
            arrived.complete(Unit)
            val gone = CountDownLatch(1)
            val end = System.nanoTime() + 3_000_000_000
            while (!isCanceled && System.nanoTime() < end) gone.await(5, TimeUnit.MILLISECONDS)
            throw IOException("Canceled")
        }
        val job = launch { change(ChangeSet(galleries(3), emptyList())).getOrThrow() }
        withContext(Dispatchers.IO) { withTimeout(10_000) { arrived.await() } }
        job.cancelAndJoin()

        assertTrue(job.isCancelled)
        assertEquals(1, site.seen.size)
        // Not an error of the site
        assertEquals("Processing", helper.status.value.javaClass.superclass.simpleName)
    }

    @Test
    fun `a cancelled sync can be started again`() = runBlocking {
        mockkStatic("dev.errnolink.tsuzuki.extension.EhSourceRegistrationKt")
        loggedIn.set(true)
        every { sources.builtInEhSource(any(), true) } returns mockk<EHentai>()
        val reading = CompletableDeferred<Unit>()
        coEvery { library.await() } coAnswers {
            reading.complete(Unit)
            awaitCancellation()
        }
        val helper = FavoritesSyncHelper(mockk<Context>(relaxed = true))
        val job = Job()
        helper.runSync(CoroutineScope(job + CoroutineExceptionHandler { _, e -> reading.completeExceptionally(e) }))
        withTimeout(10_000) { reading.await() }
        job.cancelAndJoin()

        assertEquals(FavoritesSyncStatus.Idle, helper.status.value)
    }

    private fun sync(block: suspend TestScope.() -> Unit) = runTest {
        site = FakeEhSite { testScheduler.currentTime }
        helper = FavoritesSyncHelper(mockk<Context>(relaxed = true))
        FavoritesSyncHelper::class.java.getDeclaredField("exh").apply { isAccessible = true }.set(
            helper,
            mockk<EHentai> {
                every { baseUrl } returns "https://exhentai.org"
                every { client } returns site.client
            },
        )
        block()
        assertEquals(0, site.open.get(), "answers left open")
    }

    /** The name of the sync's status, with what it carries. */
    private fun status() = helper.status.value.toString()

    private suspend fun add(count: Int) = change(ChangeSet(added = galleries(count), removed = emptyList()))

    private suspend fun change(set: ChangeSet) = runCatching { helper.applyChangeSetToRemote(errors, set) }

    private fun galleries(count: Int) = List(count) {
        FavoriteEntry(title = "Gallery $it", gid = "${1000 + it}", token = "t$it", category = 1)
    }
}
