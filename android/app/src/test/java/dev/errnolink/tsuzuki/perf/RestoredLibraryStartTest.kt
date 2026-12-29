package dev.errnolink.tsuzuki.perf

import app.cash.sqldelight.db.SqlDriver
import cafe.adriel.voyager.core.model.screenModelScope
import dev.errnolink.tsuzuki.data.backup.WholeApplication
import eu.kanade.tachiyomi.data.download.DownloadCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.ui.library.LibraryScreenModel
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.source.model.StubSource
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = WholeApplication::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class RestoredLibraryStartTest {
    @Test
    fun `restored titles show before their sources are listed, and the badges follow`() = runBlocking {
        RuntimeEnvironment.getApplication()
        Injekt.get<SqlDriver>().execute(
            null,
            """
            WITH RECURSIVE titles(i) AS (VALUES(1) UNION ALL SELECT i+1 FROM titles WHERE i<500)
            INSERT INTO mangas(_id, source, url, title, status, favorite, initialized, viewer, chapter_flags, cover_last_modified, date_added)
            SELECT i, 100 + i%25, '/read/'||i, 'Title '||i, 1, 1, 1, 0, 0, 0, i FROM titles
            """.trimIndent(),
            0,
        )
        val ready = MutableStateFlow(false)
        val lookups = AtomicInteger()
        val sources = mockk<SourceManager> {
            every { isInitialized } returns ready
            every { getOrStub(any()) } answers {
                val key = firstArg<Long>()
                lookups.incrementAndGet()
                StubSource(key, "en", "Source $key")
            }
        }
        val downloads = mockk<DownloadCache>()
        every { downloads.changes } returns MutableSharedFlow<Unit>(replay = 1).apply { tryEmit(Unit) }
        coEvery { downloads.getDownloadCounts(any(), any()) } returns emptyMap()
        val trackers = mockk<TrackerManager> {
            every { loggedInTrackersFlow() } returns flowOf(emptyList())
            every { getAll(any()) } returns emptyList()
        }
        val preferences = Injekt.get<LibraryPreferences>()
        preferences.sourceBadge().delete()
        Dispatchers.setMain(Dispatchers.Default)
        try {
            val model = LibraryScreenModel(
                sourceManager = sources,
                downloadManager = mockk(relaxed = true),
                downloadCache = downloads,
                trackerManager = trackers,
            )
            try {
                model.setLibraryVisible(true)
                val grid = withTimeout(20_000) { model.state.first { it.libraryData.isInitialized && !it.isLoading } }
                println("MEASURE 500 restored titles before their sources: ${lookups.get()} source lookups, ${grid.libraryData.favorites.size} tiles")
                assertEquals(500, grid.libraryData.favorites.size)
                assertEquals(0, lookups.get())
                assertTrue(grid.libraryData.favorites.all { it.source == null && it.sourceLanguage.isEmpty() })

                ready.value = true
                val badged = withTimeout(20_000) { model.state.first { it.libraryData.favorites.firstOrNull()?.source != null } }
                assertTrue(badged.libraryData.favorites.all { it.source?.name == "Source ${it.libraryManga.manga.source}" })
                assertEquals(500, lookups.get())

                preferences.sourceBadge().set(false)
                val plain = withTimeout(20_000) { model.state.first { it.libraryData.favorites.firstOrNull()?.source == null } }
                assertTrue(plain.libraryData.favorites.all { it.sourceLanguage == "en" })
                assertTrue("a badge change resolves the sources again: ${lookups.get()}", lookups.get() >= 1_000)
            } finally {
                model.screenModelScope.cancel()
                model.onDispose()
            }
        } finally {
            Dispatchers.resetMain()
        }
    }
}
