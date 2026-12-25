package dev.errnolink.tsuzuki.polish

import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.abs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** In the light the open search field and its × stand on the tone of the rows, with an edge; in the dark they stay glass alone. */
class SearchLightTest : RenderScenes() {
    @Before
    fun start() {
        lendPhoneParts()
    }

    @After
    fun reset() {
        Window.closeAll()
        takePhonePartsBack()
    }

    private fun apart(a: Int, b: Int) =
        maxOf(abs(Color.red(a) - Color.red(b)), abs(Color.green(a) - Color.green(b)), abs(Color.blue(a) - Color.blue(b)))

    /** Down through the field, right of its words: the page, the strongest step at the edge, the ground. */
    private class Cut(val page: Int, val edge: Int, val ground: Int)

    private fun Window.cut(): Cut {
        val field = checkNotNull(searchField()) { "No search field" }.boundsInWindow
        val shot: Bitmap = shot()
        val x = (field.right - field.width / 8).toInt()
        val middle = field.center.y.toInt()
        val page = shot.getPixel(2, middle)
        val ground = shot.getPixel(x, middle)
        val edge = (0..middle).map { shot.getPixel(x, it) }.maxByOrNull { apart(it, page) }!!
        return Cut(page, edge, ground).also { shot.recycle() }
    }

    private fun open(look: Look): Window {
        Window.configure(look)
        return settings().apply { check(tap("Search")); settle(40) }
    }

    @Test
    fun `the open field stands out from a light page`() {
        val cut = open(Look.Light).cut()
        assertTrue("ground against page: ${apart(cut.ground, cut.page)}", apart(cut.ground, cut.page) >= 8)
        assertTrue("edge against page: ${apart(cut.edge, cut.page)}", apart(cut.edge, cut.page) >= 24)
        assertTrue("edge against ground: ${apart(cut.edge, cut.ground)}", apart(cut.edge, cut.ground) >= 16)
    }

    @Test
    fun `nothing of it is left once the field is closed`() {
        Window.configure(Look.Light)
        val window = settings()
        val before = window.shot()
        check(window.tap("Search"))
        window.settle(40)
        CoverEye(window).backDone()
        window.settle(60)
        val after = window.shot()
        val spots = (0 until before.width step 6).flatMap { x -> (0 until before.height / 8 step 6).map { y -> x to y } }
        assertEquals(0, spots.count { (x, y) -> apart(before.getPixel(x, y), after.getPixel(x, y)) > 4 })
    }

    @Test
    fun `the dark field keeps its glass`() {
        val window = open(Look.Dark)
        val row = window.nodes().first { "Appearance" in it.label() }.boundsInWindow
        val shot = window.shot()
        val tone = shot.getPixel(shot.width * 3 / 4, row.center.y.toInt())
        shot.recycle()
        val ground = window.cut().ground
        assertTrue("the field has the tone of the rows: ${apart(ground, tone)}", apart(ground, tone) >= 8)
    }
}
