package dev.errnolink.tsuzuki.data.track

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.net.Uri
import android.os.Looper
import androidx.work.Configuration
import androidx.work.WorkManager
import dev.errnolink.tsuzuki.data.track.FakeTrackerSites.Mood
import eu.kanade.domain.track.service.TrackPreferences
import eu.kanade.domain.track.store.DelayedTrackingStore
import eu.kanade.tachiyomi.data.backup.create.creators.PreferenceBackupCreator
import eu.kanade.tachiyomi.data.track.BaseTracker
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.data.track.anilist.AnilistApi
import eu.kanade.tachiyomi.data.track.bangumi.BangumiApi
import eu.kanade.tachiyomi.data.track.myanimelist.MyAnimeListApi
import eu.kanade.tachiyomi.data.track.shikimori.ShikimoriApi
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
import logcat.LogPriority
import logcat.LogcatLogger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.shadows.ShadowLog
import org.robolectric.shadows.ShadowToast
import tachiyomi.core.common.preference.AndroidPreferenceStore
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.domain.track.interactor.GetTracks
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.InjektScope
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.api.get
import uy.kohesive.injekt.registry.default.DefaultRegistrar
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Sign-in and renewal of the four trackers with a fake site, over the app's own trackers and preferences. */
@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(application = Application::class, sdk = [34])
class TrackerSignInTest {
    private class Site(
        val host: String,
        val authUrl: () -> Uri,
        val oldId: String,
        val oldSecret: String,
        val refreshes: Boolean,
        val callbackInUrl: Boolean,
        val tracker: (TrackerManager) -> BaseTracker,
        val app: (TrackerApps) -> TrackerApp,
    ) {
        /** How the app names the account of the fake site's reader. */
        val account = if (host == "anilist-auth" || host == "shikimori-auth") "7" else "reader-new"
        override fun toString() = host
    }

    private val aniList = Site("anilist-auth", AnilistApi::authUrl, AnilistApi.CLIENT_ID, "", false, false, { it.aniList }, { it.aniList })
    private val mal = Site("myanimelist-auth", MyAnimeListApi::authUrl, MyAnimeListApi.CLIENT_ID, "", true, false, { it.myAnimeList }, { it.myAnimeList })
    private val shikimori = Site("shikimori-auth", ShikimoriApi::authUrl, ShikimoriApi.CLIENT_ID, ShikimoriApi.CLIENT_SECRET, true, true, { it.shikimori }, { it.shikimori })
    private val bangumi = Site("bangumi-auth", BangumiApi::authUrl, BangumiApi.CLIENT_ID, BangumiApi.CLIENT_SECRET, true, true, { it.bangumi }, { it.bangumi })
    private val all = listOf(aniList, mal, shikimori, bangumi)
    private val refreshing = all.filter { it.refreshes }

    private val previous = Injekt
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val lines = CopyOnWriteArrayList<String>()
    private val logger = object : LogcatLogger {
        override fun log(priority: LogPriority, tag: String, message: String) { lines += message }
    }
    private lateinit var sites: FakeTrackerSites
    private lateinit var trackers: TrackerManager
    private lateinit var callback: TrackerCallback

    private val withIds = TrackerApps("own-al", "own-mal", "own-shiki", "own-shiki-secret", "own-bgm", "own-bgm-secret")
    private val withoutIds = TrackerApps()

    @Before
    fun setUp() {
        LogcatLogger.install()
        LogcatLogger.loggers += logger
        fresh()
    }

    @After
    fun tearDown() {
        LogcatLogger.loggers -= logger
        Injekt = previous
        TrackerApps.current = withoutIds
    }

