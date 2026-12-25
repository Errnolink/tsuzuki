package dev.errnolink.tsuzuki.ui.details.gallery

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import dev.errnolink.tsuzuki.designsystem.ProgressRing
import dev.errnolink.tsuzuki.reader.ReaderTransition
import dev.errnolink.tsuzuki.ui.shell.ShellContentScaffold
import dev.errnolink.tsuzuki.ui.shell.ShellError
import eu.kanade.presentation.util.Screen
import eu.kanade.presentation.util.formattedMessage
import eu.kanade.tachiyomi.source.online.all.EHentai
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.domain.chapter.interactor.GetChapter
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** All pages of one version of a gallery. A tap opens the reader there. */
class GalleryPagesScreen(private val sourceId: Long, private val chapterId: Long) : Screen() {
    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val pages by produceState<GalleryPages?>(null, sourceId, chapterId) {
            val sources = Injekt.get<SourceManager>()
            sources.isInitialized.first { it }
            val source = sources.get(sourceId) as? EHentai
            val chapter = withIOContext { Injekt.get<GetChapter>().await(chapterId) }
            // The feature was switched off, or the gallery removed, while this page was away
            if (source == null || chapter == null) navigator.pop() else value = GalleryPages(source, chapter)
        }
        ShellContentScaffold(
            title = stringResource(MR.strings.tsuzuki_reading_pages),
            navigateUp = navigator::pop,
            capContent = false,
        ) { padding ->
            val gallery = pages
            LaunchedEffect(gallery) { gallery?.load() }
            val total = gallery?.total
            val failure = gallery?.failure
            when {
                gallery != null && total != null -> GalleryPagesGrid(
                    gallery, total,
                    onPage = { page ->
                        ReaderTransition.open(context, ReaderActivity.newIntent(context, gallery.chapter.mangaId, gallery.chapter.id, page))
                    },
                    padding = padding,
                )
                else -> Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                    if (failure != null) {
                        ShellError(
                            stringResource(MR.strings.tsuzuki_gallery_pages_failed),
                            with(context) { failure.formattedMessage },
                            onRetry = { scope.launch { gallery.load() } },
                            retryProminent = false,
                        )
                    } else {
                        ProgressRing(0f, stringResource(MR.strings.loading))
                    }
                }
            }
        }
    }
}
