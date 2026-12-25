package dev.errnolink.tsuzuki.data.library

import dev.errnolink.tsuzuki.ui.shell.PullFacts
import dev.errnolink.tsuzuki.ui.shell.PullKind
import dev.errnolink.tsuzuki.ui.shell.PullNote
import dev.errnolink.tsuzuki.ui.shell.PullPanelState
import dev.errnolink.tsuzuki.ui.shell.SeenResults
import dev.errnolink.tsuzuki.ui.shell.pullNote
import dev.errnolink.tsuzuki.sync.SyncActivity
import eu.kanade.tachiyomi.data.LibraryUpdateStatus
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.domain.manga.interactor.GetCustomMangaInfo
import tachiyomi.domain.manga.model.Manga
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.api.get

/** An update right after another one shows what that one found. */
class RecentFindsTest {
    private var now = 1_800_000_000_000L
    // A manga asks for the reader's own title of it.
    private val library = (1L..9L).also {
        runCatching { Injekt.get<GetCustomMangaInfo>() }.onFailure { Injekt.addSingleton(mockk<GetCustomMangaInfo> { every { this@mockk.get(any()) } returns null }) }
    }.associateWith { Manga.create().copy(id = it, source = 1, ogTitle = "Title $it", favorite = true) }.toMutableMap()

    /** What stays on the phone when the app is closed. */
    private val disk = object : PreferenceStore by InMemoryPreferenceStore() {
        val entries = mutableMapOf<String, Preference<String>>()
        private val empty = InMemoryPreferenceStore()
        override fun getString(key: String, defaultValue: String) = entries.getOrPut(key) { empty.getString(key, defaultValue) }
    }

    /** The app, opened anew. */
    private fun app() = LibraryUpdateStatus(RecentFinds(disk, { library.values.toList() }, { now }))

    private var status = app()

    @BeforeEach
    fun fresh() {
        SeenResults.update = null
        SeenResults.sync = null
    }

    private fun begin(userStarted: Boolean = true, chapters: Boolean = true) {
        runBlocking { status.start(userStarted, chapters) }
        status.count(0, 9)
    }

    private fun find(id: Long, chapters: Int = 1) = status.found(UpdateFind(library.getValue(id), chapters))

    private fun run(vararg ids: Long, userStarted: Boolean = true) {
        begin(userStarted)
        ids.forEach { find(it, it.toInt()) }
        status.count(9, 9)
        status.finish(failed = false)
    }

    private fun note(): PullNote = pullNote(PullFacts(status.run.value))
    private fun List<UpdateFind>?.ids() = this?.map { it.cover.mangaId }
    private fun earlier() = note().earlier?.finds.ids()

    @Test
    fun `a recent run is there from the start, with its time`() {
        run(1, 2)
        val end = now
        now += 60_000
        begin()
        val note = note()
        assertEquals(PullKind.Checking, note.kind)
        assertEquals(listOf(1L, 2L), note.earlier?.finds.ids())
        assertEquals(listOf(1, 2), note.earlier?.finds?.map { it.chapters })
        assertEquals(end, note.earlier?.finishedAt)
        assertTrue(note.covers)
        assertEquals(0, note.chapters)
        // However long the new one takes.
        now += 3_600_000
        status.count(5, 9)
        assertEquals(listOf(1L, 2L), earlier())
    }

    @Test
    fun `one that the phone started counts as well`() {
        run(1, userStarted = false)
        begin()
        assertEquals(listOf(1L), earlier())
    }

    @Test
    fun `up to ten minutes, and not with a clock that was set back`() {
        run(1)
        val end = now
        for ((at, shown) in listOf(10 * 60_000L to true, 10 * 60_000L + 1 to false, -1L to false)) {
            now = end + at
            begin()
            assertEquals(if (shown) listOf(1L) else null, earlier(), "$at")
            assertEquals(shown, note().covers)
            runBlocking { status.stop() }
        }
    }

    @Test
    fun `after a run that found nothing everything is as always`() {
        run(1)
        run()
        begin()
        assertNull(earlier())
        assertFalse(note().covers)
    }

    @Test
    fun `a title in both stands once, as new`() {
        run(1, 2, 3)
        begin()
        find(2)
        assertEquals(listOf(2L), note().finds.ids())
        assertEquals(listOf(1L, 3L), earlier())
        find(1); find(3)
        assertNull(earlier())
    }

    @Test
    fun `a title that could not be checked now stands once, in colour`() {
        run(1)
        begin()
        status.missed(UpdateMiss(library.getValue(1), "MangaDex", MissReason.NotAnswering))
        status.count(9, 9)
        status.finish(failed = false, missed = 1)
        assertEquals(1, note().missed)
        assertTrue(note().greyed.isEmpty())
        assertEquals(listOf(1L), earlier())
    }

    @Test
    fun `closing the app in between changes nothing`() {
        run(1, 4)
        status = app()
        begin()
        assertEquals(listOf(1L, 4L), earlier())
        assertEquals(listOf("Title 1" to 1, "Title 4" to 4), note().earlier!!.finds.map { it.title to it.chapters })
        assertTrue(disk.entries.keys.all { Preference.isAppState(it) }, "not in backups or the sync")
    }

    @Test
    fun `a run that was cancelled or broke off is not a finished one`() {
        begin(); find(5)
        runBlocking { status.stop() }
        begin()
        assertNull(earlier())
        runBlocking { status.stop() }

        run(1)
        begin(); find(5)
        runBlocking { status.stop() }
        begin(); find(6)
        status.finish(failed = true)
        assertEquals(listOf(1L), earlier())
        begin()
        assertEquals(listOf(1L), earlier())
    }

    @Test
    fun `only updates that looked at titles count`() {
        run(1)
        begin(chapters = false)
        assertNull(earlier())
        status.count(9, 9)
        status.finish(failed = false)
        runBlocking { status.start(userStarted = false) }
        status.finish(failed = false)
        begin()
        assertEquals(listOf(1L), earlier())
    }

    @Test
    fun `titles that have left the library are not shown`() {
        run(1, 2)
        library -= 1
        begin()
        assertEquals(listOf(2L), earlier())
        runBlocking { status.stop() }
        library -= 2
        begin()
        assertNull(earlier())
    }

    @Test
    fun `the number at the end is that of this run alone`() {
        run(1, 2, 3)
        run(4)
        assertEquals(PullKind.Found, note().kind)
        assertEquals(4, note().chapters)
        assertEquals(listOf(1L, 2L, 3L), earlier())
        // And the one after it shows this one alone.
        begin()
        assertEquals(listOf(4L), earlier())
    }

    @Test
    fun `with nothing new the panel says so and closes by itself`() {
        run(1)
        SeenResults.update = status.run.value
        val panel = PullPanelState().apply {
            earlier = status::earlier
            begin(status.run.value, SyncActivity.Idle)
        }
        panel.drag(200f)
        panel.release(0f)
        assertEquals(PullKind.Waiting, panel.note.kind)
        assertEquals(listOf(1L), panel.note.earlier?.finds.ids(), "before the work has begun")
        val open = panel.rest
        begin()
        panel.take(status.run.value, SyncActivity.Idle)
        assertEquals(open, panel.rest)
        status.count(9, 9)
        status.finish(failed = false)
        panel.take(status.run.value, SyncActivity.Idle)
        assertEquals(PullKind.Nothing, panel.note.kind)
        assertTrue(panel.note.kind.passing)
        assertEquals(open, panel.rest)
        panel.passed()
        assertFalse(panel.shown)
        assertEquals(0f, panel.rest)
    }
}
