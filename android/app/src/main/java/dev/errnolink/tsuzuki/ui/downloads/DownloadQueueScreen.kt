package dev.errnolink.tsuzuki.ui.downloads

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import cafe.adriel.voyager.core.model.rememberScreenModel
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.ui.download.DownloadQueueScreenModel
object DownloadQueueScreen : Screen() {
    private fun readResolve(): Any = DownloadQueueScreen

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val model = rememberScreenModel { DownloadQueueScreenModel(navigator = navigator) }
        val groups by model.state.collectAsState()
        val loaded by model.loaded.collectAsState()
        val running by model.isDownloaderRunning.collectAsState()
        SourceDownloads(model, groups.filter { it.downloads.isNotEmpty() }, loaded, running, navigator::pop)
    }
}
