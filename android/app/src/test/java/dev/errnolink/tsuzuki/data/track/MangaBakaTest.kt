package dev.errnolink.tsuzuki.data.track

import android.app.Application
import android.content.Context
import eu.kanade.domain.track.interactor.TrackChapter
import eu.kanade.domain.track.model.toDbTrack
import eu.kanade.domain.track.service.TrackPreferences
import eu.kanade.domain.track.store.DelayedTrackingStore
import eu.kanade.tachiyomi.data.database.models.Track
import eu.kanade.tachiyomi.data.track.TrackStatus
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.data.track.mangabaka.MangaBaka
import eu.kanade.tachiyomi.data.track.mangabaka.MangaBakaApi
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.util.PkceUtil
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.domain.track.interactor.InsertTrack
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.InjektScope
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.api.get
import uy.kohesive.injekt.registry.default.DefaultRegistrar
import java.time.LocalDate
import java.time.ZoneId
import java.util.TimeZone
import tachiyomi.domain.track.model.Track as DomainTrack

/** MangaBaka from the sign-in to the unlinking, against [FakeMangaBaka]. */
@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(application = Application::class, sdk = [34])
class MangaBakaTest {
    private val previous = Injekt
    private val zone = TimeZone.getDefault()
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val site = FakeMangaBaka("own-baka", "tsuzuki://mangabaka-auth")
    private val chain = FakeTrackerSites().apply { other = site::answer }
    private lateinit var trackers: TrackerManager
    private lateinit var callback: TrackerCallback
    private val tracker get() = trackers.mangaBaka!!
    private val token get() = Injekt.get<TrackPreferences>().trackToken(tracker).get()

    @Before
    fun setUp() {
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Kolkata"))
        app.getSharedPreferences("trackers", Context.MODE_PRIVATE).edit().clear().commit()
        TrackerApps.current = TrackerApps(mangaBakaId = "own-baka")
        restart()
        site.series(5, "Dice")
    }

    @After
    fun tearDown() {
        TimeZone.setDefault(zone)
        Injekt = previous
        TrackerApps.current = TrackerApps()
    }

    private fun restart() {
        val store = AndroidPreferenceStore(app, app.getSharedPreferences("trackers", Context.MODE_PRIVATE))
        Injekt = InjektScope(DefaultRegistrar())
        Injekt.addSingleton(app)
        Injekt.addSingleton<PreferenceStore>(store)
        Injekt.addSingleton(TrackPreferences(store))
        Injekt.addSingleton(Json { ignoreUnknownKeys = true; explicitNulls = false })
        Injekt.addSingleton(DelayedTrackingStore(app))
        Injekt.addSingleton(mockk<NetworkHelper> { every { client } returns chain.client })
        trackers = TrackerManager()
        callback = TrackerCallback(trackers, TrackerOAuth(store), app)
    }

    /** The app's own address, with a session of this test's "process": the app keeps one of these for its lifetime. */
    private fun allow(): Map<String, String?> {
        val url = MangaBakaApi.authUrl()
        val codes = PkceUtil.generateS256Codes()
        val session = TrackerOAuth(Injekt.get()).begin("mangabaka-auth", codes.codeVerifier)
        assertTrue(url.getQueryParameter("state")!!.length > 40)
        val mine = url.buildUpon().clearQuery().apply {
            url.queryParameterNames.forEach {
                appendQueryParameter(it, when (it) { "state" -> session.state; "code_challenge" -> codes.codeChallenge; else -> url.getQueryParameter(it) })
            }
        }.build()
        return site.allow(mine.toString())
    }

    private fun answer(data: Map<String, String?>) = runBlocking { callback.handle("mangabaka-auth", data).takeMessage() }

    private fun signIn() = assertNull(answer(allow()))

    private fun track(id: Long = 5, change: Track.() -> Unit = {}) = Track.create(11).apply {
        remote_id = id
        title = "Dice"
        status = MangaBaka.READING
        change()
    }

