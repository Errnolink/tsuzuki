package dev.errnolink.tsuzuki.data.track

import android.app.Application
import android.content.Context
import eu.kanade.domain.track.service.TrackPreferences
import eu.kanade.tachiyomi.data.track.BaseTracker
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.data.track.model.TrackSearch
import eu.kanade.tachiyomi.network.NetworkHelper
import exh.md.handlers.kitsuTrackById
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import tachiyomi.core.common.preference.AndroidPreferenceStore
import tachiyomi.core.common.preference.PreferenceStore
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.InjektScope
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.registry.default.DefaultRegistrar
import java.io.IOException

/** What the four trackers say about a number from MangaDex, with their sites replaced by [site]. */
@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(application = Application::class, sdk = [34])
class TrackerSearchByIdTest {
    private val previous = Injekt
    private var site: (Request) -> Pair<Int, String> = { 200 to "{}" }
    private var redirect: String? = null
    private val client = OkHttpClient.Builder().addInterceptor(
        Interceptor { chain ->
            // Behind the app's own interceptors would be better, but only the login ones follow, and they need the network
            val (code, body) = site(chain.request())
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("-")
                .apply { redirect?.let { header("Location", it) } }
                .body(body.toResponseBody("application/json".toMediaType())).build()
        },
    ).build()
    private lateinit var trackers: TrackerManager

    @Before
    fun setUp() {
        val app = RuntimeEnvironment.getApplication()
        val store = AndroidPreferenceStore(app, app.getSharedPreferences("search_by_id", Context.MODE_PRIVATE))
        Injekt = InjektScope(DefaultRegistrar())
        Injekt.addSingleton<Application>(app)
        Injekt.addSingleton<PreferenceStore>(store)
        Injekt.addSingleton(TrackPreferences(store))
        Injekt.addSingleton(Json { ignoreUnknownKeys = true; explicitNulls = false })
        Injekt.addSingleton(mockk<NetworkHelper> { every { client } returns this@TrackerSearchByIdTest.client })
        trackers = TrackerManager()
    }

    @After
    fun tearDown() {
        Injekt = previous
    }

    private val all: Map<String, suspend () -> TrackSearch?>
        get() = mapOf(
            "AniList" to { trackers.aniList.searchById("30013") },
            "MyAnimeList" to { trackers.myAnimeList.searchById("13") },
            "MangaUpdates" to { trackers.mangaUpdates.searchById("pb8uwds") },
            "MangaUpdates, old number" to { trackers.mangaUpdates.searchById("33") },
            "Kitsu" to { kitsuTrackById(client, "38") },
        )

    @Test
    fun `an outage is a failure and not a missing title`() {
        val silent = all.flatMap { (name, search) ->
            listOf(500, 503, 429, 0).filter { code ->
                site = { if (code == 0) throw IOException("Unable to resolve host") else code to "<html>" }
                runCatching { runBlocking { search() } }.isSuccess
            }.map { "$name $it" }
        }
        assertEquals("these counted as: there is no such title", emptyList<String>(), silent)
    }

    @Test
    fun `a title the site does not have is a missing title`() {
        all.forEach { (name, search) ->
            site = { 404 to if (name == "AniList") """{"errors":[{"message":"Not Found.","status":404}],"data":{"Media":null}}""" else """{"error":"not_found"}""" }
            assertNull(name, runBlocking { search() })
        }
    }

    @Test
    fun `a link that cannot be a number of the site is a missing title`() {
        val unasked: (Request) -> Pair<Int, String> = { error("asked for ${it.url}") }
        site = unasked
        listOf<BaseTracker>(trackers.aniList, trackers.myAnimeList, trackers.mangaUpdates).forEach {
            assertNull(it.name, runBlocking { it.searchById("not-a-number") })
        }
    }

    @Test
    fun `an old MangaUpdates number is looked up under its new one`() {
        redirect = "https://www.mangaupdates.com/series/pb8uwds/berserk"
        val asked = mutableListOf<String>()
        site = {
            asked += it.url.encodedPath
            if (it.url.encodedPath == "/series.html") 308 to "" else 200 to """{"series_id":55099564912,"title":"Berserk"}"""
        }
        assertEquals("Berserk", runBlocking { trackers.mangaUpdates.searchById("88") }?.title)
        assertEquals(listOf("/series.html", "/v1/series/${"pb8uwds".toLong(36)}"), asked)
    }

    /** The site answers only with what the question names, so the fake one leaves out what was not asked for. */
    @Test
    fun `AniList finds a title by its number`() {
        var question = ""
        site = { request ->
            question = Buffer().also { request.body!!.writeTo(it) }.readUtf8()
            val staff = if ("staff" in question) ""","staff":{"edges":[{"role":"Story & Art","node":{"name":{"userPreferred":"Kentarou Miura"}}}]}""" else ""
            200 to """{"data":{"Media":{"id":30002,"title":{"userPreferred":"Berserk"},"coverImage":{"large":"https://x.test/1.jpg"},"format":"MANGA",""" +
                """"status":"RELEASING","chapters":null,"description":"-","startDate":{"year":1989,"month":8,"day":25},"averageScore":93$staff}}}"""
        }
        val found = runBlocking { trackers.aniList.searchById("30002") }
        assertEquals("Berserk", found?.title)
        assertEquals(30002L, found?.remote_id)
        assertTrue(question, "\"mangaId\":30002" in question)
    }

    /** With an entry of 50 chapters on the site, a short outage must not write a new entry over it. */
    @Test
    fun `an outage while MangaUpdates looks for the reader's entry writes nothing`() {
        trackers.mangaUpdates.saveCredentials("1", "token")
        val writes = mutableListOf<String>()
        site = {
            if (it.method != "GET") writes += it.url.encodedPath
            if (it.method == "GET") 503 to "" else 200 to "{}"
        }
        val item = TrackSearch.create(trackers.mangaUpdates.id).apply { remote_id = 5 }
        val outcome = runCatching { runBlocking { trackers.mangaUpdates.bind(item, hasReadChapters = true) } }
        assertEquals("written to the site during the outage", emptyList<String>(), writes)
        assertTrue(outcome.isFailure)
    }
}
