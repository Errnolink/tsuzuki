package dev.errnolink.tsuzuki.ehentai

import android.app.Application
import dev.errnolink.tsuzuki.ui.details.ChapterDateFormatterState
import dev.errnolink.tsuzuki.ui.updates.placeToShow
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.ui.updates.UpdatesItem
import exh.source.EXH_SOURCE_ID
import io.mockk.every
import io.mockk.mockk
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import tachiyomi.domain.manga.interactor.GetCustomMangaInfo
import tachiyomi.domain.manga.model.MangaCover
import tachiyomi.domain.updates.model.UpdatesWithRelations
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.InjektScope
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.registry.default.DefaultRegistrar
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(application = Application::class, sdk = [35])
class GalleryRowsTest {
    private val previous = Injekt

    @Before
    fun setUp() {
        Injekt = InjektScope(DefaultRegistrar())
        // The title of an update asks for the reader's own one
        Injekt.addSingleton(mockk<GetCustomMangaInfo> { every { this@mockk.get(any()) } returns null })
    }

    @After
    fun tearDown() {
        Injekt = previous
    }

    @Test
    fun `two versions of one day differ in their time`() {
        val dates = ChapterDateFormatterState(true, DateTimeFormatter.ISO_LOCAL_DATE, "Yesterday", "N/A", RuntimeEnvironment.getApplication())
        fun posted(hour: Int) = LocalDateTime.of(2026, 12, 3, hour, 5).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

        // The narrow space before AM differs between Java versions
        fun shown(hour: Int) = dates.formatVersion(posted(hour)).replace('\u202f', ' ')
        assertEquals("2026-12-03, 9:05 AM", shown(9))
        assertEquals("2026-12-03, 2:05 PM", shown(14))
        assertEquals("N/A", dates.formatVersion(0))
    }

    @Test
    fun `a read gallery shows its page only when the reader keeps the place`() {
        assertEquals(12L, update(EXH_SOURCE_ID, read = true).placeToShow(true))
        assertNull(update(EXH_SOURCE_ID, read = true).placeToShow(false))
        assertNull(update(5L, read = true).placeToShow(true))
        assertEquals(12L, update(5L, read = false).placeToShow(false))
        assertNull(update(EXH_SOURCE_ID, read = true, page = 0).placeToShow(true))
    }

    private fun update(source: Long, read: Boolean, page: Long = 12) = UpdatesItem(
        update = UpdatesWithRelations(
            mangaId = 1L, ogMangaTitle = "Quiet Harbour", chapterId = 1L, chapterName = "v2: Quiet Harbour", scanlator = null,
            chapterUrl = "/g/1/a/", read = read, bookmark = false, lastPageRead = page, sourceId = source, dateFetch = 0,
            coverData = MangaCover(1L, source, true, "", 0L),
        ),
        downloadStateProvider = { Download.State.NOT_DOWNLOADED },
        downloadProgressProvider = { 0 },
    )
}