    /** A new phone. */
    private fun fresh(apps: TrackerApps = withoutIds) {
        app.getSharedPreferences("trackers", Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences("tracking_queue", Context.MODE_PRIVATE).edit().clear().commit()
        sites = FakeTrackerSites()
        all.forEach { site ->
            sites.secrets[site.oldId] = site.oldSecret
            sites.callbacks[site.oldId] = "komikku://${site.host}"
            val own = site.app(withIds).signIn
            sites.secrets[own.id] = own.secret
            sites.callbacks[own.id] = "tsuzuki://${site.host}"
        }
        TrackerApps.current = apps
        restart()
    }

    /** The process is killed and started again: only the preferences stay. */
    private fun restart() {
        val store = AndroidPreferenceStore(app, app.getSharedPreferences("trackers", Context.MODE_PRIVATE))
        Injekt = InjektScope(DefaultRegistrar())
        Injekt.addSingleton(app)
        Injekt.addSingleton<PreferenceStore>(store)
        Injekt.addSingleton(TrackPreferences(store))
        Injekt.addSingleton(Json { ignoreUnknownKeys = true; explicitNulls = false })
        Injekt.addSingleton(DelayedTrackingStore(app))
        Injekt.addSingleton(mockk<NetworkHelper> { every { client } returns sites.client })
        trackers = TrackerManager()
        callback = TrackerCallback(trackers, TrackerOAuth(store), app)
    }

    private val Site.api get() = tracker(trackers)
    private val Site.saved get() = Injekt.get<TrackPreferences>().trackToken(api).get()
    private val Site.needsSignIn get() = TrackerSignIn.isNeeded(api)

    /** Opens the site's page and lets it answer as it does after "Allow". */
    private fun begin(site: Site): Map<String, String?> {
        val url = if (site == mal) {
            // The app keeps one of these for its lifetime; this test needs the one of this "process".
            Uri.parse(MyAnimeListApi.authorizationUrl(TrackerOAuth(Injekt.get()).begin(site.host, PkceUtil.generateCodeVerifier())).toString())
        } else {
            site.authUrl()
        }
        val id = url.getQueryParameter("client_id")!!
        val state = if (site == mal) url.getQueryParameter("state")!! else TrackerOAuth(Injekt.get()).begin(site.host).state
        assertTrue("$site has a state", url.getQueryParameter("state")!!.length > 40)
        if (site.callbackInUrl) assertEquals(sites.callbacks[id], url.getQueryParameter("redirect_uri"))
        val code = "code-${site.host}"
        return if (site.refreshes) {
            sites.codes[code] = id
            mapOf("code" to code, "state" to state)
        } else {
            sites.accessTokens += "implicit-token"
            sites.owners["implicit-token"] = sites.person
            mapOf("access_token" to "implicit-token", "token_type" to "Bearer", "state" to state)
        }
    }

    private fun answer(site: Site, data: Map<String, String?>) = runBlocking { callback.handle(site.host, data).takeMessage() }

    /** A login as an earlier version of the app saved it. */
    private fun oldLogin(site: Site, expired: Boolean, known: Boolean = true, clientId: String? = null) {
        val created = System.currentTimeMillis() / 1000 - if (expired) 90_000 else 0
        val client = clientId?.let { ""","client_id":"$it"""" }.orEmpty()
        val token = if (site.refreshes) {
            """{"access_token":"old-access","token_type":"Bearer","created_at":$created,"expires_in":86400,"refresh_token":"old-refresh"$client}"""
        } else {
            """{"access_token":"old-access","token_type":"Bearer","expires":${created * 1000},"expires_in":31536000000$client}"""
        }
        val preferences = Injekt.get<TrackPreferences>()
        preferences.setCredentials(site.api, site.account, "old-access")
        preferences.trackToken(site.api).set(token)
        if (known) {
            sites.refreshTokens["old-refresh"] = clientId ?: site.oldId
            if (!expired || !site.refreshes) sites.accessTokens += "old-access"
        }
    }

    /** Any request that needs the login. True when it worked. */
    private fun use(site: Site): Boolean = runBlocking {
        site.api.saveDisplayUsername("")
        site.api.refreshUser()
        Injekt.get<TrackPreferences>().trackDisplayUsername(site.api).get() == "reader-new"
    }

    /** Jobs are only written down. The tests of a class share one WorkManager. */
    private fun noWork() {
        if (WorkManager.isInitialized()) return
        val background = Executors.newFixedThreadPool(2) { Thread(it).apply { isDaemon = true } }
        WorkManager.initialize(app, Configuration.Builder().setExecutor { }.setTaskExecutor(background).build())
    }

    private fun told(): List<String> {
        shadowOf(Looper.getMainLooper()).idle()
        return ShadowToast.shownToastCount().let { count -> if (count == 0) emptyList() else List(count) { ShadowToast.getTextOfLatestToast() } }
    }

    @Test
    fun `every tracker signs in with our ID and our callback, and without it as before`() {
        listOf(withoutIds to false, withIds to true).forEach { (apps, own) ->
            all.forEach { site ->
                fresh(apps)
                assertNull("$site own=$own", answer(site, begin(site)))
                assertTrue("$site own=$own", site.api.isLoggedIn)
                val id = if (own) site.app(withIds).signIn.id else site.oldId
                assertTrue("$site own=$own remembers the app", "\"client_id\":\"$id\"" in site.saved)
                assertTrue(sites.sent.all { it.form["client_id"] in setOf(null, id) })
                if (site != mal) {
                    val name = if (own) "Tsuzuki v" else "Komikku v"
                    assertTrue("$site", sites.sent.filter { it.token != null }.all { it.userAgent!!.startsWith(name) })
                }
                assertTrue("$site can be used", use(site))
            }
        }
    }

    @Test
    fun `an ID without its secret counts as missing`() {
        val half = TrackerApps(shikimoriId = "x", bangumiId = "y")
        assertEquals(ShikimoriApi.CLIENT_ID, half.shikimori.signIn.id)
        assertEquals("komikku://bangumi-auth", half.bangumi.signIn.callback)
    }

    @Test
    fun `a wrong or missing state signs nobody in and leaves the real sign-in open`() = all.forEach { site ->
        fresh(withIds)
        val real = begin(site)
        listOf(real + ("state" to "wrong"), real - "state").forEach {
            assertEquals("This sign-in expired or started in another app. Start again in this app.", answer(site, it))
        }
        assertFalse(site.api.isLoggedIn)
        assertTrue("nothing was sent", sites.sent.isEmpty())
        assertNull(answer(site, real))
        assertTrue(site.api.isLoggedIn)
    }

    @Test
    fun `an answer after more than ten minutes is turned away`() {
        val sessions = TrackerOAuth(Injekt.get()) { System.currentTimeMillis() - 601_000 }
        val state = sessions.begin(shikimori.host).state
        sites.codes["late"] = shikimori.oldId
        assertEquals(
            "This sign-in expired or started in another app. Start again in this app.",
            answer(shikimori, mapOf("code" to "late", "state" to state)),
        )
        assertTrue(sites.sent.isEmpty())
    }

    @Test
    fun `a site that stays silent ends the sign-in after twenty seconds and keeps the old login`() {
        oldLogin(shikimori, expired = false)
        val before = shikimori.saved
        val data = begin(shikimori)
        sites.mood = Mood.Silent
        val start = System.currentTimeMillis()
        assertEquals("Sign-in timed out. Check your connection and try again.", answer(shikimori, data))
        assertTrue(System.currentTimeMillis() - start in 19_000..30_000)
        assertEquals(before, shikimori.saved)
        sites.mood = Mood.Fine
        assertTrue(use(shikimori))
    }

    @Test
    fun `a callback that comes twice signs in once`() = all.forEach { site ->
        fresh(withIds)
        val data = begin(site)
        val messages = runBlocking {
            List(2) { async(Dispatchers.IO) { callback.handle(site.host, data).takeMessage() } }.awaitAll()
        }
        assertEquals("$site", listOf(null, null), messages)
        assertEquals("$site", if (site.refreshes) 1 else 0, sites.sent.count { it.form["grant_type"] == "authorization_code" })
        // Android shows the finished callback once more after a restart.
        restart()
        val sent = sites.sent.size
        assertNull("$site", answer(site, data))
        assertEquals("$site", sent, sites.sent.size)
        assertTrue("$site", site.api.isLoggedIn)
    }

    @Test
    fun `cancelled and refused sign-ins say so and keep the old login`() = all.forEach { site ->
        fresh(withIds)
        oldLogin(site, expired = false)
        val before = site.saved
        val denied = begin(site)
        assertEquals("Sign-in was cancelled or authorization was denied.", answer(site, mapOf("error" to "access_denied", "state" to denied["state"])))

        val refused = begin(site)
        sites.codes.clear()
        sites.accessTokens -= "implicit-token"
        val message = answer(site, refused)
        assertNotNull("$site", message)
        assertTrue("$site: $message", "refused the sign-in" in message!! || "Sign-in failed" in message)
        assertEquals("$site", before, site.saved)
        assertEquals("$site", site.account, site.api.getUsername())
        assertFalse("$site", site.needsSignIn)
        assertTrue("$site", use(site))
    }

    @Test
    fun `the process may be killed while the browser is open`() = all.forEach { site ->
        fresh(withIds)
        val data = begin(site)
        restart()
        assertNull("$site", answer(site, data))
        assertTrue("$site", site.api.isLoggedIn)
        restart()
        assertTrue("$site", use(site))
    }

    @Test
    fun `an old login is renewed with the old ID also when we have our own`() = refreshing.forEach { site ->
        listOf(withoutIds, withIds).forEach { apps ->
            fresh(apps)
            oldLogin(site, expired = true)
            assertTrue("$site", use(site))
            val renewal = sites.sent.single { it.form["grant_type"] == "refresh_token" }
            assertEquals("$site", site.oldId, renewal.form["client_id"])
            assertTrue("$site", "new-refresh-1" in site.saved)
            // The next one, after a restart
            restart()
            val preference = Injekt.get<TrackPreferences>().trackToken(site.api)
            preference.set(preference.get().replace(Regex("\"created_at\":\\d+"), "\"created_at\":1"))
            assertTrue("$site", use(site))
            assertEquals("$site", listOf(site.oldId, site.oldId), sites.sent.mapNotNull { it.form["client_id"] })
        }
    }

    @Test
    fun `an old AniList login goes on without any renewal`() {
        fresh(withIds)
        oldLogin(aniList, expired = true)
        assertTrue(use(aniList))
        assertTrue(aniList.api.isLoggedIn)
    }

    @Test
    fun `AniList must refuse twice before a login counts as refused`() {
        oldLogin(aniList, expired = false)
        sites.hiccups = 1
        assertTrue(use(aniList))
        assertFalse(aniList.needsSignIn)
    }

    @Test
    fun `a refused old login asks for a new one once, keeps everything and asks the site no more`() = all.forEach { site ->
        fresh(withIds)
        ShadowToast.reset()
        oldLogin(site, expired = true, known = false)
        val before = site.saved
        assertFalse("$site", use(site))
        assertTrue("$site", site.needsSignIn)
        assertEquals("$site", 1, told().size)
        assertTrue(told().single().startsWith("${site.api.name} needs a new sign-in"))
        assertEquals("$site keeps its tokens", before, site.saved)
        assertTrue("$site keeps its place in the app", site.api.isLoggedIn)

        val sent = sites.sent.size
        repeat(5) { assertFalse(use(site)) }
        restart()
        assertFalse(use(site))
        assertEquals("$site: nothing more was sent", sent, sites.sent.size)
        assertEquals("$site: said once", 1, told().size)

        // A new sign-in ends it, at the first try, and with our own ID.
        assertNull("$site", answer(site, begin(site)))
        assertFalse("$site", site.needsSignIn)
        assertTrue("$site", use(site))
        assertTrue("$site", site.app(withIds).signIn.id in site.saved)
    }

    @Test
    fun `with permission the reader gets one notification, and a new sign-in takes it away`() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val shade = shadowOf(app.getSystemService(NotificationManager::class.java))
        oldLogin(mal, expired = true, known = false)
        repeat(3) { use(mal) }
        assertEquals(1, shade.size())
        assertNull(answer(mal, begin(mal)))
        assertEquals(0, shade.size())
    }

    @Test
    fun `without a connection and with a broken site a login stays as it is`() = refreshing.forEach { site ->
        listOf(Mood.Offline, Mood.Down).forEach { mood ->
            fresh(withIds)
            oldLogin(site, expired = true)
            val before = site.saved
            sites.mood = mood
            repeat(3) { assertFalse("$site $mood", use(site)) }
            assertEquals("$site $mood", before, site.saved)
            assertFalse("$site $mood", site.needsSignIn)
            if (mood == Mood.Down) assertEquals("$site: a broken site is not asked again and again", 1, sites.renewals())
            sites.mood = Mood.Fine
            restart()
            assertTrue("$site $mood", use(site))
        }
    }

    @Test
    fun `a sign-in without a connection says so and changes nothing`() = all.forEach { site ->
        fresh(withIds)
        val data = begin(site)
        sites.mood = Mood.Offline
        assertEquals("Can't reach ${site.api.name}. Check your connection and try again.", answer(site, data))
        assertFalse(site.api.isLoggedIn)
    }

    @Test
    fun `many requests at once renew a login only once`() = refreshing.forEach { site ->
        fresh(withIds)
        oldLogin(site, expired = true)
        runBlocking { List(8) { async(Dispatchers.IO) { site.api.refreshUser() } }.awaitAll() }
        assertEquals("$site", 1, sites.renewals())
        assertFalse("$site", site.needsSignIn)
        assertTrue("$site", use(site))
    }

    @Test
    fun `a login the site ended early is renewed once`() = refreshing.forEach { site ->
        fresh(withIds)
        oldLogin(site, expired = false)
        sites.accessTokens.clear()
        assertTrue("$site", use(site))
        assertEquals("$site", 1, sites.renewals())
        // The site renews but never takes the new token either: no loop.
        sites.accessTokens.clear()
        repeat(4) { assertFalse("$site", use(site)) }
        assertEquals("$site", 1, sites.renewals())
    }

    @Test
    fun `a login of our own app waits for a build that knows it`() = listOf(shikimori, bangumi).forEach { site ->
        fresh(withoutIds)
        oldLogin(site, expired = true, clientId = site.app(withIds).signIn.id)
        assertFalse("$site", use(site))
        assertTrue("$site: nothing was sent with the wrong ID", sites.sent.isEmpty())
        assertFalse("$site: the site did not refuse it", site.needsSignIn)
        TrackerApps.current = withIds
        assertTrue("$site", use(site))
    }

    @Test
    fun `progress that waited goes out after the new sign-in`() {
        noWork()
        Injekt.get<DelayedTrackingStore>().add(1, 12.0)
        assertNull(answer(mal, begin(mal)))
        assertEquals(1, WorkManager.getInstance(app).getWorkInfosByTag("DelayedTrackingUpdate").get().size)
        assertEquals("the queue itself is untouched", 1, Injekt.get<DelayedTrackingStore>().getItems().size)
    }

    @Test
    fun `another person cannot take over a login that needs renewing`() = all.forEach { site ->
        fresh(withIds)
        oldLogin(site, expired = true, known = false)
        assertFalse(use(site))
        Injekt.get<DelayedTrackingStore>().add(1, 12.0)
        val before = site.saved
        sites.person = FakeTrackerSites.Person(8, "somebody-else")
        val message = answer(site, begin(site))
        assertTrue("$site: $message", message != null && "somebody-else" in message)
        assertEquals("$site", site.account, site.api.getUsername())
        assertEquals("$site", before, site.saved)
        assertTrue("$site still needs its own reader", site.needsSignIn)
        assertEquals(1, Injekt.get<DelayedTrackingStore>().getItems().size)
        // The reader themselves
        sites.person = FakeTrackerSites.Person(7, "reader-new")
        Injekt.get<DelayedTrackingStore>().remove(1)
        assertNull("$site", answer(site, begin(site)))
        assertFalse("$site", site.needsSignIn)
    }

    @Test
    fun `a token on trial is used for nothing but its own trial`() = all.forEach { site ->
        fresh(withIds)
        oldLogin(site, expired = false)
        val data = begin(site)
        var other: Boolean? = null
        sites.beforeProfile = { token ->
            if (token != "old-access" && other == null) {
                other = false
                sites.owners["old-access"] = sites.person
                other = CompletableFuture.supplyAsync { use(site) }.get(10, TimeUnit.SECONDS)
            }
        }
        sites.accessTokens += "old-access"
        assertNull("$site", answer(site, data))
        assertEquals("$site", true, other)
        assertEquals("$site: the request beside it used the old login", 1, sites.sent.count { it.token == "old-access" })
    }

    @Test
    fun `a slow sign-in does not undo a newer one or a log out`() = all.forEach { site ->
        // Logged out while the site was asked who it is
        fresh(withIds)
        val data = begin(site)
        sites.beforeProfile = { sites.beforeProfile = {}; site.api.logout() }
        assertNotNull("$site", answer(site, data))
        assertFalse("$site", site.api.isLoggedIn)
        assertFalse("$site keeps no token", "access_token" in site.saved)

        // A second sign-in begins while the first is slow, and is then refused
        fresh(withIds)
        val first = begin(site)
        sites.beforeProfile = {
            sites.beforeProfile = {}
            val second = begin(site) - "code" - "access_token" + (if (site.refreshes) "code" to "wrong" else "access_token" to "wrong")
            assertNotNull(CompletableFuture.supplyAsync { answer(site, second) }.get(10, TimeUnit.SECONDS))
        }
        answer(site, first)
        assertEquals("$site: logged in and holding a token go together", site.api.isLoggedIn, "access_token" in site.saved)
        assertEquals("$site", site.api.isLoggedIn, use(site))
        restart()
        assertEquals("$site", site.api.isLoggedIn, use(site))
    }

    @Test
    fun `a Bangumi reader who chose a name since is the same person`() {
        oldLogin(bangumi, expired = true, known = false)
        Injekt.get<TrackPreferences>().trackUsername(bangumi.api).set("7")
        assertNull(answer(bangumi, begin(bangumi)))
        assertEquals("reader-new", bangumi.api.getUsername())
    }

    @Test
    fun `after a log out another person starts without what waited for the first`() = all.forEach { site ->
        noWork()
        fresh(withIds)
        val queue = Injekt.get<DelayedTrackingStore>()
        assertNull("$site", answer(site, begin(site)))
        val id = site.api.id
        Injekt.addSingleton(mockk<GetTracks> { coEvery { awaitOne(any()) } answers { mockk { every { trackerId } returns if (firstArg<Long>() == 1L) id else 99L } } })
        queue.add(1, 12.5)
        queue.add(2, 3.0)
        site.api.logout()
        sites.person = FakeTrackerSites.Person(8, "somebody-else")
        assertNull("$site", answer(site, begin(site)))
        assertEquals("$site: only the other tracker's", listOf(2L), queue.getItems().map { it.trackId })
        site.api.logout()
        sites.person = FakeTrackerSites.Person(7, "reader-new")
        assertNull("$site", answer(site, begin(site)))
        assertEquals("$site: back with its owner", mapOf(1L to 12.5f, 2L to 3f), queue.getItems().associate { it.trackId to it.lastChapterRead })
        site.api.logout()
        assertNull("$site", answer(site, begin(site)))
        assertEquals("$site: the same person again", 2, queue.getItems().size)
    }

    @Test
    fun `a sync carries no tracker login, and a backup of private settings still does`() {
        all.forEach { oldLogin(it, expired = false); it.api.saveDisplayUsername("Mika") }
        val store = Injekt.get<PreferenceStore>()
        Injekt.get<TrackPreferences>().setCredentials(trackers.komga, "user", "pass")
        store.getString("a_setting", "").set("x")
        val backup = PreferenceBackupCreator(mockk(), store).createApp(includePrivatePreferences = true)
        assertTrue(backup.any { "old-refresh" in it.value.toString() })
        val kept = backup.withoutTrackerLogins().map { it.key.removePrefix("__PRIVATE_") }.toSet()
        assertEquals(setOf("pref_mangasync_username_6", "pref_mangasync_password_6", "pref_tracker_auth_expired_6", "a_setting"), kept)
    }

    @Test
    fun `a sign-in that is under way never enters a backup`() {
        val store = Injekt.get<PreferenceStore>()
        val session = TrackerOAuth(store).begin(mal.host, "the-verifier")
        val all = PreferenceBackupCreator(mockk(), store).createApp(includePrivatePreferences = true).joinToString { "${it.key} ${it.value}" }
        assertFalse(all, session.state in all || "the-verifier" in all)
    }

    @Test
    fun `no token, code, state or secret reaches a message or the log`() = refreshing.forEach { site ->
        fresh(withIds)
        val data = begin(site)
        // The text of a failed parse quotes the answer.
        sites.tokenAnswer = { """{"access_token":SECRET-new-access,"refresh_token":"SECRET-refresh"}""" }
        val message = answer(site, data)
        assertEquals("The site sent an answer the app cannot read.", message)
        oldLogin(site, expired = true)
        use(site)
        val written = lines.joinToString("\n") + ShadowLog.getLogs().joinToString("\n") { "${it.msg} ${it.throwable?.stackTraceToString()}" }
        listOf("SECRET", "old-refresh", "old-access", data["code"]!!, data["state"]!!, "own-shiki-secret", "own-bgm-secret", ShikimoriApi.CLIENT_SECRET, BangumiApi.CLIENT_SECRET)
            .forEach { assertFalse("$site wrote $it", it in written) }
        assertNotEquals("", written)
        assertFalse("SECRET" in TrackerClient("SECRET", "SECRET").toString())
        assertFalse(data["state"]!! in TrackerOAuth.Session(data["state"]!!, "v").toString())
    }
}
