package dev.errnolink.tsuzuki.mangadex

import dev.errnolink.tsuzuki.data.track.TrackerSignInNeeded
import dev.errnolink.tsuzuki.mangadex.AutoTrackBackfill.End
import eu.kanade.tachiyomi.data.track.model.TrackSearch
import eu.kanade.tachiyomi.network.HttpException
import exh.md.handlers.AutoTrackBinder
import exh.md.handlers.AutoTrackResult
import exh.md.handlers.AutoTrackTitle
import exh.md.handlers.AutoTrackTitleInfo
import exh.source.MANGADEX_IDS
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.domain.manga.interactor.GetCustomMangaInfo
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.track.interactor.DeleteTrack
import tachiyomi.domain.track.model.Track
import tachiyomi.domain.track.repository.TrackRepository
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.api.get
import java.io.IOException

/** Automatic linking over a small library, a fake MangaDex and fake trackers. Everything between them is the app's own code. */
@OptIn(ExperimentalCoroutinesApi::class)
class AutoTrackRunTest {

    /** What a phone keeps when the app is killed. */
    private class Phone : PreferenceStore by InMemoryPreferenceStore() {
        private val entries = mutableMapOf<String, Preference<*>>()

        @Suppress("UNCHECKED_CAST")
        private fun <T> entry(key: String, default: T) =
            entries.getOrPut(key) { InMemoryPreferenceStore.InMemoryPreference(key, null, default) } as Preference<T>

        override fun getStringSet(key: String, defaultValue: Set<String>) = entry(key, defaultValue)
        override fun getLong(key: String, defaultValue: Long) = entry(key, defaultValue)
        override fun getString(key: String, defaultValue: String) = entry(key, defaultValue)
        override fun getAll() = entries.filterValues { it.isSet() }.mapValues { it.value.get() }
    }

    private class World(titles: LongRange, vararg signedIn: String) {
        val phone = Phone()
        val ids = mapOf("al" to 2L, "mal" to 1L, "kt" to 3L, "mu" to 7L)
        val signedIn = signedIn.toMutableSet()
        val titles = titles.map { Manga.create().copy(id = it, source = MANGADEX_IDS.first(), url = "/manga/uuid-$it", favorite = true) }.toMutableList()

        /** Without an entry a title has a link to every tracker. */
        val links = mutableMapOf<Long, Set<String>>()
        val ratings = mutableMapOf<Long, String>()
        val dead = mutableSetOf<Pair<String, Long>>()
        val linked = linkedSetOf<Pair<String, Long>>()

        /** Every title that MangaDex was asked for, in order, and every question to a tracker. */
        val asked = mutableListOf<Long>()
        val searched = mutableListOf<Pair<String, Long>>()
        var mangaDex: (Long) -> Unit = {}
        var tracker: (String, Long) -> Unit = { _, _ -> }
        var syncs = 0

        private val manga = mockk<MangaRepository> {
            coEvery { getFavorites() } answers { this@World.titles.filter { it.favorite } }
            coEvery { getMangaById(any()) } answers { this@World.titles.first { it.id == firstArg<Long>() } }
        }
        private val tracks = mockk<TrackRepository> {
            coEvery { getTracks() } answers { linked.map { (key, id) -> track(key, id) } }
            coEvery { getTracksByMangaId(any()) } answers { linked.filter { it.second == firstArg<Long>() }.map { (key, id) -> track(key, id) } }
            coEvery { delete(any(), any()) } answers { linked.removeAll { it.second == firstArg<Long>() && ids[it.first] == secondArg<Long>() } }
        }

        private fun track(key: String, id: Long) = Track(id, id, ids.getValue(key), 1, null, "", 0.0, 0, 1, 0.0, "", 0, 0, false)

        private fun library() = AutoTrackLibrary(ids, manga, mockk(), tracks, phone)

        val unlink = UnlinkTracker(manga, DeleteTrack(tracks), phone)

        fun binder() = AutoTrackBinder(
            resolveTitle = { id -> AutoTrackTitle(id, "/manga/uuid-$id", source = null) },
            viewManga = { title ->
                asked += title.mangaId
                mangaDex(title.mangaId)
                val keys = links[title.mangaId] ?: ids.keys
                AutoTrackTitleInfo(ratings[title.mangaId] ?: "safe", buildJsonObject { keys.forEach { put(it, "${title.mangaId}") } })
            },
            searchById = { key, id ->
                searched += key to id.toLong()
                tracker(key, id.toLong())
                if (key to id.toLong() in dead) null else TrackSearch().apply { remote_id = id.toLong() }
            },
            tracksOf = library()::trackersOf,
            trackerIds = ids,
            ratings = { setOf("safe", "suggestive") },
            bind = { key, _, id -> linked += key to id },
        )

