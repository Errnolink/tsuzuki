package dev.errnolink.tsuzuki.polish

import android.content.Intent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.core.net.toUri
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import coil3.imageLoader
import eu.kanade.tachiyomi.core.security.SecurityPreferences
import eu.kanade.tachiyomi.ui.base.delegate.SecureActivityDelegate
import eu.kanade.tachiyomi.ui.main.MainActivity
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import exh.source.ExhPreferences
import exh.ui.intercept.InterceptActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.robolectric.Shadows.shadowOf
import tachiyomi.core.common.Constants
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

internal fun link(path: String, host: String = "mangadex.org") = Intent(Intent.ACTION_VIEW, "https://$host/$path".toUri())

/** The card that a link opens over the app it was tapped in. */
class LinkCardTest : RenderScenes() {
    @Before
    fun start() {
        Window.configure(Look.Light)
        SampleDex.forget()
        SampleDex.cover = java.io.File(app.sources.first().let { sampleManga(3, app.art).thumbnail_url!! }.removePrefix("file://"))
        app.dexTitle(null)
        SecureActivityDelegate.unlock()
    }

    @After
    fun reset() {
        Window.closeAll()
        SampleDex.forget()
        app.forgetDexTitle()
    }

    private fun card(intent: Intent): Window = Window.open(InterceptActivity::class.java, intent).apply { asHeard = true }
    private fun Window.words() = nodes().flatMap { it.label() }
    private fun Window.shows(text: String) = words().any { text in it }
    private fun Window.sees(text: String) = try { await(text) { shows(text) } } catch (e: IllegalStateException) { throw AssertionError("${e.message}: ${words()}") }
    /** What the card started, the last one on top. Robolectric notes several at once from the top down. */
    private fun Window.started() = generateSequence { shadowOf(activity).nextStartedActivity }.toList().reversed()

    private fun numberOrNull(query: String): Long? = Injekt.get<SqlDriver>().executeQuery(
        null, query, { cursor -> QueryResult.Value(if (cursor.next().value) cursor.getLong(0) else null) }, 0,
    ).value

    private fun number(query: String): Long = numberOrNull(query) ?: error("Nothing: $query")

    private fun Window.gone(): Boolean { settle(30); return activity.isFinishing }

    private fun counts() = listOf("history", "mangas_categories", "chapters WHERE read = 1 OR last_page_read > 0", "mangas WHERE favorite = 1")
        .map { count(it) }

    private fun count(what: String): Long = number("SELECT count(*) FROM $what")

    @Test
    fun `the card stands at once and shows the title when it is there`() {
        SampleDex.waits = "/manga/"
        // One that no test before has asked for: an answer is kept for a few seconds.
        val fresh = "0a1b2c3d-1111-4a4a-8b8b-000000000040"
        SampleDex.known += fresh
        val window = card(link("title/$fresh/anything")).apply { settle(20) }
        assertTrue(window.shows("Loading"))
        assertFalse(window.activity.isFinishing)
        assertEquals(emptyList<Intent>(), window.started())
        SampleDex.waits = "/feed"
        window.sees(NewTitle)
        window.sees("Mirela Castell")
        window.sees("Ongoing")
        assertFalse(window.shows("24 chapters"))
        SampleDex.waits = null
        window.sees("24 chapters")
        window.sees("Read Chapter 1")
        window.sees("Twice a day")
        println("NOTE words ${window.words()}")
    }

    @Test
    fun `a title the reader knows shows its place without asking anybody`() {
        SampleDex.fails = 0
        val window = card(link("title/$DexId"))
        window.sees("The Cartographer's Apprentice")
        window.sees("97 of 112 read")
        assertFalse("The count is not said twice", window.shows("112 chapters"))
        window.sees("Continue")
        assertEquals(emptyList<String>(), SampleDex.asked.filterNot { "covers" in it })
    }

    @Test
    fun `looking at a card changes nothing the reader keeps`() {
        val before = counts()
        card(link("title/$NewDexId")).apply { sees("24 chapters"); tapSheetAway(); assertTrue(gone()) }
        card(link("title/$DexId")).apply { sees("97 of 112 read"); tapSheetAway(); assertTrue(gone()) }
        assertEquals(before, counts())
    }

    private fun Window.tapSheetAway() = press(Offset(activity.window.decorView.width / 2f, 60f * density))

    @Test
    fun `a tap outside, Back and a pull down go back to the other app and open nothing`() {
        val ways = listOf<Pair<String, Window.() -> Unit>>(
            "outside" to { tapSheetAway() },
            "back" to { (activity as androidx.activity.ComponentActivity).onBackPressedDispatcher.onBackPressed() },
            "pull" to {
                val view = activity.window.decorView
                fling(Offset(view.width / 2f, view.height * 0.6f), Offset(view.width / 2f, view.height * 0.95f))
            },
        )
        ways.forEach { (name, way) ->
            card(link("title/$NewDexId")).apply {
                sees("24 chapters"); settle(20)
                assertFalse(name, activity.isFinishing)
                way()
                assertTrue(name, gone())
                assertEquals(name, emptyList<Intent>(), started())
                close()
            }
        }
    }

