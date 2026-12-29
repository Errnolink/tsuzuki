package dev.errnolink.tsuzuki.ui.reader.stage

import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.graphics.ImageBitmap
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs

/**
 * The small pictures of a chapter's pages while its slider is held. They belong to the chapter and not to the row that
 * shows them, so a picture that was started is kept even when the finger has moved on. The page under the finger is
 * always next, before its neighbours. A page nobody opened yet is asked for from the reader's own loader.
 *
 * Used from the main thread only; [decode] does its own work elsewhere.
 */
@Stable
internal class ScrubPictures(
    private val scope: CoroutineScope,
    private val pageAt: (Int) -> ReaderPage?,
    /** The page a picture is of. One page can have several pictures, each of a part of it. */
    private val pageOf: (Int) -> Int,
    private val decode: suspend (page: ReaderPage, picture: Int) -> ImageBitmap?,
) {
    /** One picture for each page, under the page's own number. */
    constructor(scope: CoroutineScope, pageAt: (Int) -> ReaderPage?, decode: suspend (ReaderPage) -> ImageBitmap?) :
        this(scope, pageAt, { it }, { page, _ -> decode(page) })

    private val pictures = mutableStateMapOf<Int, ImageBitmap>()
    private val decoding = HashSet<Int>()

    /** By page, not by picture: all pictures of a page wait for the same file. */
    private val asking = HashMap<Int, Job>()

    /** Pages whose picture could not be made, so they are not tried again and again under a resting finger. */
    private val broken = HashSet<Int>()
    private var wanted: List<Int> = emptyList()

    /** Counts up when the pictures are given back, so one that is still being made is not kept after that. */
    private var life = 0

    operator fun get(index: Int): ImageBitmap? = pictures[index]

    /** Any picture, to guess the shape of a page that has none yet. */
    fun any(): ImageBitmap? = pictures.values.firstOrNull()

    /** Shows [order], most important first. With [fetch] the pages that are not on the device yet are loaded as well. */
    fun show(order: List<Int>, fetch: Boolean = true) {
        wanted = order
        val pages = order.mapTo(LinkedHashSet(), pageOf)
        val gone = asking.keys.filter { it !in pages }
        gone.forEach { asking.remove(it)?.cancel() }
        if (fetch) {
            val missing = order.filter { it !in pictures && it !in decoding }.mapTo(HashSet(), pageOf)
            pages.forEachIndexed { place, page ->
                if (page in missing && page !in asking && pageAt(page)?.isHere == false) ask(page, place)
            }
        }
        next()
    }

    /** The slider was let go: pages that are still on their way are left to the reader. */
    fun rest() {
        wanted = emptyList()
        asking.values.forEach(Job::cancel)
        asking.clear()
        broken.clear()
    }

    /** The controls are gone: nobody looks at the pictures, and a chapter of them is a lot of memory. */
    fun forget() {
        rest()
        life++
        pictures.clear()
    }

    private fun ask(page: Int, place: Int) {
        asking[page] = scope.launch {
            // Sliding past asks for nothing. The page under the finger does not wait for its neighbours.
            delay(if (place == 0) TargetRestMillis else NeighbourRestMillis)
            pageAt(page)?.let { fetch(it) }
            asking.remove(page)
            next()
        }
    }

    private fun next() {
        while (decoding.size < Decoders) {
            val index = wanted.firstOrNull { it !in pictures && it !in decoding && it !in broken && pageAt(pageOf(it))?.isHere == true } ?: return
            val page = pageAt(pageOf(index)) ?: return
            decoding += index
            val started = life
            scope.launch {
                val picture = decode(page, index) ?: if (reload(page)) decode(page, index) else null
                decoding -= index
                if (picture == null) broken += index else if (started == life) keep(index, picture)
                next()
            }
        }
    }

    /** The reader's cache may have dropped a page that was loaded before; the loader notices once it is asked again. */
    private suspend fun reload(page: ReaderPage): Boolean {
        val loader = page.chapter.pageLoader ?: return false
        return coroutineScope {
            val asked = launch { runCatching { loader.loadPage(page) }.onFailure { if (it is CancellationException) throw it } }
            val dropped = withTimeoutOrNull(ReloadNoticeMillis) { page.statusFlow.first { it !is Page.State.Ready } } != null
            if (dropped) page.statusFlow.first { it is Page.State.Ready || it is Page.State.Error }
            asked.cancel()
            dropped && page.isHere
        }
    }

    private fun keep(index: Int, picture: ImageBitmap) {
        pictures[index] = picture
        var room = PictureBudget - pictures.values.sumOf { it.bytes }
        val middle = wanted.firstOrNull() ?: index
        while (room < 0) {
            val far = pictures.keys.asSequence().filter { it !in wanted }.maxByOrNull { abs(it - middle) }
                ?: wanted.lastOrNull { it != middle && it in pictures }
                ?: return
            room += pictures.remove(far)?.bytes ?: 0
            if (far in wanted) wanted = wanted.takeWhile { it != far }
        }
    }

    private val ReaderPage.isHere get() = status is Page.State.Ready
    private val ImageBitmap.bytes get() = width * height * 4

    private companion object {
        const val Decoders = 2
        const val TargetRestMillis = 60L
        const val NeighbourRestMillis = 260L
        const val ReloadNoticeMillis = 400L

        /** Bytes. A page in the row is under one million, a tall one of a strip can be fifteen. */
        const val PictureBudget = 48_000_000
    }
}

/** The page at [middle] and [side] more on both sides, the nearest first. */
internal fun nearestFirst(middle: Int, side: Int, total: Int): List<Int> =
    (0..side).flatMap { listOf(middle + it, middle - it) }.distinct().filter { it in 0 until total }

/** Has the reader's own loader bring a page, the way turning to it would, and waits for it. */
internal suspend fun fetch(page: ReaderPage) {
    val loader = page.chapter.pageLoader ?: return
    // A page that failed before keeps that state until the loader takes it up again.
    val failed = page.status as? Page.State.Error
    coroutineScope {
        // The loader keeps its place in the queue for as long as somebody waits for the page.
        val asked = launch { runCatching { loader.loadPage(page) }.onFailure { if (it is CancellationException) throw it } }
        page.statusFlow.first { it is Page.State.Ready || it is Page.State.Error && it !== failed }
        asked.cancel()
    }
}
