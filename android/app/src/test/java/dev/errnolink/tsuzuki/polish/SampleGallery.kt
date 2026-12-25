package dev.errnolink.tsuzuki.polish

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import dev.errnolink.tsuzuki.ehentai.EhPreviews
import coil3.SingletonImageLoader
import eu.kanade.tachiyomi.source.online.all.EHentai
import exh.source.EXH_SOURCE_ID
import exh.source.ExhPreferences
import kotlinx.serialization.json.JsonObject
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import tachiyomi.data.Database
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import kotlinx.coroutines.runBlocking
import exh.metadata.MetadataUtil
import exh.metadata.metadata.EHentaiSearchMetadata
import tachiyomi.domain.manga.interactor.InsertFlatMetadata
import java.io.ByteArrayOutputStream
import java.util.concurrent.CopyOnWriteArrayList

/** The library's title that is a gallery with several versions in these pictures, "Night Bus to Minase". */
internal const val GalleryTitle = 3L

/** An E-Hentai site inside the app: a gallery of the sample pages, everything else is refused. */
internal class SampleGallery(private val app: RenderApplication, private val total: Int = 65) : Interceptor {
    val asked = CopyOnWriteArrayList<String>()

    /** Answers with this instead of pages while it is set. */
    @Volatile var failing: Int? = null

    /** The app keeps sheets for the whole process, so each gallery has its own. */
    private val place = System.nanoTime()

    val listings get() = asked.filter { "/g/" in it }
    val sheets get() = asked.filter { "ehgt.org" in it }

    fun install(): EHentai {
        Injekt.get<ExhPreferences>().apply { isHentaiEnabled().set(true); enableExhentai().set(true); exhShowSettingsUploadWarning().set(false) }
        val sources = Injekt.get<SourceManager>()
        // Both switches are heard one after the other, and each time the sources are made anew
        var source: Any? = null
        var steady = 0
        while (steady < 20) {
            Thread.sleep(25)
            val now = sources.get(EXH_SOURCE_ID)
            if (now != null && now === source) steady++ else steady = 0
            source = now
        }
        source as EHentai
        // An earlier picture's gallery is still known to it
        EHentai::class.java.getDeclaredField("previews").apply { isAccessible = true }.set(source, EhPreviews { java.io.File(app.cacheDir, "eh_previews") })
        EHentai::class.java.getDeclaredField("client").apply { isAccessible = true }
            .set(source, OkHttpClient.Builder().addInterceptor(this).build())
        // Pictures of an earlier test are kept under the same page numbers
        SingletonImageLoader.get(app).memoryCache?.clear()
        listOf("eh_pages", "eh_previews").forEach { java.io.File(app.cacheDir, it).deleteRecursively() }
        val now = System.currentTimeMillis()
        val day = 86_400_000L
        sql("UPDATE mangas SET source = $EXH_SOURCE_ID, url = '/g/79/abc/?nw=always' WHERE _id = $GalleryTitle", "mangas")
        sql("DELETE FROM chapters WHERE manga_id = $GalleryTitle", "chapters")
        val database = Injekt.get<Database>()
        listOf("v3" to 0L, "v2" to 9L, "v1" to 40L).forEachIndexed { index, (name, ago) ->
            database.chaptersQueries.insert(
                mangaId = GalleryTitle, url = "/g/${79 - index}/abc/?nw=always", name = "$name: Night Bus to Minase", scanlator = null,
                read = false, bookmark = false, lastPageRead = 0L, chapterNumber = 3.0 - index, sourceOrder = index.toLong(),
                dateFetch = now - ago * day, dateUpload = now - ago * day - 5_000_000L, version = 1L, memo = JsonObject(emptyMap()),
            )
        }
        return source
    }

    /** What the site said of the gallery when it was added. */
    fun describe(change: EHentaiSearchMetadata.() -> Unit = {}) = runBlocking {
        Injekt.get<InsertFlatMetadata>().await(
            EHentaiSearchMetadata().apply {
                mangaId = GalleryTitle
                gId = "79"; gToken = "abc"; exh = true
                title = "Night Bus to Minase"
                genre = "manga"; language = "English"; translated = false
                averageRating = 4.62; ratingCount = 128; length = total; size = 148_000_000; favorites = 1204
                uploader = "lanternworks"; datePosted = System.currentTimeMillis() - 5_000_000L
                change()
            },
        )
    }