    @Test
    fun `pulled up the card becomes the title page and hands over to the app`() {
        val window = card(link("title/$NewDexId")).apply { sees("24 chapters"); settle(40) }
        val view = window.activity.window.decorView
        window.fling(Offset(view.width / 2f, view.height * 0.7f), Offset(view.width / 2f, view.height * 0.35f))
        window.settle(40)
        val sent = window.started().single()
        assertEquals(MainActivity::class.java.name, sent.component!!.className)
        assertEquals(Constants.SHORTCUT_MANGA, sent.action)
        assertEquals(idOf(NewDexId), sent.getLongExtra(Constants.MANGA_EXTRA, 0))
        assertFalse("The card stays until the app covers it", window.activity.isFinishing)
        window.leave()
        assertTrue(window.activity.isFinishing)
        val main = Window.open(MainActivity::class.java, sent).apply { settle(30) }
        assertEquals(idOf(NewDexId), (main.navigator().lastItem as MangaScreen).mangaId)
    }

    private fun idOf(dex: String) = number("SELECT _id FROM mangas WHERE url = '/manga/$dex' LIMIT 1")

    @Test
    fun `the opened page keeps the cards cover while the larger image is unavailable`() {
        CoverEye.paint()
        SampleDex.cover = app.art.cover(EyeTitle, SampleTitles[EyeTitle].title)
        val fresh = "0a1b2c3d-1111-4a4a-8b8b-000000000057"
        SampleDex.known += fresh
        val card = card(link("title/$fresh")).apply { sees("24 chapters"); settle(24) }
        assertNotNull("cover on the link card", CoverEye(card).frame())
        SampleDex.waits = "/covers/"
        assertTrue(card.tap(NewTitle))
        card.settle(40)
        val sent = card.started().single()
        card.leave()
        app.imageLoader.memoryCache?.clear()
        app.imageLoader.diskCache?.clear()
        val main = Window.open(MainActivity::class.java, sent)
        main.await("the title page") { main.navigator().lastItem is MangaScreen }
        main.settle(8)
        assertNotNull("cover after handoff without another download", CoverEye(main).frame())
    }

    @Test
    fun `the cover and the title open the page too`() {
        listOf(NewTitle, "cover").forEach { what ->
            card(link("title/$NewDexId")).apply {
                sees("24 chapters"); settle(20)
                assertTrue(what, if (what == "cover") tapStart(NewTitle) else tap(what))
                settle(40)
                assertEquals(what, 1, started().size)
                close()
            }
        }
    }

    @Test
    fun `Read opens the reader over the title page`() {
        val window = card(link("title/$NewDexId")).apply { sees("Read Chapter 1"); settle(10) }
        val before = counts()
        assertTrue(window.tapStart("Read"))
        val sent = window.started()
        assertEquals(listOf(MainActivity::class.java.name, ReaderActivity::class.java.name), sent.map { it.component!!.className })
        assertEquals(idOf(NewDexId), sent[0].getLongExtra(Constants.MANGA_EXTRA, 0))
        assertEquals(idOf(NewDexId), sent[1].getLongExtra("manga", 0))
        assertEquals(chapter(1), sent[1].getLongExtra("chapter", 0))
        assertEquals(before, counts())
        window.leave()
        assertTrue(window.activity.isFinishing)
    }

    private fun chapter(number: Int) = number("SELECT _id FROM chapters WHERE url = '/chapter/${newChapter(number)}' LIMIT 1")

    @Test
    fun `a chapter link names its chapter and opens it`() {
        val window = card(link("chapter/${newChapter(5)}")).apply { sees("Read Chapter 5"); sees(NewTitle) }
        window.tapStart("Read")
        assertEquals(chapter(5), window.started().last().getLongExtra("chapter", 0))
    }

    @Test
    fun `links of the four trackers find their title inside the card`() {
        val dex = "0001183c-2089-48e9-96b7-d48db5f1a611"
        SampleDex.known += dex
        listOf(
            link("manga/38734", "anilist.co"), link("manga/8734", "myanimelist.net"),
            link("series/${6521.toBigInteger().toString(36)}", "www.mangaupdates.com"), link("10584", "mangabaka.org"),
        ).forEach { card(it).apply { sees(NewTitle); assertEquals(emptyList<Intent>(), started()); close() } }
        card(link("manga/999999999", "anilist.co")).apply { sees("AniList"); sees("Try again"); sees("Open in browser") }
    }

