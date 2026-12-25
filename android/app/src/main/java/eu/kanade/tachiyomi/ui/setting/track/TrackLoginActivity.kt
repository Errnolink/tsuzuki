package eu.kanade.tachiyomi.ui.setting.track

import android.net.Uri
import androidx.lifecycle.lifecycleScope
import dev.errnolink.tsuzuki.data.track.TrackerCallback
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.launch

class TrackLoginActivity : BaseOAuthLoginActivity() {
    override fun handleResult(uri: Uri) {
        val data = sequenceOf(uri.encodedQuery, uri.encodedFragment)
            .filterNotNull()
            .flatMap { it.split('&').asSequence() }
            .filter { it.isNotBlank() }
            .associate {
                val parts = it.split('=', limit = 2)
                Uri.decode(parts[0]) to parts.getOrNull(1)?.let(Uri::decode)
            }

        lifecycleScope.launch {
            TrackerCallback.instance.handle(uri.host, data).takeMessage()?.let { toast(it) }
            returnToSettings()
        }
    }
}
