package dev.errnolink.tsuzuki.polish

import dev.errnolink.tsuzuki.preference.DetailsHeader
import dev.errnolink.tsuzuki.ui.details.ContinueFoldMemory
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.ui.download.DownloadQueueScreen
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import org.junit.Test
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class RenderTitleTest : RenderScenes() {
    @Test
    fun render() = render(
        listOf(
            Scene("details", main = true) { screen(MangaScreen(2)) },
            Scene("details-long") { screen(MangaScreen(6)) },
            Scene("details-no-story", LightDark) { screen(MangaScreen(12)) },
            Scene("downloads", main = true, undo = ::forgetDownloads) { queueDownloads(running = true); screen(DownloadQueueScreen) },
            Scene("downloads-one-source", undo = ::forgetDownloads) { queueDownloads(listOf(3L to 5), running = true); screen(DownloadQueueScreen) },
            Scene("downloads-paused", undo = ::forgetDownloads) {
                val downloads = queueDownloads(running = true)
                Injekt.get<DownloadManager>().pauseSource(downloads.first().source.id)
                screen(DownloadQueueScreen)
            },
            Scene("downloads-failed", undo = ::forgetDownloads) {
                val downloads = queueDownloads(running = true)
                downloads[1].status = Download.State.ERROR
                downloads.last().status = Download.State.ERROR
                screen(DownloadQueueScreen)
            },
            Scene("downloads-menu", LightDark, undo = ::forgetDownloads) {
                queueDownloads(running = true)
                screen(DownloadQueueScreen).apply {
                    settle(20)
                    press(nodes().filter { node -> node.label().any { it.startsWith("Move Night Bus") } }[1].boundsInWindow.center)
                    settle()
                }
            },
            Scene("downloads-undo", LightDark, undo = ::forgetDownloads) {
                queueDownloads(running = true)
                screen(DownloadQueueScreen).apply {
                    settle(20)
                    press(nodes().first { node -> node.label().any { it.startsWith("Cancel Night Bus") } }.boundsInWindow.center)
                    settle(25)
                }
            },
            Scene("details-solid", LightDark, undo = { solidChrome(false) }) { solidChrome(true); screen(MangaScreen(2)) },
            Scene("details-small-cover", LightDark, undo = { detailsHeader(null) }) {
                detailsHeader(DetailsHeader.CLASSIC); screen(MangaScreen(2))
            },
            Scene("details-large-cover", LightDark, undo = { detailsHeader(null) }) {
                detailsHeader(DetailsHeader.CENTERED); screen(MangaScreen(2))
            },
            Scene("details-continue-folded", LightDark, undo = { ContinueFoldMemory.set(false) }) {
                ContinueFoldMemory.set(false)
                screen(MangaScreen(2)).apply {
                    settleImages()
                    nodes().firstOrNull { node -> node.label().any { it.startsWith("Continue") } }?.boundsInWindow?.let {
                        drag(it.center, it.center.copy(x = it.left - it.width / 2))
                    }
                    settle()
                }
            },
            Scene("details-no-chapters", Light) { sql("DELETE FROM chapters WHERE manga_id = 9", "chapters"); screen(MangaScreen(9)) },
            Scene("details-chapters") {
                // MangaDex names a chapter by volume, number and title.
                sql(
                    "UPDATE chapters SET name = 'Vol.12 Ch.' || CAST(chapter_number AS INTEGER) || ' - What the Moss Said' " +
                        "WHERE manga_id = 2 AND CAST(chapter_number AS INTEGER) % 3 = 1",
                    "chapters",
                )
                screen(MangaScreen(2)).apply {
                    settleImages()
                    scroll()
                    scroll()
                }
            },
            Scene("downloads-empty") { screen(DownloadQueueScreen) },
        ),
    )
}