    /** What shows at the left, right and lower edge of the window and in its lower corners, under a card that covers [from] of it. */
    private fun Window.edges(from: Float): Set<Boolean> {
        val picture = shot()
        fun other(x: Int, y: Int) = picture.getPixel(x, y).let { android.graphics.Color.red(it) - android.graphics.Color.green(it) > 60 }
        val right = picture.width - 1
        val bottom = picture.height - 1
        val seen = ((picture.height * from).toInt()..bottom step 5).flatMap { listOf(other(0, it), other(right, it)) } +
            (0..right step 5).map { other(it, bottom) } + other(0, bottom) + other(right, bottom)
        assertTrue("The other app shows above the card", other(picture.width / 2, 4))
        picture.recycle()
        return seen.toSet()
    }

    @Test
    fun `on an upright phone the card is one with the screen's edges, at rest and on every way`() {
        listOf(Room.Phone, Room.PhoneButtons).forEach { room ->
            Window.configure(Look.Light, room)
            card(link("title/$DexId")).run {
                behind = { it.drawColor(0xFFFF00FF.toInt()) }
                sees("97 of 112 read")
                settle(40)
                val card = nodes().first { it.config.getOrNull(SemanticsProperties.PaneTitle) != null }.boundsInWindow
                val view = activity.window.decorView
                assertEquals("left", 0f, card.left, 0.5f)
                assertEquals("right", view.width.toFloat(), card.right, 0.5f)
                assertEquals("bottom", view.height.toFloat(), card.bottom, 0.5f)
                val button = bounds("Library")
                assertEquals("The gesture bar and one small space", (room.gestures + 12) * density, view.height - button.bottom, 2 * density)
                val top = card.top / view.height
                assertEquals("$room at rest", setOf(false), edges(top + 0.06f))
                val start = Offset(view.width / 2f, card.top + 12 * density)
                val half = Offset(start.x, start.y - card.top / 2)
                drag(start, half, lift = false)
                hold(half)
                assertEquals("$room half way up", setOf(false), edges(top / 2 + 0.06f))
                val low = Offset(start.x, start.y + 120 * density)
                (1..6).forEach { touch(android.view.MotionEvent.ACTION_MOVE, listOf(half + (low - half) * (it / 6f))) }
                hold(low)
                assertEquals("$room pulled down", setOf(false), edges(top + 0.06f + 120 * density / view.height))
                lift(low)
                close()
            }
        }
    }

    @Test
    fun `the reading line has one kind of digits in right to left`() {
        val locale = java.util.Locale.getDefault()
        org.robolectric.RuntimeEnvironment.setQualifiers("+ar-ldrtl")
        try {
            card(link("title/$DexId")).sees("97 of 112")
        } finally {
            java.util.Locale.setDefault(locale)
        }
    }

    @Test
    fun `gallery links open the same card`() {
        Injekt.get<ExhPreferences>().isHentaiEnabled().set(true)
        app.installSources(listOf(app.gallerySource()))
        val window = card(link("g/1234567/0123456789/", "e-hentai.org")).apply { sees("Studies of Harbour Light"); sees("1 chapter"); sees("Read Chapter 1") }
        assertFalse(window.activity.isFinishing)
        assertEquals(emptyList<Intent>(), window.started())
    }

    @Test
    fun `without motion the card fades and still becomes the page`() {
        val speed = android.provider.Settings.Global.ANIMATOR_DURATION_SCALE
        android.provider.Settings.Global.putFloat(app.contentResolver, speed, 0f)
        try {
            val window = card(link("title/$NewDexId")).apply { sees("24 chapters"); settle(20) }
            window.tapStart(NewTitle)
            window.settle(20)
            assertEquals(1, window.started().size)
        } finally {
            android.provider.Settings.Global.putFloat(app.contentResolver, speed, 1f)
        }
    }

    @Test
    fun `every reason stands in plain words with a way on`() {
        fun reads(intent: Intent, word: String) = card(intent).run {
            sees("Try again"); sees("Open in browser")
            println("NOTE reason ${words().filter { it.length > 20 }}")
            assertTrue("$word in ${words()}", shows(word))
            close()
        }
        reads(link("title/0a1b2c3d-1111-4a4a-8b8b-000000000099"), "doesn't have this title")
        reads(link("chapter/${newChapter(77)}"), "doesn't have this title")
        SampleDex.fails = 0
        reads(link("title/0a1b2c3d-1111-4a4a-8b8b-000000000098"), "")
        SampleDex.fails = 500
        reads(link("title/0a1b2c3d-1111-4a4a-8b8b-000000000097"), "")
        app.installSources()
        reads(link("title/$NewDexId"), "mangadex.org")
    }

