package dev.errnolink.tsuzuki.polish

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import dev.errnolink.tsuzuki.mangabaka.covers.BakaCovers
import dev.errnolink.tsuzuki.mangabaka.covers.BakaFind
import dev.errnolink.tsuzuki.mangabaka.covers.BakaStore
import dev.errnolink.tsuzuki.mangadex.covers.CoverByHand
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import exh.md.MangaDexPreferences
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import mihon.domain.source.interactor.UpdateMangaFromRemote
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.ByteArrayInputStream

/** The way from a title page to its covers and back, and what stays of a cover that was set. */
class CoversOfTitleTest : RenderScenes() {
    @Before
    fun window() = Window.configure(Look.Light)

    @After
    fun forget() { app.forgetDexTitle(); app.forgetBakaTitle() }

    private val name = SampleTitles[DexTitle.toInt() - 1].title
    private val files get() = Injekt.get<CoverCache>()
    private val preferences get() = MangaDexPreferences()
    private fun title(): Manga = runBlocking { Injekt.get<GetManga>().await(DexTitle)!! }
    private fun Window.height() = activity.window.decorView.height.toFloat()
    private fun Window.shows(label: String) = nodes().any { node ->
        val at = node.boundsInWindow
        !at.isEmpty && at.top < height() && at.bottom > 0f && node.label().any { it == label || it.startsWith("$label,") }
    }

    private fun Window.openCover() {
        assertTrue("no cover on the title page", tap(name))
        inDialog = true
        settle(30)
        assertTrue("no lifted cover", shows("Close cover"))
    }

    private fun Window.swipe(from: Float, to: Float) {
        val x = activity.window.decorView.width / 2f
        drag(Offset(x, height() * from), Offset(x, height() * to), steps = 6)
        settle(30)
    }

    private fun Window.back() { (org.robolectric.shadows.ShadowDialog.getLatestDialog() as androidx.activity.ComponentDialog).onBackPressedDispatcher.onBackPressed(); settle(30) }
    private fun Window.closed() = !org.robolectric.shadows.ShadowDialog.getLatestDialog().isShowing

    private fun page(): Window = screen(MangaScreen(DexTitle)).apply { settleImages() }

    /** The buttons go up with the page of covers, so they tell where it stands. */
    private fun Window.full() = bounds("Save").top < height() / 2

    /** The covers on view with this name: the lifted one, a neighbour or a tile. */
    private fun Window.covers(label: String) = nodes().filter { node ->
        val at = node.boundsInWindow
        at.width > 80 * density && at.bottom > 0f && at.top < height() && node.label().any { it == label || it.startsWith("$label,") }
    }

    @Test
    fun `swipes and back take the same steps`() {
        app.dexTitle((1..12).map { dexCover(it) }, null)
        val window = page()
        try {
            window.openCover()
            assertTrue("the next covers look out from below", window.shows("Volume 3") && !window.full())
            window.swipe(0.7f, 0.4f)
            assertTrue("a swipe up shows the covers", window.full())
            window.swipe(0.3f, 0.7f)
            assertFalse("a swipe down lifts the one again", window.full())
            assertFalse(window.closed())
            window.swipe(0.7f, 0.4f)
            assertTrue(window.full())
            window.back()
            assertFalse("so does back", window.full())
            assertFalse(window.closed())
            window.back()
            assertTrue("and then the title page", window.closed())
        } finally {
            window.close()
        }
    }

    @Test
    fun `a swipe down or a tap beside it puts the cover back`() {
        app.dexTitle((1..3).map { dexCover(it) }, null)
        val window = page()
        try {
            window.openCover()
            window.swipe(0.4f, 0.8f)
            assertTrue(window.closed())
            window.inDialog = false
            window.openCover()
            window.tap("Close cover")
            assertTrue(window.closed())
        } finally {
            window.close()
        }
    }

    @Test
    fun `back half way turns the cover round`() {
        val window = page()
        try {
            assertTrue(window.tap(name, settles = false))
            window.inDialog = true
            window.settle(4)
            assertFalse(window.closed())
            window.back()
            assertTrue(window.closed())
            assertNull("its place has it again", dev.errnolink.tsuzuki.ui.details.covers.CoverOrigins.away)
        } finally {
            window.close()
        }
    }

