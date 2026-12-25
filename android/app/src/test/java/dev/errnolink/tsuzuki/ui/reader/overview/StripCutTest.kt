package dev.errnolink.tsuzuki.ui.reader.overview

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import dev.errnolink.tsuzuki.ui.reader.resolveSplitInPageFraction
import dev.errnolink.tsuzuki.ui.reader.resolveSplitSubPageTarget
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

/** A strip of images of any height, cut into screens. Screen 1000 high, gap 20. */
class StripCutTest {
    private fun cut(vararg heights: Float) = StripCut.of(heights.size, 20f, 1000f, 1450f) { heights[it] }
    private fun StripCut.assertCovers() {
        assertEquals(0f, tiles.first())
        for (i in 1..tiles.lastIndex) assertTrue(tiles[i] - tiles[i - 1] <= 1000.5f, "nothing is left out between tile ${i - 1} and $i")
        assertTrue(tiles.last() + 1000f >= total - 21f)
    }

    @Test
    fun `tiles are screens, over images of very different heights`() {
        val cut = cut(300f, 5200f, 90f, 1400f)
        assertEquals(7050f, cut.total)
        assertEquals((0..7).map { it * 1000f }, cut.tiles.toList())
        assertEquals(50f, cut.tileHeight(7), "the last one is as short as what is left")
        assertEquals(StripSpot(1, 680f / 5200f), cut.spotAt(1000f))
        // One tile over a border between two images.
        assertEquals(0, cut.pageAt(cut.tiles[0]))
        assertEquals(1, cut.pageAt(cut.tiles[0] + 999f))
        cut.assertCovers()
    }

    @Test
    fun `every place has one name and comes back from it`() {
        val cut = cut(300f, 5200f, 90f, 1400f)
        for (y in 0..7049 step 7) assertEquals(y.toFloat(), cut.yOf(cut.spotAt(y.toFloat())), 0.01f)
    }

    @Test
    fun `a height that arrives below changes nothing above`() {
        val cut = cut(2000f, 2000f, 0f, 2000f)
        val next = cut.recut({ floatArrayOf(2000f, 2000f, 6000f, 2000f)[it] }, 3, 3)
        assertEquals(3, next.kept)
        assertEquals(cut.tiles.take(5), next.cut.tiles.take(5))
        assertEquals(6000f, next.cut.heights[2])
        next.cut.assertCovers()
    }

    @Test
    fun `a height that arrives above leaves the first tile in view on its place`() {
        val cut = cut(0f, 0f, 0f, 3000f, 3000f, 3000f)
        val keep = 9
        val spot = cut.spotAt(cut.tiles[keep])
        val next = cut.recut({ floatArrayOf(0f, 4000f, 0f, 3000f, 3000f, 3000f)[it] }, keep, 3)
        assertEquals(spot, next.cut.spotAt(next.cut.tiles[next.kept]).let { it.copy(share = if (abs(it.share - spot.share) < 1e-4f) spot.share else it.share) })
        assertEquals(0, next.kept % 3, "and in the first column")
        assertEquals(cut.tiles.toList(), next.cut.tiles.toList(), "pages nobody knows make up for it")
    }

    @Test
    fun `without a guess left above, the tiles there move closer and nothing is lost`() {
        val cut = cut(2000f, 0f, 3000f, 3000f, 3000f)
        val spot = cut.spotAt(cut.tiles[6])
        val next = cut.recut({ floatArrayOf(2000f, 4400f, 3000f, 3000f, 3000f)[it] }, 6, 3)
        val now = next.cut.spotAt(next.cut.tiles[next.kept])
        assertEquals(spot.page, now.page)
        assertEquals(spot.share, now.share, 1e-3f)
        assertEquals(0, next.kept % 3)
        next.cut.assertCovers()
    }

    @Test
    fun `a height that arrives inside the view keeps the page and the share of it`() {
        val cut = cut(0f, 0f, 0f, 0f)
        val spot = cut.spotAt(cut.tiles[3])
        val next = cut.recut({ if (it == spot.page) 9000f else 0f }, 3, 3)
        val now = next.cut.spotAt(next.cut.tiles[next.kept])
        assertEquals(spot.page, now.page)
        assertEquals(spot.share, now.share, 1e-3f)
        next.cut.assertCovers()
    }

    @Test
    fun `the reader finds the place again, in one piece and in slices`() {
        for (parts in listOf(floatArrayOf(), floatArrayOf(5.2f), floatArrayOf(1.7f, 1.7f, 1.8f))) for (inside in 0..5210 step 13) {
            val share = shareForReader(inside.toFloat(), 5200f, 20f, parts)
            assertEquals(inside.toFloat(), insideFromReader(share, 5200f, 20f, parts), 1f, "${parts.toList()} $inside")
            if (parts.size < 2) continue
            // What the strip itself makes of that share.
            val to = resolveSplitSubPageTarget(share, 3)
            val slice = parts[to.chunkIndex] * 1000f + if (to.chunkIndex == 2) 20f else 0f
            assertEquals(inside.toFloat(), parts.take(to.chunkIndex).sum() * 1000f + to.chunkFraction * slice, 2f)
            assertEquals(share, resolveSplitInPageFraction(to.chunkIndex, 3, to.chunkFraction), 1.1e-3f)
        }
    }

