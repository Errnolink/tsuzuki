package dev.errnolink.tsuzuki.ui.reader

import eu.kanade.tachiyomi.ui.reader.ReaderViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

fun Flow<ReaderViewModel.State>.readerChromeState(): Flow<ReaderViewModel.State> = distinctUntilChanged { old, new ->
    !old.menuVisible && !new.menuVisible &&
        !old.ehUtilsVisible && !new.ehUtilsVisible &&
        old.dialog == null && new.dialog == null &&
        old.initialLoadError == new.initialLoadError &&
        old.manga?.title == new.manga?.title &&
        old.brightnessOverlayValue == new.brightnessOverlayValue
}

data class ReaderStatus(val chapterTitle: String?, val currentPage: Int, val totalPages: Int)

fun ReaderViewModel.State.readerStatus() = ReaderStatus(currentChapter?.chapter?.name, currentPage, totalPages)

/** The status line shows while the menu is hidden, exactly when [readerChromeState] holds page turns back. */
fun Flow<ReaderViewModel.State>.readerStatus(): Flow<ReaderStatus> = map { it.readerStatus() }.distinctUntilChanged()
