package dev.errnolink.tsuzuki.ui.linkcard

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.view.ViewTreeObserver
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.runtime.withFrameNanos
import cafe.adriel.voyager.navigator.Navigator
import eu.kanade.tachiyomi.ui.main.MainActivity
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import kotlinx.coroutines.withTimeoutOrNull
import tachiyomi.core.common.Constants

internal val LocalLinkCover = compositionLocalOf<ImageBitmap?> { null }

/**
 * The step from the link card that has become a page to the same page in the app. The app's window is not shown
 * before the page stands in it, at rest: until then Android keeps the card on the screen.
 */
internal object TitleArrival {
    private const val FromCard = "tsuzuki_from_link_card"

    /** Longer than this nothing is held back: rather a page that moves than a screen that stands still. */
    private const val LongestMillis = 1_200L

    private var title: Long? = null
    private var since = 0L
    private var cover: Pair<Long, ImageBitmap>? = null

    fun carry(mangaId: Long, image: ImageBitmap?) {
        cover = image?.let { mangaId to it }
    }

    fun coverFor(mangaId: Long): ImageBitmap? = cover?.takeIf { it.first == mangaId }?.second

    /** The page of [mangaId] holds the cover now; the hand-off is over. */
    fun release(mangaId: Long) {
        if (cover?.first == mangaId) cover = null
    }

    /** Opens [mangaId] in the app, on top of nothing but the home page. */
    fun intent(context: Context, mangaId: Long, grown: Boolean): Intent =
        Intent(context, MainActivity::class.java)
            .setAction(Constants.SHORTCUT_MANGA)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(Constants.MANGA_EXTRA, mangaId)
            .putExtra(FromCard, grown)

    /** The page of [mangaId] comes from a card that already looks like it. */
    fun stands(mangaId: Long): Boolean = title == mangaId && SystemClock.uptimeMillis() - since < LongestMillis

    /** Called when an intent reaches the app, before anything is drawn. */
    fun hold(activity: Activity, intent: Intent) {
        if (!intent.getBooleanExtra(FromCard, false)) return
        val arriving = intent.getLongExtra(Constants.MANGA_EXTRA, 0L).takeIf { it > 0L } ?: return
        if (cover != null && cover?.first != arriving) cover = null
        title = arriving
        since = SystemClock.uptimeMillis()
        val decor = activity.window.decorView
        decor.viewTreeObserver.addOnPreDrawListener(
            object : ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    if (title?.let(::stands) == true) return false
                    decor.viewTreeObserver.removeOnPreDrawListener(this)
                    return true
                }
            },
        )
        decor.postDelayed({ decor.invalidate() }, LongestMillis)
    }

    /** Called when the intent has been handled: lets the window go once its page is composed. */
    suspend fun shown(navigator: Navigator) {
        val expected = title ?: return
        withTimeoutOrNull(LongestMillis) {
            while ((navigator.lastItem as? MangaScreen)?.mangaId != expected) withFrameNanos { }
            repeat(3) { withFrameNanos { } }
        }
        if (title == expected) title = null
    }
}
