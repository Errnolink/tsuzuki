package dev.errnolink.tsuzuki.widget

import android.app.WallpaperColors
import android.app.WallpaperManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.graphics.luminance
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf

/** From this brightness on, black words stand out more than white ones. */
private const val LightFrom = 0.5f

/**
 * Whether black words suit the home screen's wallpaper: now, and again after each change of it.
 * A phone that tells no colours gets white words with a dark shadow, as most launchers draw theirs.
 */
internal fun wallpaperIsLight(context: Context): Flow<Boolean> {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O_MR1) return flowOf(false)
    val wallpaper = WallpaperManager.getInstance(context) ?: return flowOf(false)
    return callbackFlow {
        val listener = WallpaperManager.OnColorsChangedListener { colors, which ->
            if (which and WallpaperManager.FLAG_SYSTEM != 0) trySend(colors.areLight())
        }
        wallpaper.addOnColorsChangedListener(listener, Handler(Looper.getMainLooper()))
        // The listener is told about changes only.
        trySend(wallpaper.getWallpaperColors(WallpaperManager.FLAG_SYSTEM).areLight())
        awaitClose { wallpaper.removeOnColorsChangedListener(listener) }
    }.distinctUntilChanged()
}

private fun WallpaperColors?.areLight(): Boolean = when {
    this == null -> false
    // Android looks at the whole picture here, so a busy one gets white words.
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> colorHints and WallpaperColors.HINT_SUPPORTS_DARK_TEXT != 0
    else -> primaryColor.toArgb().luminance >= LightFrom
}