        /** One go of the job, in a new process. */
        suspend fun start(): End = AutoTrackBackfill(
            state = AutoTrackState(phone),
            services = { signedIn.toSet() },
            candidates = library()::candidates,
            bind = binder()::bind,
            onBatch = { linkedAny -> if (linkedAny) syncs++ },
        ).run()

        /** Android starts the job again as long as it asks for that. */
        suspend fun startUntilFinished(most: Int = 20) {
            repeat(most) { if (start() == End.Finished) return }
            error("still not finished after $most starts")
        }

        /** As if the links of an earlier account were gone. */
        fun unlinkAll() = linked.clear()

        fun titlesOn(key: String) = linked.filter { it.first == key }.map { it.second }
        fun summary() = AutoTrackState(phone).summary()
    }

    private companion object {
        init {
            // A title asks for the reader's own changes to it, and here there are none
            runCatching { Injekt.get<GetCustomMangaInfo>() }.onFailure {
                Injekt.addSingleton(mockk<GetCustomMangaInfo> { every { this@mockk.get(any()) } returns null })
            }
        }
    }

    private fun offline(): Nothing = throw IOException("Unable to resolve host")

    @Test
    fun `when the network goes the run stops at that title and goes on there`() = runTest {
        val world = World(1L..6L, "al")
        world.mangaDex = { if (it >= 3) offline() }
        assertEquals(End.Later, world.start())
        assertEquals(listOf(1L, 2L, 3L), world.asked)

        world.mangaDex = {}
        world.asked.clear()
        assertEquals(End.Finished, world.start())
        assertEquals(listOf(3L, 4L, 5L, 6L), world.asked)
        assertEquals((1L..6L).toList(), world.titlesOn("al"))
    }

    @Test
    fun `the summary covers the whole run also when it was stopped in between`() = runTest {
        val world = World(1L..6L, "al")
        world.links[1] = emptySet()
        world.mangaDex = { if (it >= 4) offline() }
        world.start()
        world.mangaDex = {}
        world.startUntilFinished()
        assertEquals("Linked 5 titles to AniList. 1 have no link on MangaDex.", world.summary())
    }

    @Test
    fun `a pause of MangaDex stops the run`() = runTest {
        listOf(403, 503).forEach { code ->
            val world = World(1L..6L, "al")
            world.mangaDex = { if (it == 2L) throw HttpException(code) }
            assertEquals(End.Later, world.start(), "$code")
            assertEquals(listOf(1L, 2L), world.asked)
        }
    }

    @Test
    fun `a pause of one tracker stops only that tracker and it goes on at its title`() = runTest {
        val world = World(1L..4L, "al", "mu")
        world.tracker = { key, id -> if (key == "mu" && id >= 2) throw HttpException(503) }
        assertEquals(End.Later, world.start())
        assertEquals((1L..4L).toList(), world.titlesOn("al"))
        assertEquals(listOf(1L, 2L), world.searched.filter { it.first == "mu" }.map { it.second })

        world.tracker = { _, _ -> }
        assertEquals(End.Finished, world.start())
        assertEquals((1L..4L).toList(), world.titlesOn("mu"))
    }

    @Test
    fun `a title that fails alone is tried again and in the end is counted`() = runTest {
        val world = World(1L..4L, "al")
        world.mangaDex = { if (it == 2L) error("an answer the app cannot read") }
        world.startUntilFinished()
        assertEquals(listOf(1L, 3L, 4L), world.titlesOn("al"))
        assertEquals(3, world.asked.count { it == 2L })
        assertEquals(1, world.asked.count { it == 3L })
        assertEquals("Linked 3 titles to AniList. 1 could not be checked.", world.summary())

        world.mangaDex = {}
        world.startUntilFinished()
        assertTrue("al" to 2L in world.linked)
        assertEquals("Linked 1 titles to AniList.", world.summary())
    }

    @Test
    fun `a title that never gets an answer does not hold up the others for good`() = runTest {
        val world = World(1L..4L, "al")
        world.mangaDex = { if (it == 2L) throw IOException("timeout") }
        world.startUntilFinished()
        assertEquals(listOf(1L, 3L, 4L), world.titlesOn("al"))
        assertTrue(world.summary().endsWith("1 could not be checked."), world.summary())
    }

