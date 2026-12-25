package dev.errnolink.tsuzuki.ui.reader

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import dev.errnolink.tsuzuki.ui.reader.stage.PageReturn
import dev.errnolink.tsuzuki.ui.reader.stage.StageChapters
import dev.errnolink.tsuzuki.ui.reader.stage.StagePinch
import dev.errnolink.tsuzuki.ui.reader.stage.StripOverscan
import dev.errnolink.tsuzuki.ui.reader.stage.afterJump
import dev.errnolink.tsuzuki.ui.reader.stage.afterReading
import dev.errnolink.tsuzuki.ui.reader.stage.chapterSteps
import dev.errnolink.tsuzuki.ui.reader.stage.fittedPose
import dev.errnolink.tsuzuki.ui.reader.stage.heldPlace
import dev.errnolink.tsuzuki.ui.reader.stage.place
import dev.errnolink.tsuzuki.ui.reader.stage.pushedInPose
import dev.errnolink.tsuzuki.ui.reader.stage.rowPlaces
import dev.errnolink.tsuzuki.ui.reader.stage.stageFraction
import dev.errnolink.tsuzuki.ui.reader.stage.stagePageAt
import dev.errnolink.tsuzuki.ui.reader.stage.stagePinch
import dev.errnolink.tsuzuki.ui.reader.stage.stagePinchProgress
import dev.errnolink.tsuzuki.ui.reader.stage.stageTapTarget
import dev.errnolink.tsuzuki.ui.reader.stage.stripPose
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ReaderStageLogicTest {
    private val viewport = Size(400f, 900f)
    private val area = Rect(0f, 100f, 400f, 700f)
    private val pages = listOf(Rect(0f, 160f, 400f, 740f), Rect(0f, 0f, 400f, 900f), Rect(80f, 0f, 320f, 900f), Rect(0f, 40f, 400f, 500f))

    @Test
    fun `opening the controls pushes a page in around its own middle`() {
        pages.forEach { drawn ->
            val stands = pushedInPose(viewport, drawn).place(drawn, viewport)
            assertEquals(drawn.center.x, stands.center.x, 0.01f, "$drawn moved aside")
            assertEquals(drawn.center.y, stands.center.y, 0.01f, "$drawn moved up or down")
            val share = stands.width / drawn.width
            assertTrue(share in 0.85f..0.9f, "a small push in, not $share")
            assertEquals(share, stands.height / drawn.height, 0.001f)
        }
    }

    @Test
    fun `a strip is pushed in around the middle of the screen and still covers its height`() {
        val pose = stripPose(viewport)
        assertTrue(pose.scale in 0.85f..0.9f)
        val spare = viewport.height * StripOverscan
        val stands = pose.place(Rect(0f, -spare, viewport.width, viewport.height + spare), viewport)
        assertEquals(0f, stands.top, 0.1f)
        assertEquals(viewport.height, stands.bottom, 0.1f)
        assertEquals(viewport.width / 2f, stands.center.x, 0.01f)
    }

    @Test
    fun `a page lands whole above a card`() {
        pages.forEach { drawn ->
            val stands = fittedPose(viewport, area, drawn).place(drawn, viewport)
            assertTrue(stands.top >= 99.9f && stands.bottom <= 700.1f, "$drawn stands at $stands")
            assertEquals(200f, stands.center.x, 0.1f)
            assertTrue(stands.width <= viewport.width * 0.841f, "room for the neighbours")
        }
        assertEquals(1f, fittedPose(Size.Zero, area, Rect.Zero).scale)
    }

    @Test
    fun `the buttons follow the slider, and stop at both ends of a title`() {
        fun around(previous: Boolean, next: Boolean) = StageChapters(null, null, previous, next, {}, {})
        val (left, right) = chapterSteps(around(previous = false, next = true), rtl = false)
        assertEquals(listOf(false, false, true, true), listOf(left.isNext, left.enabled, right.isNext, right.enabled))
        val (leftInRtl, rightInRtl) = chapterSteps(around(previous = false, next = true), rtl = true)
        assertEquals(listOf(true, true, false, false), listOf(leftInRtl.isNext, leftInRtl.enabled, rightInRtl.isNext, rightInRtl.enabled))
        val (last, _) = chapterSteps(around(previous = true, next = false), rtl = true)
        assertEquals(listOf(true, false), listOf(last.isNext, last.enabled))
    }

    @Test
    fun `a button does what its name says in both directions`() {
        listOf(false, true).forEach { rtl ->
            val went = mutableListOf<String>()
            val (left, right) = chapterSteps(StageChapters(null, null, true, true, { went += "previous" }, { went += "next" }), rtl)
            left.go()
            right.go()
            assertEquals(if (rtl) listOf("next", "previous") else listOf("previous", "next"), went)
        }
    }

    private fun row(chapters: Float = 0f, settings: Float = 0f, held: Float = 0f, hasChapters: Boolean = true) =
        rowPlaces(388f, side = 56f, gap = 8f, grow = 20f, give = 8f, hasChapters = hasChapters, chapters = chapters, settings = settings, held = held)

    @Test
    fun `a pressed button widens, the rest gives way and nothing overlaps`() {
        assertEquals(listOf(56f, 260f, 56f), row().let { listOf(it.chapters.width, it.pill.width, it.settings.width) })
        assertEquals(listOf(76f, 248f, 48f), row(chapters = 1f).let { listOf(it.chapters.width, it.pill.width, it.settings.width) })
        assertEquals(listOf(48f, 248f, 76f), row(settings = 1f).let { listOf(it.chapters.width, it.pill.width, it.settings.width) })
        listOf(0f, 0.3f, 1f, 1.1f).forEach { press ->
            val places = row(chapters = press)
            assertEquals(0f, places.chapters.left)
            assertEquals(8f, places.pill.left - places.chapters.right, 0.01f)
            assertEquals(8f, places.settings.left - places.pill.right, 0.01f)
            assertEquals(388f, places.settings.right)
        }
    }

    @Test
    fun `the pill has the whole row while the slider is held`() {
        listOf(true, false).forEach { hasChapters ->
            val places = row(held = 1f, hasChapters = hasChapters)
            assertEquals(0f to 388f, places.pill.left to places.pill.right)
            assertEquals(0f to 0f, places.chapters.width to places.settings.width)
        }
    }

    @Test
    fun `the page stays under a still finger while the slider grows, and both ends stay in reach`() {
        listOf(0f, 0.2f, 0.5f, 0.9f, 1f).forEach { took ->
            // Wherever the ends of the track are by now.
            listOf(120f to 280f, 90f to 310f, 62f to 338f).forEach { (left, right) -> assertEquals(took, heldPlace(took, 200f, 200f, left, right)) }
            assertEquals(0f, heldPlace(took, 200f, 62f, 62f, 338f), 0.001f)
            assertEquals(1f, heldPlace(took, 200f, 338f, 62f, 338f), 0.001f)
            assertEquals(1f, heldPlace(took, 200f, 400f, 62f, 338f), 0.001f)
            val way = (62..338).map { heldPlace(took, 200f, it.toFloat(), 62f, 338f) }
            assertEquals(way.sorted(), way)
        }
    }

    @Test
    fun `there is a way back after a jump only`() {
        val none: PageReturn? = null
        // Opened in the middle, or turning pages.
        assertNull(none.afterReading(12))
        assertNull(none.afterJump(from = 12, inPage = 0f, to = 13))
        val jumped = none.afterJump(from = 12, inPage = 0.4f, to = 20)
        assertEquals(PageReturn(12, 0.4f, 20), jumped)
        assertEquals(12, jumped.afterReading(20)?.page)
        // Another jump keeps the first place.
        assertEquals(PageReturn(12, 0.4f, 3), jumped.afterJump(from = 20, inPage = 0.1f, to = 3))
    }

    @Test
    fun `the way back goes once he reads on or is there again`() {
        val jumped = PageReturn(12, 0f, 20)
        assertEquals(jumped, jumped.afterReading(21), "a spread and a strip can report the page beside it")
        assertNull(jumped.afterReading(22))
        assertNull(jumped.afterReading(18))
        assertNull(jumped.afterReading(12))
        assertNull(jumped.afterJump(from = 20, inPage = 0f, to = 13))
    }

    @Test
    fun `the progress line fills from the side the book is read from`() {
        assertEquals(0f..0.25f, progressLineSpan(0.25f, rtl = false))
        assertEquals(0.75f..1f, progressLineSpan(0.25f, rtl = true))
    }

    @Test
    fun `the slider never leaves the chapter`() {
        assertEquals(0, stagePageAt(-1f, 24))
        assertEquals(23, stagePageAt(3f, 24))
        assertEquals(0, stagePageAt(1f, 0))
        (1..24).forEach { assertEquals(it - 1, stagePageAt(stageFraction(it, 24), 24)) }
    }

    @Test
    fun `a tap picks the card under it`() {
        val card = Rect(40f, 100f, 360f, 700f)
        assertEquals(listOf(-1, 0, 0, 1), listOf(20f, 41f, 359f, 380f).map { stageTapTarget(it, card) })
    }

    @Test
    fun `a pinch steps back, back again to the chapter, and out to the page`() {
        assertEquals(StagePinch.StepBack, stagePinch(0.7f, open = false))
        assertEquals(StagePinch.None, stagePinch(1.4f, open = false))
        assertEquals(StagePinch.WholeChapter, stagePinch(0.7f, open = true))
        assertEquals(StagePinch.Return, stagePinch(1.4f, open = true))
        assertEquals(StagePinch.None, stagePinch(0.95f, open = true))
        assertEquals(0f, stagePinchProgress(1.2f, open = false))
        assertEquals(1f, stagePinchProgress(0.8f, open = true))
    }
}