    private fun day(date: String) = LocalDate.parse(date).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()

    private fun onSite(key: String, id: Long = 5) = site.library[id]!![key]!!.jsonPrimitive.content

    /** Every request needs a new token from here on. */
    private fun expire() {
        val saved = Injekt.get<TrackPreferences>().trackToken(tracker)
        saved.set(saved.get().replace(Regex("\"expires_at\":\\d+"), "\"expires_at\":1"))
        restart()
    }

    private fun use() = runBlocking {
        tracker.saveDisplayUsername("")
        tracker.refreshUser()
        Injekt.get<TrackPreferences>().trackDisplayUsername(tracker).get() == site.user.second
    }

    @Test
    fun `without an app ID the app does not know the tracker`() {
        signIn()
        TrackerApps.current = TrackerApps()
        restart()
        assertNull(trackers.mangaBaka)
        assertNull(trackers.get(11))
        assertFalse(trackers.trackers.any { it.id == 11L })
        assertFalse(trackers.loggedInTrackers().any { it.id == 11L })
        val sent = site.sent.size
        assertEquals("Sign-in failed. Please try again.", answer(mapOf("code" to "x", "state" to "y")))
        assertEquals(sent, site.sent.size)
        TrackerApps.current = TrackerApps(mangaBakaId = "own-baka")
        restart()
        assertTrue("the login is still there for a build with the ID", tracker.isLoggedIn && use())
    }

    @Test
    fun `a sign-in brings the reader's name and settings`() {
        site.steps = 25
        site.defaultState = "considering"
        signIn()
        assertTrue(tracker.isLoggedIn)
        assertEquals("Mika", tracker.getDisplayUsername())
        assertEquals("user-7", tracker.getUsername())
        assertEquals(listOf("0", "25", "50", "75", "100"), tracker.getScoreList())
        assertEquals(75.0, tracker.indexToScore(3), 0.0)
        assertTrue(site.sent.all { it.userAgent!!.startsWith("Tsuzuki v") })
        val new = track { status = MangaBaka.PLAN_TO_READ }
        runBlocking { tracker.bind(new) }
        assertEquals(MangaBaka.CONSIDERING, new.status)
        assertEquals("considering", onSite("state"))
        // Settings the site has not told, or that are new there
        site.steps = null
        site.defaultState = null
        assertTrue(use())
        assertEquals(101, tracker.getScoreList().size)
        site.steps = 50
        assertTrue(use())
        assertEquals(101, tracker.getScoreList().size)
    }

    @Test
    fun `a foreign state, a second callback, another issuer and a refusal sign nobody in`() {
        val real = allow()
        listOf(real + ("state" to "wrong"), real - "state", real + ("iss" to "https://evil.invalid")).forEach {
            assertNotNull(answer(it))
            assertFalse(tracker.isLoggedIn)
        }
        assertEquals("nothing was sent", 0, site.sent.size)
        assertEquals("Sign-in was cancelled or authorization was denied.", answer(mapOf("error" to "access_denied", "state" to allow()["state"])))
        assertNotNull("the code verifier of another sign-in", allow().let { first -> answer(allow() + ("code" to first["code"])) })
        assertFalse(tracker.isLoggedIn)
        val good = allow()
        assertNull(answer(good))
        val sent = site.sent.size
        assertNull("the same callback again", answer(good))
        assertEquals(sent, site.sent.size)
    }

    @Test
    fun `every renewal stores the new refresh token before the next one needs it`() {
        signIn()
        repeat(3) {
            val before = token
            expire()
            assertTrue(use())
            assertTrue(token != before)
        }
        assertEquals(3, site.renewals)
        assertFalse(TrackerSignIn.isNeeded(tracker))
        assertTrue("OkHttp may not repeat a renewal", site.sent.filter { "grant_type=refresh_token" in it.body }.all { it.oneShot })
    }