    @Test
    fun `too many requests waits a minute and goes on by itself`() = runTest {
        val world = World(1L..3L, "al")
        var refusals = 1
        world.tracker = { _, id -> if (id == 2L && refusals-- > 0) throw HttpException(429) }
        assertEquals(End.Finished, world.start())
        assertEquals((1L..3L).toList(), world.titlesOn("al"))
        assertTrue(currentTime >= 60_000, "waited $currentTime")
    }

    @Test
    fun `a tracker that wants a new sign-in does not hold up the run and its titles are counted`() = runTest {
        val world = World(1L..4L, "al", "mal")
        world.tracker = { key, id -> if (key == "mal" && id >= 2) throw IOException("sign in", TrackerSignInNeeded("sign in")) }
        world.startUntilFinished(most = 1)
        assertEquals((1L..4L).toList(), world.titlesOn("al"))
        assertEquals("Linked 4 titles to AniList and 1 titles to MyAnimeList. 3 could not be checked.", world.summary())
    }

    @Test
    fun `a long outage loses no title`() = runTest {
        val world = World(1L..8L, "al")
        var goes = 0
        world.mangaDex = { if (goes < 10) offline() }
        while (world.start() == End.Later) check(++goes < 40)
        assertEquals((1L..8L).toList(), world.titlesOn("al").sorted())
        assertEquals("Linked 8 titles to AniList.", world.summary())
    }

    @Test
    fun `an outage is not remembered as a missing link`() = runTest {
        val world = World(1L..2L, "mal")
        world.tracker = { _, _ -> throw HttpException(500) }
        world.start()
        assertEquals(emptyMap<Long, Set<String>>(), AutoTrackState(world.phone).activeNoLink(System.currentTimeMillis()))
    }

    @Test
    fun `a dead link beside a failure is remembered alone`() = runTest {
        val world = World(1L..1L, "al", "mal")
        world.dead += "mal" to 1L
        world.tracker = { key, _ -> if (key == "al") throw HttpException(500) }
        world.start()
        assertEquals(mapOf(1L to setOf("mal")), AutoTrackState(world.phone).activeNoLink(System.currentTimeMillis()))

        world.tracker = { _, _ -> }
        world.startUntilFinished()
        assertEquals(listOf(1L), world.titlesOn("al"))
    }

    @Test
    fun `one tracker's failure is not lost beside another's link`() = runTest {
        val world = World(1L..2L, "al", "mal")
        var broken = true
        world.tracker = { key, id -> if (key == "mal" && id == 1L && broken) error("unreadable") }
        val first = world.start()
        broken = false
        if (first == End.Later) world.startUntilFinished()
        assertEquals(listOf(1L, 2L), world.titlesOn("mal").sorted())
    }

    @Test
    fun `a tracker that is signed in to during a run gets every title`() = runTest {
        val world = World(1L..5L, "al")
        world.mangaDex = { if (it == 3L) world.signedIn += "mal" }
        world.startUntilFinished()
        assertEquals((1L..5L).toList(), world.titlesOn("al"))
        assertEquals((1L..5L).toList(), world.titlesOn("mal").sorted())
    }

    @Test
    fun `a tracker that is signed in to between two parts of a run gets every title`() = runTest {
        val world = World(1L..60L, "al")
        world.mangaDex = { if (it == 55L) throw CancellationException("the process ends") }
        runCatching { world.start() }
        world.mangaDex = {}
        world.signedIn += "mal"
        world.startUntilFinished()
        assertEquals((1L..60L).toList(), world.titlesOn("al").sorted())
        assertEquals((1L..60L).toList(), world.titlesOn("mal").sorted())
    }

    @Test
    fun `a tracker that is signed out and in again gets every title`() = runTest {
        val world = World(1L..5L, "al")
        world.links[1] = setOf("mal")
        world.mangaDex = { if (it == 4L) throw CancellationException("the process ends") }
        runCatching { world.start() }
        world.mangaDex = {}
        world.unlinkAll()
        AutoTrackState(world.phone).signedIn(setOf("al"))
        world.startUntilFinished()
        assertEquals((2L..5L).toList(), world.titlesOn("al").sorted())
    }

    @Test
    fun `what the reader unlinked stays unlinked for that tracker`() = runTest {
        val world = World(1L..2L, "al", "mal")
        world.startUntilFinished()
        world.unlink.await(1L, 2L)
        assertEquals(listOf(2L), world.titlesOn("al"))
        world.startUntilFinished()
        assertEquals(listOf(2L), world.titlesOn("al"))
        world.binder().bind(1L, setOf("al", "mal"))
        assertEquals(listOf(2L), world.titlesOn("al"))
        assertEquals(listOf(1L, 2L), world.titlesOn("mal"))
    }

