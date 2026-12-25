package dev.errnolink.tsuzuki.ui.linkcard

import android.app.ActivityManager
import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.window.SplashScreen
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.core.net.toUri
import androidx.core.view.WindowCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.errnolink.tsuzuki.designsystem.LocalWindowWidthClass
import dev.errnolink.tsuzuki.designsystem.SheetPage
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.designsystem.rememberGrowingSheetState
import dev.errnolink.tsuzuki.designsystem.WindowWidthClass
import dev.errnolink.tsuzuki.designsystem.rememberWindowWidthClass
import eu.kanade.domain.base.BasePreferences
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.core.security.SecurityPreferences
import eu.kanade.tachiyomi.ui.base.activity.BaseActivity
import eu.kanade.tachiyomi.ui.base.delegate.SecureActivityDelegate
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.util.system.AuthenticatorUtil
import eu.kanade.tachiyomi.util.system.AuthenticatorUtil.isAuthenticationSupported
import eu.kanade.tachiyomi.util.system.AuthenticatorUtil.startAuthentication
import eu.kanade.tachiyomi.util.system.DeviceUtil
import eu.kanade.tachiyomi.util.system.toast
import eu.kanade.tachiyomi.util.view.setComposeContent
import eu.kanade.tachiyomi.util.view.setSecureScreen
import exh.ui.intercept.InterceptActivity
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.i18n.MR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * A link tapped in another app, as a card over that app. The card is a task of its own that the recent apps do not
 * list, so nothing of Tsuzuki comes to the front and closing it leaves the other app as it was.
 */
open class LinkCardActivity : BaseActivity() {
    private val model: LinkCardModel by viewModels { viewModelFactory { initializer { LinkCardModel() } } }

    /** The app is opening over the card, which goes once it cannot be seen. */
    private var handedOver = false

    private var locked by mutableStateOf(true)
    private var asking = false

