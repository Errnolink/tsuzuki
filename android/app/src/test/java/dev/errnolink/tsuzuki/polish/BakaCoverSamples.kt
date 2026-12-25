package dev.errnolink.tsuzuki.polish

import dev.errnolink.tsuzuki.mangabaka.covers.Answer
import dev.errnolink.tsuzuki.mangabaka.covers.BakaStore
import dev.errnolink.tsuzuki.mangabaka.covers.FakeBaka
import eu.kanade.tachiyomi.data.cache.CoverCache
import exh.md.MangaDexPreferences
import okhttp3.HttpUrl
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File

/** Stands in for MangaBaka's picture servers. The name of a sample is the last part of its address. */
internal fun sampleBakaCover(address: String): File? =
    if (address.startsWith("https://cdn.mangabaka.org/") || address.startsWith("https://images.mangabaka.dev/")) sampleCover(address.substringAfterLast('/').substringBefore('.')) else null

/** Lets MangaBaka find several series for every title. The first has covers in three languages. */
internal fun RenderApplication.bakaTitle() {
    forgetBakaTitle()
    baka.asked.clear()
    baka.answers = ::sampleAnswer
}

internal fun RenderApplication.forgetBakaTitle() {
    baka.answers = FakeBaka::nothing
    Injekt.get<PreferenceStore>().getString(Preference.appStateKey("mangabaka_series_$DexTitle"), "").delete()
    File(filesDir, "mangabaka").deleteRecursively()
    Injekt.get<CoverCache>().deleteCustomCover(DexTitle)
    MangaDexPreferences().chosenCover(DexTitle).delete()
    BakaStore().forget(DexTitle)
}

private fun picture(name: String) = """{"url_template":"https://cdn.mangabaka.org/plain/w{width}/$name.{format}","raw":{"url":"https://images.mangabaka.dev/$name"}}"""

private fun series(id: Int, title: String, author: String, type: String, year: Int) =
    """{"id":$id,"state":"active","merged_with":null,"title":"$title","type":"$type","year":$year,"authors":["$author"],"cover":${picture("en-$id")},"content_rating":"safe","original_language":"ja"}"""

private fun sampleAnswer(url: HttpUrl): Answer {
    val sample = SampleTitles[DexTitle.toInt() - 1]
    return when {
        url.host == "images.mangabaka.dev" -> Answer(200, sampleBakaCover(url.toString())!!.readBytes())
        url.encodedPath.endsWith("/search") -> Answer(
            200,
            """{"data":[${series(1, sample.title, sample.author, "manga", 2019)},""" +
                """${series(2, "${sample.title}: The Long Way Home Through the Winter Hills", "Several Writers of the Second Harbor Anthology", "manga", 2022)},""" +
                """${series(3, "${sample.title} Artbook", sample.author, "other", 2024)},${series(4, "A Song of ${sample.title}", "Somebody Else", "manhwa", 2016)}]}""",
        )
        url.encodedPath.endsWith("/1/images") -> {
            val covers = (listOf("en" to 7, "ja" to 9, "fr" to 3)).flatMap { (language, count) ->
                (1..count).map { """{"id":${language.first().code * 100 + it},"type":"volume","index":"$it","index_numeric":$it,"language":"$language","content_rating":"safe","image":${picture("$language-$it")}}""" }
            }
            Answer(200, """{"data":[${covers.joinToString()}],"pagination":{"next":null},"available_languages":["en","fr","ja"]}""")
        }
        url.encodedPath.endsWith("/images") -> Answer(200, """{"data":[],"pagination":{"next":null},"available_languages":[]}""")
        else -> FakeBaka.nothing(url)
    }
}