    @Test
    fun `a cover of the grid is lifted instead, is there once, and sideways lies the next`() {
        app.dexTitle((1..12).map { dexCover(it) }, dexCover(1))
        val window = page()
        try {
            window.openCover()
            window.settleImages()
            assertEquals("the lifted cover is not in the grid too", 1, window.covers("Volume 1").size)
            window.swipe(0.7f, 0.4f)
            assertTrue(window.tap("Volume 5"))
            window.settleImages()
            assertFalse(window.full())
            assertEquals(1, window.covers("Volume 5").size)
            assertTrue(window.covers("Volume 5").single().boundsInWindow.top < window.height() * 0.2f)
            val width = window.activity.window.decorView.width.toFloat()
            window.drag(Offset(width * 0.7f, window.height() * 0.4f), Offset(width * 0.3f, window.height() * 0.4f), steps = 5)
            window.settleImages()
            assertTrue("the next one is volume 6", window.covers("Volume 6").first().boundsInWindow.let { width / 2 in it.left..it.right && it.top < window.height() * 0.2f })
        } finally {
            window.close()
        }
    }

    @Test
    fun `without motion every step is there at once`() {
        android.provider.Settings.Global.putFloat(app.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        app.dexTitle((1..12).map { dexCover(it) }, dexCover(1))
        val window = page()
        try {
            window.openCover()
            window.swipe(0.7f, 0.4f)
            assertTrue(window.full())
            assertTrue(window.tap("Volume 5"))
            window.settle(30)
            assertFalse(window.full())
            assertEquals(1, window.covers("Volume 5").size)
            window.back()
            assertTrue(window.closed())
        } finally {
            window.close()
            android.provider.Settings.Global.putFloat(app.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        }
    }

    @Test
    fun `a title without other covers shows no sign of them`() {
        val window = page()
        try {
            window.openCover()
            assertFalse(window.shows("Set as cover"))
            assertFalse(window.shows("Match my chapter"))
            assertTrue(window.shows("Save") && window.shows("Share") && window.shows("Choose image"))
            window.swipe(0.7f, 0.4f)
            assertFalse(window.full())
            assertTrue("the lifted cover stays", window.shows("Close cover"))
        } finally {
            window.close()
        }
    }

    @Test
    fun `holding a button names it and does nothing, and letting go brings it back`() {
        app.dexTitle((1..3).map { dexCover(it) }, dexCover(1))
        val window = page()
        try {
            window.openCover()
            val before = window.bounds("Original")
            val chosen = CoverByHand().chosen(DexTitle)
            window.touch(android.view.MotionEvent.ACTION_DOWN, listOf(before.center))
            // The wait for a hold runs on the real clock, not on the harness's.
            repeat(60) { if (window.bounds("Original").width <= before.width) window.settle(2) }
            window.settle(20)
            assertTrue("it grows", window.bounds("Original").width > before.width * 1.3f)
            assertTrue("the others give way", window.bounds("Save").width < before.width * 0.95f)
            window.lift(before.center)
            window.settle(30)
            assertEquals(before.width, window.bounds("Original").width, 2f)
            assertEquals("a hold is no tap", chosen, CoverByHand().chosen(DexTitle))
            window.press(before.center)
            window.settle(40)
            assertNull("a tap is one", CoverByHand().chosen(DexTitle))
        } finally {
            window.close()
        }
    }

    @Test
    fun `a tap on the lifted cover shows it on the whole screen, and back returns to it`() {
        app.dexTitle((1..3).map { dexCover(it) }, dexCover(1))
        val window = page()
        try {
            window.openCover()
            window.settleImages()
            assertTrue(window.tap("Volume 1"))
            window.settle(30)
            assertTrue("it fills the screen", window.covers("Volume 1").any { it.boundsInWindow.height > window.height() * 0.95f })
            window.back()
            assertFalse(window.closed())
            assertFalse(window.covers("Volume 1").any { it.boundsInWindow.height > window.height() * 0.95f })
            window.back()
            assertTrue(window.closed())
        } finally {
            window.close()
        }
    }

    @Test
    fun `the first tile lets the cover follow, and any other cover ends that`() {
        app.dexTitle((1..3).map { dexCover(it) }, dexCover(3))
        sql("UPDATE chapters SET name = 'Vol.2 Ch.' || CAST(chapter_number AS INTEGER) WHERE manga_id = $DexTitle", "chapters")
        val window = page()
        try {
            window.openCover()
            assertFalse(CoverByHand().follows(title()))
            assertTrue(window.tap("Match my chapter"))
            window.settle(40)
            assertEquals(dexCover(2).url, title().thumbnailUrl)
            assertTrue(preferences.dynamicCovers().get())
            assertTrue(CoverByHand().follows(title()))
            assertFalse("the cover chosen before gave way", files.getCustomCoverFile(DexTitle).exists())
            set(dexCover(1).url)
            assertFalse(CoverByHand().follows(title()))
            assertTrue("other titles go on following", preferences.dynamicCovers().get())
        } finally {
            window.close()
        }
    }

    @Test
    fun `an own cover comes from the phone's photo picker, one picture and no permission`() {
        app.dexTitle((1..3).map { dexCover(it) }, null)
        val window = page()
        try {
            window.openCover()
            assertTrue(window.tap("Choose image"))
            val asked = org.robolectric.Shadows.shadowOf(window.activity).nextStartedActivityForResult
            assertEquals(android.provider.MediaStore.ACTION_PICK_IMAGES, asked.intent.action)
            assertEquals("image/*", asked.intent.type)
            assertNull("it asks for nothing else", org.robolectric.Shadows.shadowOf(window.activity).nextStartedActivityForResult)

            val address = android.net.Uri.parse("content://photos/1")
            org.robolectric.Shadows.shadowOf(app.contentResolver).registerInputStream(address, ByteArrayInputStream(picture))
            org.robolectric.Shadows.shadowOf(window.activity).receiveResult(asked.intent, android.app.Activity.RESULT_OK, android.content.Intent().setData(address))
            repeat(40) { if (!files.getCustomCoverFile(DexTitle).exists()) window.settle(5) }
            assertArrayEquals(picture, files.getCustomCoverFile(DexTitle).readBytes())
            assertNull("it is none of MangaDex", CoverByHand().chosen(DexTitle))
        } finally {
            window.close()
        }
    }

    @Test
    fun `a title MangaDex doesn't have asks once which series it is, and then has its covers`() {
        app.bakaTitle()
        val window = page()
        try {
            assertEquals("the title page itself asks nobody", 0, app.baka.asked.size)
            window.openCover()
            window.settleImages()
            assertTrue(window.shows("Which one is it?"))
            assertFalse("nothing to set yet", window.shows("Set as cover"))
            window.swipe(0.7f, 0.4f)
            // The title page underneath names the writer too, further up.
            val writer = SampleTitles[DexTitle.toInt() - 1].author
            window.press(window.nodes().filter { node -> node.label().any { it == writer } && node.boundsInWindow.top > window.height() * 0.45f }.minBy { it.boundsInWindow.top }.boundsInWindow.center)
            repeat(10) { if (!window.shows("Volume 3")) { Thread.sleep(50); window.settle(5); window.settleImages() } }
            assertTrue("its covers are there", window.shows("Volume 3"))
            assertEquals("and the answer is kept", 1L, BakaStore().answer(DexTitle)!!.series!!.id)
        } finally {
            window.close()
        }
    }

    @Test
    fun `covers of MangaBaka are set like those of MangaDex, and say whose they are`() {
        app.bakaTitle()
        runBlocking { BakaCovers().run { confirm(title(), (find(title()) as BakaFind.Ask).candidates.first()) } }
        val window = page()
        try {
            window.openCover()
            window.settleImages()
            window.swipe(0.7f, 0.4f)
            assertTrue(window.shows("Covers from MangaBaka"))
            assertTrue(window.tap("Volume 5"))
            window.settleImages()
            assertTrue(window.tap("Set as cover"))
            repeat(40) { if (CoverByHand().chosen(DexTitle) == null) window.settle(5) }
            assertEquals("https://images.mangabaka.dev/en-5", CoverByHand().chosen(DexTitle))
            assertArrayEquals(sampleBakaCover("https://images.mangabaka.dev/en-5")!!.readBytes(), files.getCustomCoverFile(DexTitle).readBytes())
            window.settle(30)
            assertTrue("the original comes back as before", window.shows("Original"))
        } finally {
            window.close()
        }
    }

    @Test
    fun `none of these is an answer that can be taken back`() {
        app.bakaTitle()
        runBlocking { BakaCovers().confirm(title(), null) }
        val window = page()
        try {
            window.openCover()
            window.swipe(0.7f, 0.4f)
            assertTrue(window.shows("No other covers"))
            assertEquals(0, app.baka.asked.size)
            assertTrue(window.tap("Search again"))
            window.settleImages()
            assertTrue(window.shows("Which one is it?"))
        } finally {
            window.close()
        }
    }

    @Test
    fun `a title MangaDex has asks nobody else`() {
        app.bakaTitle()
        app.dexTitle((1..3).map { dexCover(it) }, null)
        val window = page()
        try {
            window.openCover()
            window.settleImages()
            assertFalse(window.shows("Covers from MangaBaka"))
            assertEquals(0, app.baka.asked.size)
        } finally {
            window.close()
        }
    }

    // What stays of a cover that was set.

    private val picture = byteArrayOf(1, 2, 3, 4)
    private fun refresh(remoteCover: String) = runBlocking {
        val source = mockk<HttpSource>(relaxed = true) {
            every { id } returns title().source
            coEvery { getMangaUpdate(any(), any(), any(), any()) } answers {
                val asked = firstArg<SManga>()
                SMangaUpdate(SManga.create().apply { url = asked.url; title = asked.title; thumbnail_url = remoteCover; initialized = true }, secondArg<List<SChapter>>())
            }
        }
        Injekt.get<UpdateMangaFromRemote>()(source, title(), fetchDetails = true, fetchChapters = false, manualFetch = true).getOrThrow()
    }

    private fun set(url: String? = dexCover(2).url) = runBlocking { CoverByHand().set(title(), ByteArrayInputStream(picture), url) }

    @Test
    fun `a cover that was set is there at once and survives a refresh`() {
        app.dexTitle((1..3).map { dexCover(it) }, null)
        val before = title().coverLastModified
        set()
        assertTrue("the library hears of it", title().coverLastModified > before)
        assertEquals(dexCover(2).url, CoverByHand().chosen(DexTitle))
        refresh("https://site.invalid/new.jpg")
        assertEquals("https://site.invalid/new.jpg", title().ogThumbnailUrl)
        assertArrayEquals(picture, files.getCustomCoverFile(DexTitle).readBytes())
        assertEquals(dexCover(2).url, CoverByHand().chosen(DexTitle))
        assertTrue(CoverByHand().changed(title()))
    }

    @Test
    fun `a picture of one's own is no cover of MangaDex`() {
        app.dexTitle((1..3).map { dexCover(it) }, null)
        set()
        set(url = null)
        assertNull(CoverByHand().chosen(DexTitle))
        set()
        // The reader and the title page's editor replace the file without the gallery.
        files.setCustomCoverToCache(title(), ByteArrayInputStream(picture + 5))
        assertNull(CoverByHand().chosen(DexTitle))
    }

    @Test
    fun `the original survives a refresh too, also while covers follow their chapters`() {
        app.dexTitle((1..3).map { dexCover(it) }, null)
        sql("UPDATE chapters SET name = 'Vol.2 Ch.' || CAST(chapter_number AS INTEGER) WHERE manga_id = $DexTitle", "chapters")
        val original = title().ogThumbnailUrl!!
        runBlocking {
            CoverByHand().follow(title())
            assertEquals(dexCover(2).url, title().thumbnailUrl)
            set(dexCover(3).url)
            CoverByHand().restore(title())
        }
        assertFalse(files.getCustomCoverFile(DexTitle).exists())
        assertEquals(original, title().thumbnailUrl)
        assertFalse(CoverByHand().changed(title()))
        refresh(original)
        assertEquals(original, title().thumbnailUrl)
        // Reading on doesn't move it: the original was chosen by hand.
        assertFalse(CoverByHand().follows(title()))
        runBlocking { exh.md.handlers.MangaDexDynamicCovers.shared.followNow(DexTitle) }
        assertEquals(original, title().thumbnailUrl)
        // The switch lets go of it.
        runBlocking { CoverByHand().follow(title()) }
        assertEquals(dexCover(2).url, title().thumbnailUrl)
    }
}
