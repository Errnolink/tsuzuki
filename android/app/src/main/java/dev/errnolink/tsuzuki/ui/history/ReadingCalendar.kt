package dev.errnolink.tsuzuki.ui.history

import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.temporal.WeekFields
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import tachiyomi.data.DatabaseHandler
import tachiyomi.domain.manga.interactor.GetCustomMangaInfo
import tachiyomi.domain.manga.model.MangaCover
import tachiyomi.domain.merge.MergeUseSwitch
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

internal fun readingDate(millis: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()

internal fun firstWeekday(locale: Locale) = WeekFields.of(locale).firstDayOfWeek

internal fun openingDay(today: LocalDate, recorded: Set<LocalDate>): LocalDate =
    if (today in recorded) today else recorded.asSequence().filter { it < today }.maxOrNull() ?: today

/** The day whose covers a month shows before one of its days is picked: the newest with reading, or none. */
internal fun newestDayOf(month: YearMonth, recorded: Set<LocalDate>): LocalDate? =
    recorded.asSequence().filter { YearMonth.from(it) == month }.maxOrNull()

/**
 * The first page back brings Today in just where the arrow stood. A finger that keeps tapping there
 * means the arrow, so quick taps go on paging; after a pause the same place is Today.
 */
internal class PagingRun(private val pause: Long = 400) {
    private var last: Long? = null

    /** The arrow was tapped; [moves] when it leaves its place for Today. */
    fun paged(now: Long, moves: Boolean) { last = if (moves) now else null }

    /** Whether a tap on Today still belongs to the arrow. */
    fun goesOn(now: Long): Boolean = (last?.let { now - it <= pause } == true).also { last = if (it) now else null }
}

internal fun heatLevel(count: Int) = when {
    count <= 0 -> 0
    count <= 2 -> 1
    count <= 5 -> 2
    count <= 9 -> 3
    else -> 4
}

internal fun chapterRanges(numbers: List<Double>, to: String): String {
    val ordered = numbers.distinct().sorted()
    fun label(n: Double) = n.toString().removeSuffix(".0")
    return buildString {
        var i = 0
        while (i < ordered.size) {
            val first = ordered[i]
            if (isNotEmpty()) append(", ")
            append(label(first))
            if (first % 1.0 == 0.0) {
                while (i < ordered.lastIndex && ordered[i + 1] == ordered[i] + 1) i++
                if (first != ordered[i]) append(" $to ").append(label(ordered[i]))
            }
            i++
        }
    }
}

internal data class ReadEntry(val historyId: Long, val chapterId: Long, val number: Double, val name: String)
internal data class DayTitle(val title: String, val cover: MangaCover, val entries: List<ReadEntry>)
internal data class DayBooks(val books: List<DayTitle>, val count: Int)

private data class Reading(
    val day: LocalDate,
    val entry: ReadEntry,
    val mangaId: Long,
    val title: String,
    val source: Long,
    val favorite: Boolean,
    val url: String?,
    val modified: Long,
)

// historyView's regular list only returns the last chapter of each manga. Keep the
// SQL order here: most recent day, most recent cover, and resume target first.
internal fun readingCalendar(zone: ZoneId) = Injekt.get<DatabaseHandler>().subscribeToList {
    if (MergeUseSwitch.enabled) {
        merge_libraryQueries.readingDaysConverted { id, date, chapter, number, name, manga, title, source, favorite, url, modified ->
            Reading(readingDate(requireNotNull(date).time, zone), ReadEntry(id, chapter, number, name), manga, title, source, favorite, url, modified)
        }
    } else {
        historyQueries.readingDays { id, date, chapter, number, name, manga, title, source, favorite, url, modified ->
            Reading(readingDate(requireNotNull(date).time, zone), ReadEntry(id, chapter, number, name), manga, title, source, favorite, url, modified)
        }
    }
}.map { readings ->
    val custom = Injekt.get<GetCustomMangaInfo>()
    val titles = mutableMapOf<Long, String>()
    readings.groupBy { it.day }.mapValues { (_, day) ->
        val books = day.groupBy { it.mangaId }.map { (id, rows) ->
            val row = rows.first()
            val title = titles.getOrPut(id) { custom.get(id)?.title ?: row.title }
            DayTitle(title, MangaCover(id, row.source, row.favorite, row.url, row.modified), rows.map { it.entry })
        }
        DayBooks(books, day.size)
    }
}.flowOn(Dispatchers.IO)

internal fun Map<LocalDate, DayBooks>.matching(query: String): Map<LocalDate, DayBooks> {
    if (query.isBlank()) return this
    val term = query.trim()
    return buildMap {
        for ((day, titles) in this@matching) {
            val found = titles.books.filter { it.title.contains(term, ignoreCase = true) }
            if (found.isNotEmpty()) put(day, DayBooks(found, found.sumOf { it.entries.size }))
        }
    }
}
