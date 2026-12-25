package dev.errnolink.tsuzuki.polish

import android.graphics.Bitmap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.LayoutCoordinates
import eu.kanade.tachiyomi.ui.home.HomeScreen
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import eu.kanade.tachiyomi.ui.setting.SettingsScreen
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** While one page gives way to another there is a page in every frame. */
class PageFrameTest : RenderScenes() {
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

    /** Runs [count] frames; how far the neighbour of the tile is from its place in each. */
    private fun CoverEye.ways(count: Int, neighbour: LayoutCoordinates, home: Float): List<Float> = List(count) {
        frame()
        if (neighbour.isAttached) neighbour.left() - home else 0f
    }

    private fun CoverEye.neighbour(): LayoutCoordinates =
        window.nodes().last { node -> node.label().any { "Wavelength" in it } }.layoutInfo.coordinates

    private fun LayoutCoordinates.left() = localToWindow(Offset.Zero).x

    /** How many colours stand in the middle of the picture: a page that is not there leaves one. */
    private fun colours(shot: Bitmap): Int {
        val seen = HashSet<Int>()
        for (y in shot.height / 5 until shot.height * 4 / 5 step 9) for (x in 0 until shot.width step 9) seen += shot.getPixel(x, y)
        return seen.size
    }

    @Test
    fun `the page underneath stays on the screen when another slides over it`() {
        val eye = library()
        val neighbour = eye.neighbour()
        val home = neighbour.left()
        val width = eye.window.activity.window.decorView.width
        val colours = mutableListOf<Int>()
        eye.each = { colours += colours(it) }
        eye.window.navigator().push(SettingsScreen())
        val open = eye.ways(40, neighbour, home)
        eye.window.navigator().pop()
        val ways = open + eye.ways(40, neighbour, home)
        assertTrue("it makes way to the left only: $ways", ways.max() <= 1f && ways.min() >= -0.3f * width)
        assertTrue("it did make way: $ways", ways.min() < -0.1f * width)
        assertEquals("it is back", 0f, ways.last(), 1f)
        assertTrue("a frame with nothing on it: $colours", colours.min() > 20)
    }

    @Test
    fun `the page underneath stays where it is when a title opens over it`() {
        val eye = library()
        val neighbour = eye.neighbour()
        val home = neighbour.left()
        eye.tap(eye.seen!!.center)
        val open = eye.ways(50, neighbour, home)
        assertTrue(eye.window.navigator().lastItem is MangaScreen)
        eye.window.navigator().pop()
        val ways = open + eye.ways(50, neighbour, home)
        assertTrue("$ways", ways.all { it == 0f })
    }
}
