package exh.md

import android.net.Uri
import androidx.lifecycle.lifecycleScope
import dev.errnolink.tsuzuki.data.track.TrackerOAuth
import exh.md.utils.MdConstants
import eu.kanade.tachiyomi.ui.setting.track.BaseOAuthLoginActivity
import exh.log.xLogE
import exh.md.utils.MdUtil
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class MangaDexLoginActivity : BaseOAuthLoginActivity() {

    override fun handleResult(uri: Uri) {
        val login = MdConstants.Login
        val session = TrackerOAuth.instance.consumeRedirect(login.host, login.redirectUri, uri)
            ?: return returnToSettings()
        val code = uri.getQueryParameters("code").singleOrNull()
        if (code.isNullOrBlank() || uri.getQueryParameter("error") != null) return returnToSettings()
        lifecycleScope.launchIO {
            val sourceManager = Injekt.get<SourceManager>()
            sourceManager.isInitialized.first { it }
            try {
                MdUtil.getEnabledMangaDex(sourceManager = sourceManager)?.login(code, session.verifier)
            } catch (e: Throwable) {
                ensureActive()
                this@MangaDexLoginActivity.xLogE("Failed to log in to MangaDex", e)
            }
            returnToSettings()
        }
    }
}