    // The two views, on a phone of 400 by 1000.
    private val measure = StripMeasure(400f, 1000f, 0f, 400f, 20f, Color.White)
    private val room = OverviewRoom(Size(400f, 1000f), 16f, 368f, 100f, 90f, 3, 10f, 14f)
    private fun state(cut: StripCut = cut(300f, 5200f, 90f, 9400f, 3000f), here: Float = 8200f) = StripOverviewState(cut, measure, room, here)

    @Test
    fun `it opens where the reader stands`() {
        val state = state()
        val tile = state.tile(8)
        assertTrue(tile.top >= 100f && tile.bottom <= 910f, "$tile")
        assertEquals(8, state.tileUnder(tile.center))
    }

    @Test
    fun `the point under the fingers stays under them, in and out again`() = runBlocking {
        val state = state()
        val at = Offset(state.tile(7).center.x, state.tile(7).top + 60f)
        val y = state.cut.tiles[7] + 60f / state.gridScale
        state.aim(at)
        for (t in listOf(0f, 0.3f, 0.7f, 1f)) {
            state.zoom.snapTo(t)
            val pose = state.stripPose()
            assertEquals(at.y, pose.zero + y * pose.scale, 1f, "zoom $t")
            assertEquals(state.growing(7).top, pose.zero + state.cut.tiles[7] * pose.scale, 0.5f, "both layers lie on each other at $t")
        }
        // Scrolled on in the strip, the grid comes back at the new place.
        state.scrollBy(3000f)
        val place = (at.y - state.stripPose().zero) / state.stripScale
        state.aim(at)
        state.zoom.snapTo(0f)
        val tile = state.cut.tileAt(place)
        val rect = state.tile(tile)
        assertEquals(at.y, rect.top + (place - state.cut.tiles[tile]) * state.gridScale, 1f)
    }

    @Test
    fun `late heights move neither view`() = runBlocking {
        val heights = floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f, 2500f, 2500f, 2500f, 2500f)
        val state = state(cut(*heights), here = 10_000f)
        val first = state.shownTiles().first
        val spot = state.cut.spotAt(state.cut.tiles[first])
        val top = state.tile(first).top
        heights[1] = 3300f
        heights[4] = 700f
        state.learn { heights[it] }
        assertEquals(top, state.tile(state.shownTiles().first).top, 0.5f)
        assertEquals(spot.page, state.cut.spotAt(state.cut.tiles[state.shownTiles().first]).page)

        state.aim(Offset(200f, 500f))
        state.zoom.snapTo(1f)
        val line = state.shownStrip().start
        val seen = state.cut.spotAt(line)
        heights[2] = 5000f
        state.learn { heights[it] }
        val now = state.cut.spotAt(state.shownStrip().start)
        assertEquals(seen.page, now.page)
        assertEquals(seen.share, now.share, 0.002f)
    }

    @Test
    fun `only what is seen and the next row is asked for, the place being read first`() {
        val state = state(cut(*FloatArray(60) { 1500f }), here = 30_500f)
        val here = state.cut.tileAt(30_500f)
        val pages = state.wanted(here, sharp = false) { 3.75f }.map(StripBand::page)
        assertEquals(state.cut.pageAt(state.cut.tiles[here]), pages.first())
        val shown = state.shownTiles()
        val last = state.cut.tiles[shown.last + 3] + 1000f
        assertEquals(state.cut.pageAt(state.cut.tiles[shown.first]), pages.min())
        assertEquals(state.cut.pageAt(last - 1f), pages.max())
        assertTrue(state.wanted(here, sharp = false) { null }.all { StripBand.band(it) == 0 }, "of an unknown page only what tells its shape")
    }

    @Test
    fun `a pinch settles on one of the two`() {
        assertEquals(1f, settledZoom(from = 0f, at = 0.4f, speed = 0f))
        assertEquals(0f, settledZoom(from = 0f, at = 0.2f, speed = 0f))
        assertEquals(0f, settledZoom(from = 1f, at = 0.6f, speed = 0f))
        assertEquals(1f, settledZoom(from = 1f, at = 0.8f, speed = 0f))
        assertEquals(1f, settledZoom(from = 0f, at = 0.1f, speed = 4f))
        assertEquals(0f, settledZoom(from = 1f, at = 0.9f, speed = -4f))
    }
}