    @Test
    fun `Try again asks once more`() {
        SampleDex.fails = 0
        val window = card(link("title/$NewDexId")).apply { sees("Try again") }
        SampleDex.fails = null
        window.tap("Try again")
        window.sees(NewTitle)
    }

    @Test
    fun `Open in browser never comes back to Tsuzuki`() {
        app.installSources()
        val window = card(link("title/$NewDexId")).apply { sees("Open in browser") }
        window.tap("Open in browser")
        val sent = window.started().single()
        assertEquals(Intent.ACTION_CHOOSER, sent.action)
        assertNotNull(sent.getParcelableArrayExtra(Intent.EXTRA_EXCLUDE_COMPONENTS)?.single())
        assertTrue(window.gone())
    }

    @Test
    fun `of two links the last one counts`() {
        val first = "0a1b2c3d-1111-4a4a-8b8b-000000000050"
        SampleDex.known += first
        SampleDex.waits = "/manga/$first"
        val window = card(link("title/$first")).apply { settle(5) }
        window.receive(link("title/$DexId"))
        SampleDex.waits = null
        window.sees("The Cartographer's Apprentice")
        window.settle(30)
        assertFalse(window.shows(NewTitle))
    }

    @Test
    fun `a link that comes while the card leaves brings it back`() {
        val window = card(link("title/$NewDexId")).apply { sees("24 chapters"); settle(20) }
        window.tapSheetAway()
        repeat(4) { window.frame() }
        window.receive(link("title/$DexId"))
        window.sees("The Cartographer's Apprentice")
        assertFalse(window.gone())
    }

    @Test
    fun `a card whose process ended comes back with its link`() {
        val window = card(link("title/$NewDexId")).apply { sees("24 chapters") }
        val again = window.restoredAfterDeath().apply { asHeard = true }
        again.sees(NewTitle)
        assertEquals(emptyList<Intent>(), again.started())
    }

    @Test
    fun `the library button adds and nothing else does`() {
        val window = card(link("title/$NewDexId")).apply { sees("24 chapters"); settle(10) }
        val id = idOf(NewDexId)
        assertEquals(0L, count("mangas WHERE _id = $id AND favorite = 1"))
        assertTrue(window.tap("Library"))
        window.settle(20)
        println("NOTE after library ${window.words()}")
        if (count("mangas WHERE _id = $id AND favorite = 1") == 0L) {
            window.inDialog = true
            println("NOTE dialog ${window.words()}")
            assertTrue(window.tap("Reading"))
            assertTrue(window.tap("OK") || window.tap("Add") || window.tap("Done"))
            window.settle(20)
        }
        assertEquals(1L, count("mangas WHERE _id = $id AND favorite = 1"))
    }

    @Test
    fun `a locked app shows and asks nothing before it is open`() {
        shadowOf(app.getSystemService(android.app.KeyguardManager::class.java)).setIsDeviceSecure(true)
        org.robolectric.shadow.api.Shadow.extract<org.robolectric.shadows.ShadowBiometricManager>(app.getSystemService(android.hardware.biometrics.BiometricManager::class.java)).setCanAuthenticate(true)
        val security = Injekt.get<SecurityPreferences>()
        security.useAuthenticator().set(true)
        SecureActivityDelegate.requireUnlock = true
        val window = card(link("title/$NewDexId")).apply { settle(20) }
        assertTrue("The phone can lock", security.useAuthenticator().get())
        assertEquals(emptyList<String>(), SampleDex.asked)
        assertFalse(window.shows("Loading"))
        assertFalse(window.shows(NewTitle))
        assertNull("Not even the row of the title is made", numberOrNull("SELECT _id FROM mangas WHERE url = '/manga/$NewDexId'"))
        SecureActivityDelegate.unlock()
        window.leave()
        window.comeBack()
        window.sees(NewTitle)
    }

    @Test
    fun `secure screen holds for the card`() {
        fun secure(window: Window) = window.activity.window.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_SECURE != 0
        val mode = Injekt.get<SecurityPreferences>().secureScreen()
        val incognito = Injekt.get<eu.kanade.domain.base.BasePreferences>().incognitoMode()
        mode.set(SecurityPreferences.SecureScreenMode.INCOGNITO)
        val window = card(link("title/$NewDexId")).apply { settle(5) }
        assertFalse(secure(window))
        incognito.set(true)
        window.settle(5)
        assertTrue(secure(window))
        mode.set(SecurityPreferences.SecureScreenMode.NEVER)
        window.settle(5)
        assertFalse(secure(window))
        mode.set(SecurityPreferences.SecureScreenMode.ALWAYS)
        incognito.set(false)
        assertTrue(secure(card(link("title/$DexId")).apply { settle(5) }))
    }
}
