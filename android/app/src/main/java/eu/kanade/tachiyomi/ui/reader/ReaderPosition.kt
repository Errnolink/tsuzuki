package eu.kanade.tachiyomi.ui.reader

import androidx.lifecycle.SavedStateHandle

/** Process restoration belongs to one chapter. Normal navigation uses the loader's own position. */
internal class ReaderPosition(private val saved: SavedStateHandle) {
    val chapterId: Long? get() = saved["chapter_id"]

    fun initialPage(chapter: Long, launchChapter: Long, launchPage: Int?): Int? {
        if (chapter == chapterId) saved.get<Int>("page_index")?.takeIf { it >= 0 }?.let { return it }
        return launchPage.takeIf { chapter == launchChapter }
    }

    fun save(chapter: Long, page: Int) {
        saved["chapter_id"] = chapter
        saved["page_index"] = page
    }
}
