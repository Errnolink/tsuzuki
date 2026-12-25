package eu.kanade.tachiyomi.ui.download

import androidx.compose.runtime.Composable
import eu.kanade.presentation.util.Screen
import dev.errnolink.tsuzuki.ui.downloads.DownloadQueueScreen as TsuzukiDownloadQueueScreen

object DownloadQueueScreen : Screen() {
    @Suppress("unused")
    private fun readResolve(): Any = DownloadQueueScreen

    @Composable
    override fun Content() {
        TsuzukiDownloadQueueScreen.Content()
    }
}
