package dev.errnolink.tsuzuki.polish

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import eu.kanade.tachiyomi.data.cache.CoverCache
import exh.md.MangaDexPreferences
import exh.md.handlers.MangaDexArtwork
import exh.md.handlers.MangaDexArtworkStore
import exh.source.getMainSource
import kotlinx.coroutines.runBlocking
import org.robolectric.RuntimeEnvironment
import tachiyomi.domain.manga.interactor.GetManga
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File

internal const val DexTitle = 2L
internal const val DexId = "f9c33607-9180-4ba6-b85c-e4b5faee7192"
private const val DexCovers = "https://uploads.mangadex.org/covers/$DexId/"

/** The shapes real volumes come in; the last one is a wrap-around cover. */
private val Shapes = listOf(400 to 600, 420 to 600, 400 to 600, 390 to 600, 440 to 600, 400 to 640)

internal fun dexCover(number: Int, volume: String? = "$number", language: String = "en") =
    MangaDexArtwork("$language-$number", DexId, "$language-$number.png", volume, language, "")

/** Stands in for MangaDex's picture server, which no test may ask. */
internal fun sampleDexCover(address: String): File? =
    if (address.startsWith(DexCovers)) sampleCover(address.removePrefix(DexCovers).substringBefore(".png")) else null

internal fun sampleCover(name: String): File {
    val app = RuntimeEnvironment.getApplication() as RenderApplication
    val number = name.substringAfterLast('-').toInt() + name.first().code * 5
    val file = File(app.cacheDir, "dex-$name.png")
    if (!file.exists()) {
        val index = number % SampleTitles.size
        val picture = BitmapFactory.decodeFile(app.art.cover(index, SampleTitles[index].title).absolutePath)
        val (width, height) = if (number % 13 == 7) 800 to 600 else Shapes[number % Shapes.size]
        file.outputStream().use { Bitmap.createScaledBitmap(picture, width, height, true).compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    return file
}

/** The address the title's cover had before a scene let it follow the chapters. */
private var plainCover: String? = null

/** Makes [DexTitle] a MangaDex title with these [covers], or with ones nobody asked for yet when null. */
internal fun RenderApplication.dexTitle(covers: List<MangaDexArtwork>?, current: MangaDexArtwork? = covers?.firstOrNull()) {
    val manga = runBlocking { Injekt.get<GetManga>().await(DexTitle)!! }
    if (plainCover == null) plainCover = manga.thumbnailUrl
    installSources(dex = sources.first { it.id == manga.source }.name)
    sql("UPDATE mangas SET url = '/manga/$DexId' WHERE _id = $DexTitle", "mangas")
    File(filesDir, "mangadex").deleteRecursively()
    covers?.let { MangaDexArtworkStore.saveCovers(DexId, it) }
    current?.let { cover ->
        val files = Injekt.get<CoverCache>()
        sampleDexCover(cover.url)!!.inputStream().use { files.setCustomCoverToCache(manga, it) }
        val file = files.getCustomCoverFile(DexTitle)
        MangaDexPreferences().chosenCover(DexTitle).set("${cover.url} file:${file.lastModified()}-${file.length()}")
        sql("UPDATE mangas SET cover_last_modified = ${System.currentTimeMillis()} WHERE _id = $DexTitle", "mangas")
    }
}

internal fun RenderApplication.forgetDexTitle() {
    Injekt.get<CoverCache>().deleteCustomCover(DexTitle)
    MangaDexPreferences().run {
        chosenCover(DexTitle).delete(); manualCover(DexTitle).delete(); dynamicCovers().delete(); setCoverTrail(DexTitle, null)
    }
    File(filesDir, "mangadex").deleteRecursively()
    plainCover?.let { sql("UPDATE mangas SET thumbnail_url = '$it' WHERE _id = $DexTitle", "mangas") }
    installSources()
}
