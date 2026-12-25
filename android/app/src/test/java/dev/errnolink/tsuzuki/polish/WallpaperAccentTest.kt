package dev.errnolink.tsuzuki.polish

import android.graphics.BitmapFactory
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import dev.errnolink.tsuzuki.designsystem.WallpaperSchemes
import dev.errnolink.tsuzuki.preference.TsuzukiPreferences
import dev.errnolink.tsuzuki.ui.motion.MangaHero
import eu.kanade.tachiyomi.ui.home.HomeScreen
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import org.junit.Assert.assertEquals
import org.junit.Test
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import kotlin.math.abs

/** With another wallpaper, nothing Blend draws keeps the blue it falls back to without one. */
class WallpaperAccentTest : RenderScenes() {
    private val greenDark = darkColorScheme(
        primary = Color(0xFFB2D7A2), onPrimary = Color(0xFF1C3714), primaryContainer = Color(0xFF344E2A),
        background = Color(0xFF10140E), onBackground = Color(0xFFE0E4DA), onSurfaceVariant = Color(0xFFC3C8BC),
        outlineVariant = Color(0xFF43483F), surfaceContainer = Color(0xFF1D211A), surfaceContainerHigh = Color(0xFF272B25),
    )
    private val greenLight = lightColorScheme(
        primary = Color(0xFF3C6930), onPrimary = Color.White, primaryContainer = Color(0xFFBDF0A9),
        background = Color(0xFFF8FAF0), onBackground = Color(0xFF191D16), onSurfaceVariant = Color(0xFF43483F),
        outlineVariant = Color(0xFFC3C8BC), surfaceContainer = Color(0xFFECEFE5), surfaceContainerHigh = Color(0xFFE6E9DF),
    )

    @Test
    fun `every accent follows the wallpaper`() {
        val usual = WallpaperSchemes.read
        WallpaperSchemes.read = { _, dark -> if (dark) greenDark else greenLight }
        try {
            val screens: List<Pair<String, () -> Window>> = listOf(
                "library" to { Window.home() },
                "feed" to { tab(HomeScreen.Tab.Updates) },
                "browse" to { tab(HomeScreen.Tab.Browse()) },
                "details" to { screen(MangaScreen(2)) },
                "details-card" to { Injekt.get<TsuzukiPreferences>().coverColourCard().set(true); MangaHero.reportCardColor(2, Color(0xFF4A2A6E)); screen(MangaScreen(2)) },
                "settings" to { settings("Reader") },
                "reader" to { reader(2, 98) },
                "reader-settings" to { reader(2, 98).apply { settleImages(); check(tap("Settings")) } },
                "reader-chapters" to { reader(2, 98).apply { settleImages(); check(tap("Chapters")) } },
                "reader-capture" to { reader(2, 98).apply { settleImages(); check(tap("More")); check(tap("Capture")) } },
            )
            val left = listOf(Look.Light, Look.Dark).flatMap { look ->
                screens.map { (name, open) ->
                    Window.configure(look)
                    val file = File("build/polish/wallpaper", "$name-${look.suffix}.png")
                    open().apply { settleImages(); save(file); close() }
                    "$name-${look.suffix}" to fixedBlue(file)
                }
            }.filter { it.second > 40 }
            assertEquals(emptyList<Pair<String, Int>>(), left)
        } finally {
            WallpaperSchemes.read = usual
            Injekt.get<TsuzukiPreferences>().coverColourCard().delete()
        }
    }

    /** Points in one of the blues of the palette without a wallpaper. */
    private fun fixedBlue(file: File): Int {
        val image = BitmapFactory.decodeFile(file.path)
        val points = IntArray(image.width * image.height).also { image.getPixels(it, 0, image.width, 0, 0, image.width, image.height) }
        val blues = listOf(0x8BB9FF, 0x205DC2, 0x5AA2FF)
        return points.count { p -> blues.any { b -> listOf(16, 8, 0).all { abs((p shr it and 0xFF) - (b shr it and 0xFF)) <= 5 } } }
    }
}
