package tachiyomi.domain.manga.interactor

import dev.errnolink.tsuzuki.domain.ReleaseCadencePredictor
import eu.kanade.tachiyomi.source.model.SManga
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaUpdate
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import kotlin.math.absoluteValue

class FetchInterval(
    private val getChaptersByMangaId: GetChaptersByMangaId,
    private val smartUpdates: () -> Boolean = { false },
) {

    suspend fun toMangaUpdate(
        manga: Manga,
        dateTime: ZonedDateTime,
        window: Pair<Long, Long>,
    ): MangaUpdate {
        // A fixed interval is the reader's own and stays the same for both kinds of update.
        if (manga.fetchInterval >= 0 && smartUpdates()) return predict(manga, dateTime)

        val interval = manga.fetchInterval.takeIf { it < 0 } ?: dev.errnolink.tsuzuki.domain.ReleaseCadencePredictor.predictIntervalDays(
            chapters = getChaptersByMangaId.await(manga.id, applyFilter = true),
            zone = dateTime.zone,
            maxInterval = MAX_INTERVAL,
            nowMillis = dateTime.toInstant().toEpochMilli(),
        )
        val currentWindow = if (window.first == 0L && window.second == 0L) {
            getWindow(ZonedDateTime.now())
        } else {
            window
        }
        val nextUpdate = calculateNextUpdate(manga, interval, dateTime, currentWindow)

        return MangaUpdate(id = manga.id, nextUpdate = nextUpdate, fetchInterval = interval)
    }

    /** Works the dates out again after smart updates were turned on or off. */
    suspend fun afterSwitch(manga: Manga, dateTime: ZonedDateTime): MangaUpdate {
        val update = toMangaUpdate(manga.copy(nextUpdate = 0L), dateTime, getWindow(dateTime))
        if (manga.fetchInterval < 0 || smartUpdates()) return update
        // The ordinary schedule keeps a date through the day after it. Start two days back, so that
        // a title due today or yesterday is not sent to its next round.
        return update.copy(
            nextUpdate = calculateNextUpdate(
                manga.copy(nextUpdate = 0L), update.fetchInterval!!, dateTime.minusDays(2), getWindow(dateTime),
            ),
        )
    }

    private suspend fun predict(manga: Manga, dateTime: ZonedDateTime): MangaUpdate {
        val chapters = getChaptersByMangaId.await(manga.id, applyFilter = true)
        val now = dateTime.toInstant().toEpochMilli()
        val prediction = ReleaseCadencePredictor.predictWindow(
            chapters, dateTime.zone, now, MAX_INTERVAL,
            finished = manga.status.toInt() in setOf(SManga.COMPLETED, SManga.CANCELLED, SManga.ON_HIATUS),
        )
        // A miss must not roll the release forward. Keep the expected instant until discovery.
        return MangaUpdate(
            id = manga.id,
            nextUpdate = prediction?.expected ?: 0L,
            fetchInterval = prediction?.intervalDays ?: calculateInterval(chapters, dateTime.zone),
        )
    }

    fun getWindow(dateTime: ZonedDateTime): Pair<Long, Long> {
        val today = dateTime.toLocalDate().atStartOfDay(dateTime.zone)
        val lowerBound = today.minusDays(GRACE_PERIOD)
        val upperBound = today.plusDays(GRACE_PERIOD)
        return Pair(lowerBound.toEpochSecond() * 1000, upperBound.toEpochSecond() * 1000 - 1)
    }

    internal fun calculateInterval(chapters: List<Chapter>, zone: ZoneId): Int =
        dev.errnolink.tsuzuki.domain.ReleaseCadencePredictor.predictIntervalDays(chapters, zone, MAX_INTERVAL)

    private fun calculateNextUpdate(
        manga: Manga,
        interval: Int,
        dateTime: ZonedDateTime,
        window: Pair<Long, Long>,
    ): Long {
        if (manga.nextUpdate in window.first.rangeTo(window.second + 1)) {
            return manga.nextUpdate
        }

        val latestDate = ZonedDateTime.ofInstant(
            if (manga.lastUpdate > 0) Instant.ofEpochMilli(manga.lastUpdate) else Instant.now(),
            dateTime.zone,
        )
            .toLocalDate()
            .atStartOfDay()
        val timeSinceLatest = ChronoUnit.DAYS.between(latestDate, dateTime).toInt()
        val effective = interval.absoluteValue.takeIf { interval < 0 }
            ?: increaseInterval(interval, timeSinceLatest, increaseWhenOver = 10)
        val cycle = timeSinceLatest.floorDiv(effective)
        return latestDate.plusDays((cycle + 1) * effective.toLong()).toEpochSecond(dateTime.offset) * 1000
    }

    private fun increaseInterval(delta: Int, timeSinceLatest: Int, increaseWhenOver: Int): Int {
        if (delta >= MAX_INTERVAL) return MAX_INTERVAL

        // double delta again if missed more than 9 check in new delta
        val cycle = timeSinceLatest.floorDiv(delta) + 1
        return if (cycle > increaseWhenOver) {
            increaseInterval(delta * 2, timeSinceLatest, increaseWhenOver)
        } else {
            delta
        }
    }

    companion object {
        const val MAX_INTERVAL = 28

        private const val GRACE_PERIOD = 1L

        // KMK -->
        const val MANUAL_DISABLE = 99999 // 274 years in future
        // KMK <--
    }
}
