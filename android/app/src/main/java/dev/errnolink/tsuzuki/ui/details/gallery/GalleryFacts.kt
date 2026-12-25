package dev.errnolink.tsuzuki.ui.details.gallery

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.designsystem.ChevronRight
import dev.errnolink.tsuzuki.designsystem.Heart
import dev.errnolink.tsuzuki.designsystem.StarFilled
import dev.errnolink.tsuzuki.designsystem.TsuzukiIcons
import dev.errnolink.tsuzuki.designsystem.TsuzukiText
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.designsystem.User
import exh.metadata.MetadataUtil
import exh.metadata.metadata.EHentaiSearchMetadata
import exh.ui.metadata.adapters.MetadataUIUtil
import tachiyomi.i18n.sy.SYMR
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource
import java.text.NumberFormat

internal val EHentaiSearchMetadata.hasFacts
    get() = genre != null || languageName != null || averageRating != null || length != null || size != null || favorites != null || uploader != null

/** The gallery's page names the language in a line of its own, a list only among the tags. */
internal val EHentaiSearchMetadata.languageName: String?
    get() = (
        language ?: tags.firstOrNull { it.namespace == EHentaiSearchMetadata.EH_LANGUAGE_NAMESPACE && it.name !in NoLanguage }?.name
        )?.trim()?.ifEmpty { null }?.replaceFirstChar { it.uppercase() }

/** What the site gives in place of an uploader who gave the gallery away. Nothing is found for it. */
private const val Disowned = "(Disowned)"

/** They say how it was translated. */
private val NoLanguage = setOf("translated", "rewrite", "speechless", "text cleaned")

/** What the site says of a gallery, at a glance. It came with the details, so none of it is asked for. */
@Composable
internal fun GalleryFacts(gallery: EHentaiSearchMetadata, onUploader: ((String) -> Unit)?, modifier: Modifier = Modifier) {
    val colors = TsuzukiTheme.colors
    val fill = colors.text.copy(alpha = if (colors.isDark) 0.08f else 0.06f)
    val style = TsuzukiTheme.typography.callout.copy(fontWeight = FontWeight.Medium)
    val numbers = remember { NumberFormat.getInstance() }
    val facts = listOfNotNull<@Composable () -> Unit>(
        gallery.genre?.let { { GalleryKind(it, style) } },
        gallery.languageName?.let { { Fact(it, style) } },
        gallery.averageRating?.let { { GalleryRating(it, style, digits = 2) } },
        gallery.length?.let { { Fact(pluralStringResource(SYMR.plurals.num_pages, it, it), style) } },
        gallery.size?.let { { Fact(MetadataUtil.humanReadableByteCount(it, true), style) } },
        gallery.favorites?.let { { Fact(numbers.format(it), style, TsuzukiIcons.Heart, stringResource(SYMR.strings.total_favorites)) } },
    )
    Column(modifier.widthIn(max = 440.dp).clip(RoundedCornerShape(20.dp)).background(fill)) {
        if (facts.isNotEmpty()) {
            BoxWithConstraints(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                val columns = (maxWidth / (100.dp * LocalDensity.current.fontScale)).toInt().coerceIn(2, 3)
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    facts.chunked(columns).forEach { line ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            repeat(columns) { at -> Box(Modifier.weight(1f)) { line.getOrNull(at)?.invoke() } }
                        }
                    }
                }
            }
        }
        gallery.uploader?.let { uploader ->
            val search = onUploader?.takeUnless { uploader.equals(Disowned, ignoreCase = true) }
            if (facts.isNotEmpty()) Box(Modifier.padding(horizontal = 16.dp).fillMaxWidth().heightIn(min = 1.dp).background(fill))
            Row(
                Modifier.fillMaxWidth()
                    .then(if (search != null) Modifier.clickable { search(uploader) } else Modifier)
                    .heightIn(min = 48.dp)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(TsuzukiIcons.User, stringResource(SYMR.strings.uploader), Modifier.size(18.dp), tint = colors.secondary)
                TsuzukiText(uploader, Modifier.weight(1f), style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (search != null) Icon(TsuzukiIcons.ChevronRight, null, Modifier.size(16.dp), tint = colors.secondary)
            }
        }
    }
}

/** What kind of gallery it is, in the site's own colour for it. */
@Composable
internal fun GalleryKind(genre: String, style: TextStyle) {
    val context = LocalContext.current
    val known = remember(genre) { MetadataUIUtil.getGenreAndColour(context, genre) }
    val dark = TsuzukiTheme.colors.isDark
    val hue = known?.let { Color(it.first.color) } ?: TsuzukiTheme.colors.secondary
    TsuzukiText(
        known?.second ?: genre.replaceFirstChar { it.uppercase() },
        Modifier.clip(RoundedCornerShape(8.dp)).background(hue.copy(alpha = if (dark) 0.28f else 0.22f)).padding(horizontal = 8.dp, vertical = 2.dp),
        style = style.copy(fontWeight = FontWeight.SemiBold),
        color = lerp(hue, if (dark) Color.White else Color.Black, 0.58f),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
internal fun GalleryRating(rating: Double, style: TextStyle, digits: Int) {
    val numbers = remember(digits) { NumberFormat.getInstance().apply { minimumFractionDigits = digits; maximumFractionDigits = digits } }
    Fact(numbers.format(rating), style, TsuzukiIcons.StarFilled, stringResource(SYMR.strings.average_rating), TsuzukiTheme.colors.accent)
}

@Composable
internal fun Fact(
    text: String,
    style: TextStyle,
    icon: ImageVector? = null,
    /** Says to a screen reader what the icon shows. */
    name: String? = null,
    tint: Color = TsuzukiTheme.colors.secondary,
    color: Color = TsuzukiTheme.colors.text,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier.then(if (name != null) Modifier.semantics(mergeDescendants = true) { contentDescription = name } else Modifier),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            val size: Dp = with(LocalDensity.current) { style.fontSize.toDp() }
            Icon(icon, null, Modifier.size(size), tint = tint)
        }
        TsuzukiText(text, style = style, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