    /** Counts the links, so that one that comes to a card on its way out brings it back. */
    private var arrival by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The base class has just put the app's own theme over the one that lets the other app through.
        setTheme(R.style.Theme_Tachiyomi_LinkCard)
        window.setBackgroundDrawable(ColorDrawable(AndroidColor.TRANSPARENT))
        val bars = SystemBarStyle.dark(AndroidColor.TRANSPARENT)
        enableEdgeToEdge(bars, bars)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }
        if (link() == null) {
            finishAndRemoveTask()
            return
        }
        keepSecret()
        // Known before the first frame, so that the card stands in it.
        locked = isLocked()
        val actions = LinkCardActions(
            closed = ::finishAndRemoveTask,
            openPage = ::openPage,
            read = ::read,
            openInBrowser = ::openInBrowser,
        )
        setComposeContent {
            CompositionLocalProvider(LocalWindowWidthClass provides rememberWindowWidthClass()) {
                if (locked) {
                    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f)))
                } else {
                    val state by model.state.collectAsStateWithLifecycle()
                    val sheet = rememberGrowingSheetState()
                    val seen = remember { arrival }
                    LaunchedEffect(arrival) { if (arrival != seen) sheet.open() }
                    val dark = TsuzukiTheme.colors.isDark
                    val wide = LocalWindowWidthClass.current != WindowWidthClass.Compact
                    LaunchedEffect(dark, wide) {
                        // On an upright phone the card itself lies behind the navigation bar.
                        snapshotFlow { (sheet.at > SheetPage * 0.8f) to (!wide && sheet.at > -0.5f) }.collect { (page, card) ->
                            WindowCompat.getInsetsController(window, window.decorView).run {
                                isAppearanceLightStatusBars = page && !dark
                                isAppearanceLightNavigationBars = (page || card) && !dark
                            }
                        }
                    }
                    LinkCard(model, state, sheet, actions)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handedOver = false
        arrival++
        if (!locked) link()?.let(model::open)
    }

    override fun onResume() {
        super.onResume()
        locked = isLocked()
        if (!locked) unlocked() else if (!asking) ask()
    }

    private fun isLocked(): Boolean {
        val lock = Injekt.get<SecurityPreferences>().useAuthenticator()
        // A phone that lost its own lock could never open the app again.
        if (lock.get() && !isAuthenticationSupported()) lock.set(false)
        return lock.get() && SecureActivityDelegate.requireUnlock
    }

    override fun onStop() {
        super.onStop()
        if (handedOver) finishAndRemoveTask()
    }

    private fun link(): String? = intent?.takeIf { it.action == Intent.ACTION_VIEW }?.dataString

    private fun unlocked() {
        locked = false
        asking = false
        link()?.let(model::open)
    }

    /** The question comes over the dimmed app. Who does not answer it is back there, and has seen nothing. */
    private fun ask() {
        asking = true
        startAuthentication(
            stringResource(MR.strings.unlock_app_title, stringResource(MR.strings.app_name)),
            confirmationRequired = false,
            callback = object : AuthenticatorUtil.AuthenticationCallback() {
                override fun onAuthenticationError(activity: FragmentActivity?, errorCode: Int, errString: CharSequence) {
                    super.onAuthenticationError(activity, errorCode, errString)
                    finishAndRemoveTask()
                }

                override fun onAuthenticationSucceeded(activity: FragmentActivity?, result: BiometricPrompt.AuthenticationResult) {
                    super.onAuthenticationSucceeded(activity, result)
                    SecureActivityDelegate.unlock()
                    unlocked()
                }
            },
        )
    }

    /** No pictures of the card where the reader wants none of the app. */
    private fun keepSecret() {
        val screen = Injekt.get<SecurityPreferences>().secureScreen()
        val incognito = Injekt.get<BasePreferences>().incognitoMode()
        fun secret(mode: SecurityPreferences.SecureScreenMode, hidden: Boolean) =
            mode == SecurityPreferences.SecureScreenMode.ALWAYS || mode == SecurityPreferences.SecureScreenMode.INCOGNITO && hidden
        window.setSecureScreen(secret(screen.get(), incognito.get()))
        combine(screen.changes(), incognito.changes(), ::secret).distinctUntilChanged()
            .onEach(window::setSecureScreen)
            .launchIn(lifecycleScope)
    }

    private fun openPage(mangaId: Long, grown: Boolean) {
        handedOver = true
        val options = if (grown) {
            ActivityOptions.makeCustomAnimation(this, 0, 0).apply {
                // An app that was not running shows its plain ground for a moment, but no icon between card and page.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) setSplashScreenStyle(SplashScreen.SPLASH_SCREEN_STYLE_SOLID_COLOR)
            }.toBundle()
        } else {
            null
        }
        startActivity(TitleArrival.intent(this, mangaId, grown), options)
    }

    /** The reader, with the title page of the app under it. */
    private fun read(chapter: Chapter) {
        handedOver = true
        // A reader that the widget opened is the ground of the app's task. It would come back with its old chapter.
        getSystemService(ActivityManager::class.java).appTasks
            .filter { it.taskInfo?.baseActivity?.className == ReaderActivity::class.java.name }
            .forEach { it.finishAndRemoveTask() }
        startActivities(
            arrayOf(
                TitleArrival.intent(this, chapter.mangaId, grown = false),
                ReaderActivity.newIntent(this, chapter.mangaId, chapter.id),
            ),
        )
    }

    /** In a browser, also where Tsuzuki itself is what opens such links. */
    private fun openInBrowser() {
        val uri = link()?.toUri() ?: return
        val view = Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val browser = packageManager.resolveActivity(Intent(Intent.ACTION_VIEW, "http://".toUri()), PackageManager.MATCH_DEFAULT_ONLY)
            ?.activityInfo?.packageName?.takeUnless { it in DeviceUtil.invalidDefaultBrowsers || it == packageName }
        try {
            startActivity(
                if (browser != null) {
                    view.setPackage(browser)
                } else {
                    Intent.createChooser(view, null)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(ComponentName(this, InterceptActivity::class.java)))
                },
            )
            finishAndRemoveTask()
        } catch (e: Exception) {
            toast(e.message)
        }
    }
}
