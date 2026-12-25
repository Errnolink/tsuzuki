package dev.errnolink.tsuzuki.ui.details

import android.content.Context
import android.text.format.DateFormat
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.presentation.util.formatChapterNumber
import eu.kanade.tachiyomi.util.lang.toRelativeString
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Date

/**
 * Unified chapter title/short-label formatter (`DET-15`): normalizes `Vol. N` / `Ch. N` across
 * details rows, continue buttons, and reader bars without modifying upstream helpers.
 */
object ChapterLabel {

    private val volumeAndChapter = Regex(
        """^(?i)(?:vol(?:ume)?\.?\s*([0-9]+(?:\.[0-9]+)?)\s*[-·,:|/\s]*\s*)?ch(?:apter)?\.?\s*([0-9]+(?:\.[0-9]+)?)\b(.*)$""",
    )
    private val chapterOnly = Regex("""^(?i)ch(?:apter)?\.?\s*([0-9]+(?:\.[0-9]+)?)\b(.*)$""")

    private fun formatVolumeAndChapter(
        trimmed: String,
        chapterShortPattern: String,
    ): String? {
        val volMatch = volumeAndChapter.find(trimmed) ?: return null
        val rawVol = volMatch.groupValues[1]
        val vol = rawVol.toDoubleOrNull()?.let(::formatChapterNumber) ?: rawVol
        val ch = volMatch.groupValues[2].toDoubleOrNull() ?: return null
        val chLabel = chapterShortPattern.format(formatChapterNumber(ch))
        val rest = volMatch.groupValues[3]
        return if (vol.isNotEmpty()) "Vol. $vol · $chLabel$rest" else "$chLabel$rest"
    }

    fun formatRowTitle(
        name: String,
        number: Double,
        displayByNumber: Boolean,
        chapterNumberPattern: String,
        chapterShortPattern: String,
    ): String {
        if (displayByNumber) return chapterNumberPattern.format(formatChapterNumber(number))
        val trimmed = name.trim()
        formatVolumeAndChapter(trimmed, chapterShortPattern)?.let { return it }
        val chMatch = chapterOnly.find(trimmed) ?: return name
        val ch = chMatch.groupValues[1].toDoubleOrNull() ?: return name
        return chapterShortPattern.format(formatChapterNumber(ch)) + chMatch.groupValues[2]
    }

    /**
     * A chapter as its number and the rest of its name, so a row can say "Ch. 105 · Low Water" and
     * never the same number twice. Null number: the name says it already, or there is none.
     */
    fun splitNumber(name: String, number: Double, displayByNumber: Boolean): NumberedChapter {
        val trimmed = name.trim()
        if (!number.isFinite() || number < 0.0) return NumberedChapter(null, trimmed, null)
        val shown = formatChapterNumber(number)
        if (displayByNumber) return NumberedChapter(shown, null, null)
        // A name that counts differently, such as "Extra 3", keeps its own words.
        val match = volumeAndChapter.find(trimmed)?.takeIf { it.groupValues[2].toDoubleOrNull() == number }
        val volume = match?.groupValues?.get(1)?.toDoubleOrNull()?.let { "Vol. ${formatChapterNumber(it)}" }
        val rest = (match?.groupValues?.get(3) ?: trimmed).withoutLeading(number)
        return if (match == null && numbers.findAll(rest).any { it.value.toDoubleOrNull() == number }) {
            NumberedChapter(null, trimmed, volume)
        } else {
            NumberedChapter(shown, rest.ifEmpty { null }, volume)
        }
    }

    private val numbers = Regex("""\d+(?:\.\d+)?""")
    private val leadingNumber = Regex("""^(?i)(?:(?:episode|ep|chap|no)\b\.?|#|№)?\s*(\d+(?:\.\d+)?)(?![\p{L}\d%])(.*)$""")

    /** "105. Low Water", "#105 Low Water" and "- Low Water" are all "Low Water" beside the number 105. */
    private fun String.withoutLeading(number: Double): String {
        fun String.bare() = trim { it.isWhitespace() || it in "-–—:·|,." }
        val bare = bare()
        val match = leadingNumber.find(bare)?.takeIf { it.groupValues[1].toDoubleOrNull() == number } ?: return bare
        return match.groupValues[2].bare()
    }

    fun formatShortName(
        chapterNumber: Double,
        isRecognized: Boolean,
        name: String?,
        chapterShortPattern: String,
    ): String? {
        if (isRecognized && chapterNumber.isFinite() && chapterNumber >= 0.0) {
            return chapterShortPattern.format(formatChapterNumber(chapterNumber))
        }
        val trimmed = name?.trim()?.ifBlank { return null } ?: return null
        return formatVolumeAndChapter(trimmed, chapterShortPattern) ?: trimmed
    }

    fun formatRelativeDate(
        epochMillis: Long,
        relativeTime: Boolean,
        dateFormat: DateTimeFormatter,
        yesterdayLabel: String,
        notApplicableLabel: String,
        context: Context,
        today: LocalDate = LocalDate.now(),
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): String {
        if (epochMillis <= 0L) return notApplicableLabel
        val date = LocalDate.ofInstant(Instant.ofEpochMilli(epochMillis), zoneId)
        if (relativeTime && ChronoUnit.DAYS.between(date, today) == 1L) {
            return yesterdayLabel
        }
        return date.toRelativeString(context = context, relative = relativeTime, dateFormat = dateFormat)
    }
}

/** A chapter in a list that puts the number first. [name] is null when it has none of its own. */
@Immutable
data class NumberedChapter(val number: String?, val name: String?, val volume: String?)

@Immutable
data class ChapterDateFormatterState(
    val relativeTime: Boolean,
    val dateFormat: DateTimeFormatter,
    val yesterdayLabel: String,
    val notApplicableLabel: String,
    val context: Context,
) {
    fun format(epochMillis: Long): String = ChapterLabel.formatRelativeDate(
        epochMillis = epochMillis,
        relativeTime = relativeTime,
        dateFormat = dateFormat,
        yesterdayLabel = yesterdayLabel,
        notApplicableLabel = notApplicableLabel,
        context = context,
    )

    /** The versions of an E-Hentai gallery can follow each other within a day, so theirs tell the time as well. */
    fun formatVersion(epochMillis: Long): String {
        if (epochMillis <= 0L) return notApplicableLabel
        val date = Instant.ofEpochMilli(epochMillis).atZone(ZoneId.systemDefault()).format(dateFormat)
        return "$date, ${DateFormat.getTimeFormat(context).format(Date(epochMillis))}"
    }
}

@Composable
fun rememberChapterDateFormatter(): ChapterDateFormatterState {
    val context = LocalContext.current
    val preferences = remember { Injekt.get<UiPreferences>() }
    val relativeTime = remember { preferences.relativeTime().get() }
    val dateFormat = remember { UiPreferences.dateFormat(preferences.dateFormat().get()) }
    val yesterdayLabel = stringResource(MR.strings.tsuzuki_yesterday)
    val notApplicableLabel = stringResource(MR.strings.not_applicable)
    return remember(context, relativeTime, dateFormat, yesterdayLabel, notApplicableLabel) {
        ChapterDateFormatterState(
            relativeTime = relativeTime,
            dateFormat = dateFormat,
            yesterdayLabel = yesterdayLabel,
            notApplicableLabel = notApplicableLabel,
            context = context,
        )
    }
}