    @Test
    fun `many requests at once renew once, also when the site ended the token early`() {
        signIn()
        expire()
        runBlocking { List(8) { async(Dispatchers.IO) { tracker.refreshUser() } }.awaitAll() }
        assertEquals(1, site.renewals)
        restart()
        site.endAccess()
        runBlocking { List(8) { async(Dispatchers.IO) { tracker.refreshUser() } }.awaitAll() }
        assertEquals(2, site.renewals)
        assertTrue(use())
    }

    @Test
    fun `a site that is down keeps the login, and a refused renewal asks for a new sign-in`() {
        signIn()
        expire()
        site.endAccess()
        site.down = { "token" in it }
        assertFalse(use())
        assertFalse(TrackerSignIn.isNeeded(tracker))
        site.down = { false }
        restart()
        assertTrue(use())
        val saved = Injekt.get<TrackPreferences>().trackToken(tracker)
        saved.set(saved.get().replace("refresh-", "stolen-"))
        expire()
        assertFalse(use())
        assertTrue(TrackerSignIn.isNeeded(tracker))
        val sent = site.sent.size
        assertFalse(use())
        assertEquals("nothing more is sent", sent, site.sent.size)
        signIn()
        assertTrue(use())
    }

    @Test
    fun `a new link takes over what stands on the site`() = runBlocking {
        signIn()
        site.series(5, "Dice", status = "completed", total = "388")
        site.entry(5, """{"state":"paused","rating":83,"progress_chapter":120.5,"start_date":"2024-02-29T00:00:00.000Z","finish_date":null,"is_private":true}""")
        val linked = track { private = false }
        tracker.bind(linked, hasReadChapters = false)
        assertEquals(listOf<Any>(120.5, 83.0, MangaBaka.PAUSED, 388L), listOf(linked.last_chapter_read, linked.score, linked.status, linked.total_chapters))
        assertEquals(day("2024-02-29"), linked.started_reading_date)
        assertEquals(0L, linked.finished_reading_date)
        assertEquals("2024-02-29T00:00:00.000Z", onSite("start_date"))
        assertEquals("120.5", onSite("progress_chapter"))
        assertEquals("the reader chose how to link it", "false", onSite("is_private"))
        assertEquals("83", onSite("rating"))
    }

    @Test
    fun `nothing is written while the site cannot say what stands there`() = runBlocking {
        signIn()
        site.entry(5, """{"state":"reading","progress_chapter":120}""")
        listOf("/v1/my/library/5", "/v1/series/5").forEach { path ->
            site.down = { it == path }
            assertNotNull(path, runCatching { tracker.bind(track(), true) }.exceptionOrNull())
        }
        assertEquals(0, site.writes.size)
        assertEquals("120", onSite("progress_chapter"))
    }

    @Test
    fun `finishing a chapter never takes the site back`() = runBlocking {
        signIn()
        val saved = mutableListOf<DomainTrack>()
        val local = DomainTrack(1, 1, 11, 5, null, "Dice", 10.0, 0, MangaBaka.READING, 0.0, "", 0, 0, false)
        val finish = TrackChapter(
            mockk<GetTracks> { coEvery { await(1) } returns listOf(local) },
            trackers,
            mockk<InsertTrack> { coEvery { await(any()) } answers { saved += firstArg<DomainTrack>() } },
            mockk(relaxed = true),
        )
        site.entry(5, """{"state":"reading","progress_chapter":50.5,"rating":70}""")
        finish.await(app, 1, 11.0)
        assertEquals(0, site.writes.size)
        assertEquals(50.5, saved.last().lastChapterRead, 0.0)
        finish.await(app, 1, 51.0)
        assertEquals("51.0", onSite("progress_chapter"))
        assertEquals("70", onSite("rating"))
    }

