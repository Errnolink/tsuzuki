package dev.errnolink.tsuzuki.ui.reader

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import dev.errnolink.tsuzuki.polish.Look
import dev.errnolink.tsuzuki.polish.RenderScenes
import dev.errnolink.tsuzuki.polish.Window
import dev.errnolink.tsuzuki.polish.sql
import dev.errnolink.tsuzuki.reader.engine.model.ChapterNavTarget
import dev.errnolink.tsuzuki.ui.history.readingCalendar
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import java.time.ZoneId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class ReaderHistoryLifecycleTest : RenderScenes() {
    private val preferences get() = Injekt.get<ReaderPreferences>()

    @After
    fun reset() {
        Window.closeAll()
        preferences.defaultReadingMode().delete()
    }

    private fun duration(id: Long): Long? = Injekt.get<SqlDriver>().executeQuery(
        null, "SELECT time_read FROM history WHERE chapter_id = $id AND last_read > 0",
        { cursor -> QueryResult.Value(if (cursor.next().value) cursor.getLong(0) else null) }, 0,
    ).value

    @Test
    fun theCalendarSeesTheOpenChapterBeforeHomeAndBack() {
        Window.configure(Look.Light)
        preferences.defaultReadingMode().set(ReadingMode.WEBTOON.flagValue)
        sql("DELETE FROM history WHERE chapter_id IN (SELECT _id FROM chapters WHERE manga_id = 2 AND chapter_number IN (97, 98))", "history")
        val window = reader(2, 98, menus = false)
        val activity = window.activity as ReaderActivity
        val state = activity.viewModel.state
        val chapter = state.value.currentChapter!!.chapter.id!!
        activity.composeReaderHost!!.jumpToPageIndex(3)
        window.await("page 4") { state.value.currentPage == 4 }
        window.await("in-session history") { duration(chapter) != null }
        val calendar = runBlocking { withTimeout(5000) { readingCalendar(ZoneId.systemDefault()).first() } }
        assertTrue(calendar.values.any { day -> day.books.any { book -> book.entries.any { it.chapterId == chapter } } })
        window.leave()
        window.await("time on Home") { (duration(chapter) ?: 0) > 0 }
        window.comeBack()
        val previous = state.value.viewerChapters!!.prevChapter!!.chapter.id!!
        activity.loadPreviousChapter(ChapterNavTarget.End)
        window.await("previous chapter end") {
            val now = state.value
            now.currentChapter?.chapter?.id == previous && now.currentPage == now.totalPages
        }
        window.settle(4)
        assertEquals(previous, state.value.currentChapter?.chapter?.id)
        activity.finish()
        window.await("time on Back") { (duration(previous) ?: 0) > 0 }
    }
}
