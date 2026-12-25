package dev.errnolink.tsuzuki.reader.engine.model

import dev.errnolink.tsuzuki.reader.engine.decode.SmartBackground

/**
 * What was found out about a page by opening its file. A reader that is made again, as after a
 * turn, takes it over: the page has its height, its slices and its place in a pair in the first
 * frame, and its file is not opened again. Holds no page and no stream.
 */
internal class PageFacts private constructor(
    private val aspectRatio: Float,
    private val fullPage: Boolean?,
    private val longPage: Boolean?,
    private val background: SmartBackground?,
    private val slices: List<Slice>?,
) {
    private class Slice(val top: Int, val height: Int, val displayed: Int, val ratio: Float, val background: SmartBackground?)

    fun applyTo(page: ReaderPage) {
        page.aspectRatio = aspectRatio
        if (fullPage != null) page.fullPage = fullPage
        if (longPage != null) page.longPage = longPage
        page.smartBackground = background
        page.precomputedSplits =
            slices?.map { slice ->
                ReaderPageSplit(page, slice.top, slice.height).apply {
                    displayedHeight = slice.displayed
                    aspectRatio = slice.ratio
                    smartBackground = slice.background
                }
            }
    }

    companion object {
        /** Null while nothing is known about [page]. */
        fun of(page: ReaderPage): PageFacts? {
            val slices = page.precomputedSplits
            if (page.aspectRatio <= 0f && page.fullPage == null && page.longPage == null && slices == null) return null
            return PageFacts(
                aspectRatio = page.aspectRatio,
                fullPage = page.fullPage,
                longPage = page.longPage,
                background = page.smartBackground,
                slices = slices?.map { Slice(it.topOffset, it.splitHeight, it.displayedHeight, it.aspectRatio, it.smartBackground) },
            )
        }
    }
}
