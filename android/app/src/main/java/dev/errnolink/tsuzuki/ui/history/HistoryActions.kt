package dev.errnolink.tsuzuki.ui.history

import android.content.Context
import androidx.compose.runtime.Composable
import dev.errnolink.tsuzuki.designsystem.MenuSymbols
import dev.errnolink.tsuzuki.ui.shell.SelectionAction
import dev.errnolink.tsuzuki.ui.shell.SelectionView
import dev.errnolink.tsuzuki.designsystem.ToastHostState
import dev.errnolink.tsuzuki.reader.ReaderTransition
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

/** What History does with the chosen entries. Behind "…" the shared view has Invert; this page has no other History action. */
@Composable
internal fun historySelection(count: Int, remove: () -> Unit, onSelectAll: () -> Unit, onInvert: () -> Unit, onEnd: () -> Unit) = SelectionView(
        count = count,
        main = SelectionAction(stringResource(MR.strings.action_remove), MenuSymbols.Delete, removes = true, onClick = remove),
        onSelectAll = onSelectAll,
        onInvert = onInvert,
        onEnd = onEnd,
    )

/** Opens the reader, or says that there is no chapter to open. */
internal fun openHistoryChapter(context: Context, chapter: Chapter?, toasts: ToastHostState) {
    if (chapter != null) {
        ReaderTransition.open(context, ReaderActivity.newIntent(context, chapter.mangaId, chapter.id))
    } else {
        toasts.show(context.stringResource(MR.strings.no_next_chapter))
    }
}
