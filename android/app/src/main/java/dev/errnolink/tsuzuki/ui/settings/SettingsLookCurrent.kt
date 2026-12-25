package dev.errnolink.tsuzuki.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme

/** Settings/main badge leading width; dividers derive their inset from it (S1). */
internal val SettingsSectionBadgeSize = 36.dp

/** What the round badge of a settings row is tinted with. Styles that draw one card keep their badges grey. */
internal enum class SettingsTone(internal val light: Color, internal val dark: Color) {
    Peach(Color(0xFFFFD9C9), Color(0xFFF6B49A)),
    Blue(Color(0xFFD6E1FF), Color(0xFFB4C6FA)),
    Green(Color(0xFFCDEBCB), Color(0xFFA6D7A5)),
    Violet(Color(0xFFEFDAFB), Color(0xFFDDB9EE)),
    Grey(Color(0xFFE0E1E8), Color(0xFFCBCCD6)),
}

@Composable
internal fun SettingsSectionBadgeCurrent(icon: ImageVector, tone: SettingsTone = SettingsTone.Blue) {
    SettingsSectionBadgeBox(tone) { tint -> Icon(icon, null, Modifier.size(19.dp), tint = tint) }
}

@Composable
internal fun SettingsSectionBadgeCurrent(painter: Painter, tone: SettingsTone = SettingsTone.Blue) {
    SettingsSectionBadgeBox(tone) { tint -> Icon(painter, null, Modifier.size(19.dp), tint = tint) }
}

@Composable
private fun SettingsSectionBadgeBox(tone: SettingsTone, content: @Composable (tint: Color) -> Unit) {
    val colors = TsuzukiTheme.colors
    Box(
        Modifier
            .size(SettingsSectionBadgeSize)
            .background(if (colors.isDark) tone.dark else tone.light, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        // Ink on a light tint in both themes.
        content(BadgeInk)
    }
}

private val BadgeInk = Color(0xFF23242B)