    @Test
    fun `the first and the last chapter set the dates`() = runBlocking {
        signIn()
        val today = LocalDate.now().toString()
        val new = track { last_chapter_read = 1.0; total_chapters = 3; status = MangaBaka.PLAN_TO_READ }
        site.entry(5, """{"state":"plan_to_read"}""")
        tracker.update(new, didReadChapter = true)
        assertEquals("${today}T00:00:00.000Z", onSite("start_date"))
        assertEquals("reading", onSite("state"))
        new.last_chapter_read = 3.0
        tracker.update(new, didReadChapter = true)
        assertEquals("${today}T00:00:00.000Z", onSite("finish_date"))
        assertEquals("completed", onSite("state"))
        // The reader takes a date and a score away again
        new.finished_reading_date = 0
        new.score = 0.0
        tracker.update(new)
        assertEquals("null", onSite("finish_date"))
        assertEquals("null", onSite("rating"))
        assertEquals(day(today), tracker.refresh(track()).started_reading_date)
    }

    @Test
    fun `search leaves novels out and finds a number`() = runBlocking {
        signIn()
        site.series(728, "Old number", state = "merged", mergedWith = 5)
        site.series(9, "Gone", state = "deleted")
        val found = tracker.search("Dice").single()
        assertEquals("novel", site.sent.last().url.queryParameter("type_not"))
        assertEquals(listOf<Any>(5L, "Dice", "https://mangabaka.org/5", "Manga", "A story.", 70.43), listOf(found.remote_id, found.title, found.tracking_url, found.publishing_type, found.summary, found.score))
        assertEquals(listOf(5L), tracker.search("id: 728").map { it.remote_id })
        assertEquals(5L, tracker.searchById("5")!!.remote_id)
        assertNull(tracker.searchById("9"))
        assertNull(tracker.searchById("404"))
        assertNull(tracker.searchById("dice"))
        site.down = { "/v1/series" in it }
        assertNotNull("an outage is not a missing title", runCatching { tracker.searchById("5") }.exceptionOrNull())
    }

    @Test
    fun `a link follows a series that was merged into another`() = runBlocking {
        signIn()
        site.series(728, "Dice, coloured", state = "merged", mergedWith = 5)
        site.entry(5, """{"state":"reading","progress_chapter":8}""")
        val moved = tracker.refresh(track(728))
        assertEquals(listOf<Any>(5L, 8.0, "https://mangabaka.org/5"), listOf(moved.remote_id, moved.last_chapter_read, moved.tracking_url))
        // The entry may still stand under the old number
        site.entry(728, """{"state":"paused","progress_chapter":4}""")
        site.library.remove(5)
        val stayed = tracker.refresh(track(728))
        assertEquals(listOf<Any>(728L, 4.0), listOf(stayed.remote_id, stayed.last_chapter_read))
    }

    @Test
    fun `an unlinked title stays unlinked`() = runBlocking {
        signIn()
        val linked = track { id = 1; manga_id = 1 }
        tracker.bind(linked)
        val stored = DomainTrack(1, 1, 11, 5, null, "Dice", 0.0, 0, MangaBaka.READING, 0.0, "", 0, 0, false)
        tracker.delete(stored)
        assertTrue(site.library.isEmpty())
        tracker.delete(stored)
        val writes = site.writes.size
        assertNotNull("a refresh does not put it back", runCatching { tracker.refresh(stored.toDbTrack()) }.exceptionOrNull())
        assertEquals(writes, site.writes.size)
        assertTrue(site.library.isEmpty())
    }

    @Test
    fun `every status has a name, a place in the library and a word on the site`() = runBlocking {
        signIn()
        site.entry(5, """{"state":"reading"}""")
        tracker.getStatusList().forEach { status ->
            assertNotNull(tracker.getStatus(status))
            assertNotNull(TrackStatus.parseTrackerStatus(trackers, 11, status))
            tracker.update(track { this.status = status })
            assertEquals(status, tracker.refresh(track()).status)
        }
        site.entry(5, """{"state":"a new one"}""")
        assertEquals("a word the app does not know changes nothing", MangaBaka.PAUSED, tracker.refresh(track { status = MangaBaka.PAUSED }).status)
    }
}
