package dev.errnolink.tsuzuki.reader.engine.loader

import dev.errnolink.tsuzuki.reader.engine.model.ReaderChapter as EngineReaderChapter
import eu.kanade.tachiyomi.data.database.models.ChapterImpl
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.loader.PageLoader as KomikkuPageLoader
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter as KomikkuReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage as KomikkuReaderPage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter

class KomikkuPageLoaderAdapterProgressTest {

    @Test
    fun `komikku progressFlow updates mirrored enginePage progress`() = runBlocking {
        val komikkuChapter = KomikkuReaderChapter(
            ChapterImpl().apply {
                id = 42L
                url = "/ch/42"
                name = "Ch 42"
            },
        )
        val komikkuPage = KomikkuReaderPage(0, "p0", "https://example.invalid/p0.png").apply {
            chapter = komikkuChapter
            status = Page.State.DownloadImage
            progress = 15
        }
        val engineChapter = EngineReaderChapter(
            Chapter.create().copy(id = 42L, url = "/ch/42", name = "Ch 42"),
        )

        val fakeLoader = object : KomikkuPageLoader() {
            override var isLocal: Boolean = false
            override suspend fun getPages(): List<KomikkuReaderPage> = listOf(komikkuPage)
        }
        val adapter = KomikkuPageLoaderAdapter(
            loader = fakeLoader,
            komikkuPages = listOf(komikkuPage),
            engineChapter = engineChapter,
            mirrorDispatcher = Dispatchers.Unconfined,
        )
        try {
            val enginePage = adapter.pages.single()
            assertEquals(15, enginePage.progress)

            komikkuPage.progress = 55
            delay(10)
            assertEquals(55, enginePage.progress)
            assertEquals(55, enginePage.progressFlow.value)

            komikkuPage.progress = 100
            komikkuPage.status = Page.State.Ready
            delay(10)
            assertEquals(100, enginePage.progress)
            assertEquals(Page.State.Ready, enginePage.status)
        } finally {
            adapter.dispose()
        }
    }
}
