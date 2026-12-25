package eu.kanade.presentation.more.settings.screen.data

import androidx.compose.runtime.Composable
import eu.kanade.presentation.util.Screen
import dev.errnolink.tsuzuki.ui.settings.TsuzukiRestoreBackupScreen

class RestoreBackupScreen(
    private val uri: String,
) : Screen() {

    @Composable
    override fun Content() {
        TsuzukiRestoreBackupScreen(uri).Content()
    }
}
