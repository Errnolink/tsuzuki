package dev.errnolink.tsuzuki.designsystem

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.tween
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Immutable
data class TsuzukiColors(
    val background: Color,
    val grouped: Color,
    val elevated: Color,
    val text: Color,
    val secondary: Color,
    val separator: Color,
    val selectedFill: Color,
    val glassTint: Color,
    val accent: Color,
    val onAccent: Color,
    val destructive: Color,
    val success: Color,
    val warning: Color,
    val isDark: Boolean,
)

internal fun tsuzukiColors(dark: Boolean, accent: Color? = null) = if (dark) {
    TsuzukiColors(
        background = Color(0xFF101114), grouped = Color(0xFF1C1D21), elevated = Color(0xFF292A30),
        text = Color(0xFFF5F5F7), secondary = Color(0xFFB8B8C2), separator = Color(0xFF3C3D44),
        selectedFill = Color(0xFF505159), glassTint = Color(0xFF24252B),
        accent = accent ?: Color(0xFF8BB9FF), onAccent = Color(0xFF081B36),
        destructive = Color(0xFFFF8B86), success = Color(0xFF7CDBA3), warning = Color(0xFFFFC94A), isDark = true,
    )
} else {
    TsuzukiColors(
        background = Color(0xFFF2F2F7), grouped = Color.White, elevated = Color(0xFFF9F9FC),
        text = Color(0xFF191A20), secondary = Color(0xFF62636E), separator = Color(0xFFDADAE2),
        selectedFill = Color(0xFFDADAE0), glassTint = Color(0xFFF6F6FA),
        accent = accent ?: Color(0xFF205DC2), onAccent = Color.White,
        destructive = Color(0xFFBC2925), success = Color(0xFF1E6B39), warning = Color(0xFF9A6000), isDark = false,
    )
}

/** A quiet container in the colour of the accent: slider tracks, switched-on tiles, round buttons. */
val TsuzukiColors.tonal: Color
    get() = androidx.compose.ui.graphics.lerp(elevated, accent, if (isDark) 0.26f else 0.18f)

fun lerpColors(from: TsuzukiColors, to: TsuzukiColors, fraction: Float): TsuzukiColors {
    val f = fraction.coerceIn(0f, 1f)
    if (f <= 0f) return from
    if (f >= 1f) return to
    fun l(a: Color, b: Color) = androidx.compose.ui.graphics.lerp(a, b, f)
    return TsuzukiColors(
        background = l(from.background, to.background),
        grouped = l(from.grouped, to.grouped),
        elevated = l(from.elevated, to.elevated),
        text = l(from.text, to.text),
        secondary = l(from.secondary, to.secondary),
        separator = l(from.separator, to.separator),
        selectedFill = l(from.selectedFill, to.selectedFill),
        glassTint = l(from.glassTint, to.glassTint),
        accent = l(from.accent, to.accent),
        onAccent = l(from.onAccent, to.onAccent),
        destructive = l(from.destructive, to.destructive),
        success = l(from.success, to.success),
        warning = l(from.warning, to.warning),
        isDark = if (f < 0.5f) from.isDark else to.isDark,
    )
}

internal val Inter = FontFamily(
    Font(R.font.inter_regular, FontWeight.Normal),
    Font(R.font.inter_medium, FontWeight.Medium),
    Font(R.font.inter_semibold, FontWeight.SemiBold),
    Font(R.font.inter_bold, FontWeight.Bold),
    Font(R.font.inter_extrabold, FontWeight.ExtraBold),
)

@Immutable
class TsuzukiTypography {
    private fun role(size: Int, height: Int, weight: FontWeight = FontWeight.Normal, tracking: Double = 0.0) =
        TextStyle(fontFamily = Inter, fontSize = size.sp, lineHeight = height.sp, fontWeight = weight, letterSpacing = tracking.sp)

    val largeTitle = role(34, 41, FontWeight.Bold, -0.8)
    val title1 = role(28, 34, FontWeight.Bold, -0.6)
    val title2 = role(22, 28, FontWeight.SemiBold, -0.4)
    val title3 = role(20, 25, FontWeight.SemiBold, -0.3)
    val headline = role(17, 22, FontWeight.SemiBold, tracking = -0.25)
    val body = role(17, 24)
    val callout = role(16, 21)
    val subhead = role(15, 20)
    val footnote = role(13, 18)
    val sectionHeader = role(13, 18, FontWeight.SemiBold)
    val caption1 = role(12, 16)
    val caption2 = role(11, 14)
    val tabLabel = role(10, 12, FontWeight.SemiBold, tracking = -0.1)
}

object TsuzukiSpacing {
    val hairline: Dp = 0.5.dp
    val tiny: Dp = 4.dp
    val small: Dp = 8.dp
    val medium: Dp = 12.dp
    val row: Dp = 16.dp
    val gutter: Dp = 16.dp
    val section: Dp = 18.dp
    val large: Dp = 28.dp
    val touchTarget: Dp = 48.dp
    val rowMin: Dp = 48.dp
}

object TsuzukiCorners {
    val cover: Dp = 12.dp
    val field: Dp = 14.dp
    val group: Dp = 20.dp
    val menu: Dp = 28.dp
    val sheet: Dp = 34.dp
    const val capsulePercent: Int = 50

    /** The shape of buttons, chips and round controls. */
    val pill: CornerBasedShape = CircleShape
}

object TsuzukiSize {

    /** A compact control inside a row. */
    val control: Dp = 40.dp

    /** A control of the top row. Its touch area reaches 48 dp around it. */
    val touch: Dp = 42.dp
    val icon: Dp = 21.dp
    val chip: Dp = 34.dp
    val topRow: Dp = 46.dp
    val tabBar: Dp = 60.dp

    /** The main button of a page. */
    val action: Dp = 48.dp

    /** The widest the floating bar and its search button get together. */
    val tabBarWidth: Dp = 350.dp
}

/** Where covers stand on a page, and how wide they are there. */
object TsuzukiLayout {
    val gridEdge: Dp = 16.dp
    val gridColumnGap: Dp = 10.dp
    val gridRowGap: Dp = 10.dp

    /** Room under the words of a tile, on top of [gridRowGap]. Covers without words stay close together. */
    val gridWordsGap: Dp = 6.dp

    /** The least width of the cover that stands beside the words of a title. */
    val besideCover: Dp = 132.dp

    /** The part of the page inside its margins that cover takes, so it grows with the phone. */
    const val besideCoverShare: Float = 0.44f

    /** Room between that cover and the words. */
    val besideGap: Dp = 20.dp


    /** Covers in one row of the feed. */
    const val feedColumns: Int = 3

    /** Width of a cover in shelves that scroll sideways. */
    val shelfCover: Dp = 150.dp

    /** Width of a cover in a row of search results. */
    val searchCover: Dp = 116.dp

    /** Width of a cover at the start of a list row. */
    val rowCover: Dp = 60.dp
}

@Immutable
data class TsuzukiMotion(val reduced: Boolean = false) {
    val pressScale = 0.97f
    val pressMillis = 80
    val coverPressScale = 0.985f
    val coverPressMillis = 90
    val coverReleaseMillis = 120
    val coverArrivalMillis = 120
    val chromeFadeMillis = 160

    fun chromeFade(): FiniteAnimationSpec<Float> = tween(M3Motion.Short3, easing = M3Motion.Standard)
}