    @Test
    fun `linked by hand and lost again it is linked automatically`() = runTest {
        val world = World(1L..1L, "al")
        world.startUntilFinished()
        world.unlink.await(1L, 2L)
        // What a link by hand does after the site took it
        UnlinkedTrackers(world.phone).remove(world.titles.single(), 2L)
        world.startUntilFinished()
        assertEquals(listOf(1L), world.titlesOn("al"))
    }

    @Test
    fun `after a restore on another phone it is still the same title that stays unlinked`() = runTest {
        val old = World(1L..2L, "al")
        old.unlink.await(1L, 2L)
        val new = World(1L..2L, "al")
        val kept = old.phone.getAll().filterKeys { !Preference.isAppState(it) }
        @Suppress("UNCHECKED_CAST")
        kept.forEach { (key, value) -> new.phone.getStringSet(key, emptySet()).set(value as Set<String>) }
        // There the first title has the row 2, and the second one the row 1
        new.titles.replaceAll { it.copy(url = "/manga/uuid-${3 - it.id}") }
        new.startUntilFinished()
        assertEquals(listOf(1L), new.titlesOn("al"))
    }

    @Test
    fun `a title added offline is linked after a restart`() = runTest {
        val world = World(1L..1L, "al")
        world.mangaDex = { offline() }
        suspend fun bind(id: Long): AutoTrackResult = world.binder().bind(id, world.signedIn)
        AddedTitles(world.phone, ::bind).run { add(1L); link() }
        assertEquals(emptyList<Long>(), world.titlesOn("al"))

        world.mangaDex = {}
        AddedTitles(world.phone, ::bind).link()
        assertEquals(listOf(1L), world.titlesOn("al"))
    }

    @Test
    fun `an added title waits for a tracker that is down, holds up no other and is given up when it fails alone`() = runTest {
        val world = World(1L..3L, "al", "mu")
        val added = AddedTitles(world.phone) { world.binder().bind(it, world.signedIn) }
        (1L..3L).forEach(added::add)
        world.tracker = { key, id ->
            if (key == "mu" && id == 1L) throw HttpException(503)
            if (id == 2L) error("unreadable")
        }
        repeat(3) { assertEquals(it == 3, added.link()) }
        assertEquals(listOf(1L, 3L), world.titlesOn("al"))
        world.tracker = { _, _ -> }
        world.asked.clear()
        assertTrue(added.link())
        assertEquals(listOf(1L), world.asked)
        assertTrue("mu" to 1L in world.linked)
    }

    @Test
    fun `a run that was killed goes on where it was`() = runTest {
        val world = World(1L..60L, "al")
        world.ratings[3] = "erotica"
        world.mangaDex = { if (it == 55L) throw CancellationException("the process ends") }
        runCatching { world.start() }
        world.mangaDex = {}
        world.asked.clear()
        world.startUntilFinished()
        assertTrue(world.asked.first() == 55L, "asked again for ${world.asked.first()}")
        assertEquals((1L..60L).toList() - 3L, world.titlesOn("al"))
    }

    @Test
    fun `a run that finds nothing to do keeps the last summary`() = runTest {
        val world = World(1L..3L, "al")
        world.links[3] = emptySet()
        world.startUntilFinished()
        val summary = world.summary()
        world.startUntilFinished()
        assertEquals(summary, world.summary())
    }

    @Test
    fun `other devices are told only when something was linked`() = runTest {
        val world = World(1L..3L, "al")
        world.links.putAll((1L..3L).associateWith { emptySet() })
        world.startUntilFinished()
        assertEquals(0, world.syncs)
        world.links.clear()
        world.titles += world.titles.first().copy(id = 4L, url = "/manga/uuid-4")
        world.startUntilFinished()
        assertEquals(1, world.syncs)
    }

    @Test
    fun `what is kept by row number does not go into a backup`() = runTest {
        val world = World(1L..3L, "al")
        world.links[1] = emptySet()
        world.mangaDex = { if (it == 3L) offline() }
        world.start()
        val kept = world.phone.getAll().keys.filterNot { Preference.isAppState(it) || it == AutoTrackState.SUMMARY_KEY }
        assertEquals(emptyList<String>(), kept)
    }
}
