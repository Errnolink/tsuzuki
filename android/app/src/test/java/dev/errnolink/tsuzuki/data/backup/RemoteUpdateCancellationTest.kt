package dev.errnolink.tsuzuki.data.backup

import eu.kanade.tachiyomi.source.Source
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import mihon.domain.source.interactor.UpdateMangaFromRemote
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.manga.model.Manga

class RemoteUpdateCancellationTest {
    @Test
    fun `stopping a worker cancels the update rather than counting a failed title`() {
        val cancellation = CancellationException("stopped")
        val chapters = mockk<ChapterRepository> { coEvery { getChapterByMangaId(8) } throws cancellation }
        val update = UpdateMangaFromRemote(mockk(), chapters, mockk(), mockk(), mockk(), mockk(), mockk())
        val stopped = assertThrows(CancellationException::class.java) {
            runBlocking { update(mockk<Source>(), Manga.create().copy(id = 8), fetchChapters = true) }
        }
        assertSame(cancellation, stopped)
    }
}