    private val kinds = listOf("manga", "doujinshi", "artistcg", "non-h", "gamecg", "imageset", "western", "cosplay")

    /** The site's extended list. */
    private fun list(): String = (0 until 12).joinToString("", "<table class=\"itg\"><tbody>", "</tbody></table>") { row ->
        val index = listOf(6, GalleryTitle.toInt() - 1, 5, 10, 13, 15, 18, 20, 7, 12, 3, 4)[row]
        val sample = SampleTitles[index]
        val gallery = if (row == 1) 79 else 100 + row
        val cover = "file://" + app.art.cover(index, sample.title).absolutePath
        val posted = MetadataUtil.EX_DATE_FORMAT.withZone(java.time.ZoneOffset.UTC).format(java.time.Instant.now().minusSeconds(7_300L * (row * row + 1)))
        val uploader = if (row == 4) "a_very_long_uploader_name_that_ends_late" else "quietpress"
        "<tr><td class=\"gl1e\"><div><a><img title=\"${sample.title}\" src=\"$cover\"></a></div></td><td class=\"gl2e\"><div>" +
            "<div class=\"gl3e\"><div>${kinds[row % kinds.size]}</div><div>$posted</div>" +
            "<div style=\"background-position:${if (row % 3 == 0) 0 else -16}px -${if (row % 2 == 0) 1 else 21}px\"></div>" +
            "<div><a>$uploader</a></div><div>${19 + row * 37} pages</div></div>" +
            "<a href=\"https://exhentai.org/g/$gallery/abc/\"><div class=\"gl4e\"><div>${sample.title}</div><div><table><tr>" +
            "<td class=\"tc\">language:</td><td><div class=\"gt\">${if (row % 4 == 2) "japanese" else "english"}</div></td></tr><tr>" +
            "<td class=\"tc\">artist:</td><td><div class=\"gt\">${sample.author.lowercase()}</div></td></tr></table></div></div></a></div></td></tr>"
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val url = chain.request().url.toString()
        asked += url
        val listed = "/g/" !in url && "ehgt.org" !in url
        val code = failing ?: if (listed || "/g/" in url || "ehgt.org/w/" in url) 200 else 404
        val picture = "ehgt.org" in url
        val body = when {
            code != 200 -> ByteArray(0)
            picture -> sheet
            listed -> list().toByteArray()
            else -> page(url).toByteArray()
        }
        return Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("sample")
            .body(body.toResponseBody((if (picture) "image/png" else "text/html").toMediaType())).build()
    }

    private fun page(url: String): String {
        val asked = Regex("[?&]p=(\\d+)").find(url)?.groupValues?.get(1)?.toInt() ?: 0
        val first = minOf(asked, (total - 1) / PER_PAGE) * PER_PAGE + 1
        val last = minOf(first + PER_PAGE - 1, total)
        val thumbnails = (first..last).joinToString("") {
            "<a href=\"https://exhentai.org/s/hash$it/79-$it\"><div title=\"Page $it: $it.jpg\" style=\"width:${WIDTH}px;height:${HEIGHT}px;" +
                "background:transparent url(https://ehgt.org/w/$place/$first.webp) -${(it - first) * WIDTH}px 0 no-repeat\"></div></a>"
        }
        return "<h1 id=\"gn\">Night Bus to Minase</h1><p class=\"gpc\">Showing $first - $last of $total images</p><div id=\"gdt\">$thumbnails</div>"
    }

    private val sheet by lazy {
        val bitmap = Bitmap.createBitmap(WIDTH * PER_PAGE, HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val pages = List(6) { BitmapFactory.decodeFile(app.art.page(it).path) }
        repeat(PER_PAGE) {
            canvas.drawBitmap(pages[it % 6], null, Rect(it * WIDTH, 0, (it + 1) * WIDTH, HEIGHT), Paint(Paint.FILTER_BITMAP_FLAG))
        }
        ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private companion object {
        const val PER_PAGE = 20
        const val WIDTH = 200
        const val HEIGHT = 289
    }
}
