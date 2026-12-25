package dev.errnolink.tsuzuki.polish

import androidx.compose.ui.geometry.Rect
import eu.kanade.tachiyomi.ui.home.HomeScreen
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** A title's cover is in every frame while its page opens and while it goes back into the tile. */
class TitleCoverFrameTest : RenderScenes() {
    @Before
    fun start() {
        Window.configure(Look.Light)
        CoverEye.paint()
    }

    @After
    fun reset() {
        Window.closeAll()
    }

    private fun library() = CoverEye(tab(HomeScreen.Tab.Library()).apply { settleImages() }).also { assertNotNull("the tile", it.frame()) }

    private fun assertInEvery(what: String, frames: List<Rect?>) =
        assertEquals("$what, frames without the cover", emptyList<Int>(), frames.indices.filter { frames[it] == null })

    @Test
    fun `the cover is there from the tap to the open page`() {
        val eye = library()
        eye.tap(eye.seen!!.center)
        assertInEvery("opening", eye.frames(60))
        assertTrue(eye.window.navigator().lastItem is MangaScreen)
    }

    @Test
    fun `the cover is there when it lands in its tile`() {
        val eye = library()
        val tile = eye.seen!!
        eye.tap(tile.center)
        eye.frames(60)
        eye.window.navigator().pop()
        val close = eye.frames(60)
        assertInEvery("closing", close)
        assertEquals(tile, close.last())
    }
}
