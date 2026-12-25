package dev.errnolink.tsuzuki.polish

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import app.cash.sqldelight.db.SqlDriver
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.serialization.json.JsonObject
import tachiyomi.data.Database
import tachiyomi.domain.library.service.LibraryPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

internal const val CornerBlue = 0xFF7FA6F0.toInt()
internal const val CornerWhite = 0xFFFFFFFF.toInt()
internal const val CornerBlack = 0xFF101114.toInt()

/** Titles in progress, in the order the library shows them. */
internal val ReadingIds: List<Long> = SampleTitles.take(LibrarySize).withIndex()
    .filter { (_, sample) -> sample.read in 1 until sample.chapters }
    .sortedByDescending { (_, sample) -> sample.title.lowercase() }.map { it.index + 1L }

/** A cover with [color] in every corner and something to look at in the middle. */
internal fun RenderApplication.cornerCover(mangaId: Long, color: Int, width: Int, height: Int) {
    val file = File(cacheDir, "corner-$color-$width-$height.png")
    if (!file.exists()) {
        val picture = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val r = minOf(width, height) * 0.3f
        Canvas(picture).apply {
            listOf(0xFFE0567A.toInt(), 0xFFF2B84B.toInt(), 0xFF2F8F7A.toInt()).forEachIndexed { i, tone ->
                paint.color = tone
                drawCircle(width * (0.25f + 0.25f * i), height * (0.35f + 0.15f * i), r, paint)
            }
        }
        file.outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
        picture.recycle()
    }
    showCover(mangaId, file)
}

/** The sample picture of [mangaId] in another shape, with its lettering and its busy edges. */
internal fun RenderApplication.shapedCover(mangaId: Long, width: Int, height: Int) {
    val index = mangaId.toInt() - 1
    val file = File(cacheDir, "shaped-$index-$width-$height.png")
    val picture = BitmapFactory.decodeFile(art.cover(index, SampleTitles[index].title).absolutePath)
    file.outputStream().use { Bitmap.createScaledBitmap(picture, width, height, true).compress(Bitmap.CompressFormat.PNG, 100, it) }
    showCover(mangaId, file)
}

private fun showCover(mangaId: Long, file: File) {
    val driver = Injekt.get<SqlDriver>()
    driver.execute(null, "UPDATE mangas SET thumbnail_url = 'file://${file.absolutePath}' WHERE _id = $mangaId", 0)
    driver.notifyListeners("mangas")
}

/** Gives [mangaId] exactly [unread] unread chapters after one that is read. */
internal fun unreadChapters(mangaId: Long, unread: Int) {
    val database = Injekt.get<Database>()
    val driver = Injekt.get<SqlDriver>()
    driver.execute(null, "DELETE FROM chapters WHERE manga_id = $mangaId", 0)
    database.transaction {
        repeat(unread + 1) { index ->
            database.chaptersQueries.insert(
                mangaId = mangaId, url = "/title/$mangaId/new/$index", name = "Chapter ${index + 1}", scanlator = "Sample Press",
                read = index == 0, bookmark = false, lastPageRead = 0L, chapterNumber = index + 1.0, sourceOrder = (unread - index).toLong(),
                dateFetch = 0L, dateUpload = 0L, version = 1L, memo = JsonObject(emptyMap()),
            )
        }
    }
    driver.notifyListeners("chapters", "mangas")
}

/** Every pair of a corner colour and a count, then a finished title. */
internal fun RenderApplication.unreadSamples() {
    val pairs = listOf(1, 99, 999).flatMapIndexed { shift, count -> listOf(CornerBlue, CornerWhite, CornerBlack).indices.map { listOf(CornerBlue, CornerWhite, CornerBlack)[(it + shift) % 3] to count } }
    ReadingIds.take(10).forEachIndexed { index, id ->
        val (color, count) = pairs.getOrElse(index) { CornerWhite to 0 }
        cornerCover(id, color, 420, if (index % 4 == 1) 420 else 600)
        unreadChapters(id, count)
    }
}

internal fun libraryBadges(unread: Boolean = true, play: Boolean = true, separate: Boolean = false, columns: Int = 0) {
    val preferences = Injekt.get<LibraryPreferences>()
    preferences.unreadBadge().set(unread)
    preferences.showContinueReadingButton().set(play)
    preferences.separatePlayButton().set(separate)
    preferences.portraitColumns().set(columns)
}

/** Runs [statement], then tells the app's live queries that [tables] changed. */
internal fun sql(statement: String, vararg tables: String) {
    val driver = Injekt.get<SqlDriver>()
    driver.execute(null, statement, 0)
    driver.notifyListeners(*tables)
}

private fun midnight(ago: Long = 0) = LocalDate.now().minusDays(ago).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()

/** A few titles a day in the Feed, the first of them with several new chapters. */
internal fun fullFeed() {
    sql("UPDATE mangas SET date_added = 1", "mangas")
    sql("""UPDATE chapters SET date_fetch = CASE
        WHEN manga_id = 1 AND chapter_number >= 42 THEN ${midnight()} + 3
        WHEN chapter_number = (SELECT MAX(c.chapter_number) FROM chapters c WHERE c.manga_id = chapters.manga_id) THEN ${midnight()} - (manga_id / 5) * 86400000 + 1
        ELSE 0 END""", "chapters")
}

/** One chapter of every title, all of them read today. */
internal fun fullHistory() {
    sql("DELETE FROM history", "history")
    sql("INSERT INTO history(chapter_id, last_read, time_read) SELECT MIN(_id), ${midnight()} + MIN(_id), 90000 FROM chapters GROUP BY manga_id", "history")
}
