package dev.errnolink.tsuzuki.polish

import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.model.UpdateStrategy
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.awaitCancellation
import kotlinx.serialization.json.JsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import tachiyomi.data.Database
import java.io.IOException
import java.util.Date

internal data class SampleTitle(val title: String, val author: String, val genres: List<String>, val chapters: Int, val read: Int, val story: String)

private const val LongStory = "Twelve years ago Sota Brandt put down the sword, collected his pension and bought the smallest noodle shop on the coast. " +
    "He wanted four stools, one pot and nobody who knew his name.\n\nThen a food critic with a very bad cold wandered in. Now the queue goes round the harbour, " +
    "the demon lord he once defeated is asking for the recipe, and the kingdom would quite like its hero back before the end of lunch.\n\n" +
    "A warm comedy about second careers, first customers and how long an egg should really be boiled."

/** Invented, general-audience titles: short and long names, one with a long story and one with none. */
internal val SampleTitles: List<SampleTitle> = listOf(
    SampleTitle("Paper Lanterns for Winter", "Aki Morrow", listOf("Drama", "Slice of Life"), 48, 41, "Every December the river town of Hosono floats a thousand lanterns downstream. This year one of them comes back, against the current, with a reply written inside."),
    SampleTitle("The Cartographer's Apprentice", "Ren Halloway", listOf("Adventure", "Fantasy"), 112, 97, "Maps in the Archive redraw themselves at night. Io is hired to find out who keeps moving the mountains."),
    SampleTitle("Night Bus to Minase", "S. Tolland", listOf("Mystery", "Supernatural"), 27, 9, "The last bus only stops for people who have forgotten where they live."),
    SampleTitle("Glasswing", "Mio Verne", listOf("Science Fiction"), 64, 64, "A pilot who cannot see colour is the only one who can fly the transparent ships."),
    SampleTitle("Moss Garden Detectives", "Jun Aldery", listOf("Mystery", "Comedy"), 83, 70, "Three retired gardeners solve crimes by reading what the moss remembers."),
    SampleTitle("I Retired from Saving the World and Now My Noodle Shop Has a Two-Hour Queue", "K. Bellamy", listOf("Fantasy", "Comedy", "Cooking"), 156, 151, LongStory),
    SampleTitle("Cat Shift at the Bathhouse", "Nao Lindqvist", listOf("Comedy", "Slice of Life"), 35, 20, "From midnight to five, the oldest bathhouse in the city is staffed entirely by cats."),
    SampleTitle("Orbit Kitchen", "T. Marchetti", listOf("Cooking", "Science Fiction"), 91, 12, "Breakfast service, four hundred kilometres up, with one working stove."),
    SampleTitle("Second Violin", "Hana Reyes", listOf("Music", "Drama"), 58, 58, "She has never wanted the solo. Then the soloist disappears."),
    SampleTitle("Harbor of Paper Boats", "Elio Marsh", listOf("Drama"), 22, 3, "A shipwright who has never been to sea folds one boat for every ship that does not return."),
    SampleTitle("The Dragon's Librarian", "Pia Songwood", listOf("Fantasy", "Comedy"), 140, 133, "The hoard is books. All of them are overdue."),
    SampleTitle("Snowmelt Express", "Otto Kirishima", listOf("Adventure"), 44, 30, ""),
    SampleTitle("Tea with the Thunder God", "Yuri Calloway", listOf("Fantasy", "Slice of Life"), 73, 66, "He comes down when it rains. She keeps the good cups out."),
    SampleTitle("Iron Kite", "D. Asano-Webb", listOf("Action", "Historical"), 120, 88, "A kite maker's daughter builds the machine that ends a siege."),
    SampleTitle("Rooftop Astronomers", "Lea Ito", listOf("Romance", "School Life"), 39, 39, "Two people, one telescope, and a city that will not turn off its lights."),
    SampleTitle("Clockwork Orchard", "Bram Sato", listOf("Fantasy"), 67, 18, "The apples ripen on the hour."),
    SampleTitle("A Map of Small Rivers", "Aki Morrow", listOf("Travel", "Slice of Life"), 31, 25, "One canoe, one summer, one hundred and nine bridges."),
    SampleTitle("Tiny Gods of Platform Nine", "Mio Verne", listOf("Supernatural", "Comedy"), 52, 0, "The god of dropped tickets is having a very bad week."),
    SampleTitle("Mirrorwood", "R. Eastlake", listOf("Mystery", "Fantasy"), 88, 80, "Every tree has a twin. Hers has started to walk."),
    SampleTitle("The Last Lamplighter", "Jun Aldery", listOf("Historical", "Drama"), 46, 46, "The street goes electric on Friday."),
    SampleTitle("Eleven Quiet Storms", "Hana Reyes", listOf("Drama"), 24, 11, "A weather station at the edge of the map keeps receiving yesterday's forecast."),
    SampleTitle("Salt and Cedar", "K. Bellamy", listOf("Romance"), 36, 5, "A carpenter and a sailor share a wall and nothing else."),
    SampleTitle("Wavelength", "T. Marchetti", listOf("Science Fiction"), 77, 60, "The radio plays songs that have not been written yet."),
    SampleTitle("The Baker of Low Tide", "Pia Songwood", listOf("Cooking", "Fantasy"), 29, 29, "The shop is only there twice a day."),
    SampleTitle("Foxglove Academy", "Elio Marsh", listOf("School Life", "Fantasy"), 98, 0, "Attendance is taken by the foxes."),
    SampleTitle("Summer, Unposted", "Lea Ito", listOf("Romance", "Drama"), 18, 0, "Forty letters, all addressed, none sent."),
    SampleTitle("Lighthouse for Two", "S. Tolland", listOf("Romance"), 26, 0, "One of them keeps the light. The other keeps the dark."),
    SampleTitle("Copper Weather", "D. Asano-Webb", listOf("Action"), 61, 0, "It has not rained metal in a century."),
    SampleTitle("Nine Stairs Down", "R. Eastlake", listOf("Mystery"), 42, 0, "The cellar has one more step each morning."),
    SampleTitle("Kite Season", "Otto Kirishima", listOf("Sports"), 34, 0, "The line is glass, the wind is borrowed."),
    SampleTitle("The Understudy Moon", "Yuri Calloway", listOf("Fantasy"), 55, 0, "When the moon calls in sick, someone has to go on."),
    SampleTitle("Plum Rain Radio", "Bram Sato", listOf("Music"), 20, 0, "Requests taken until the clouds break."),
    SampleTitle("Ferry of the Ninth Bell", "Aki Morrow", listOf("Supernatural"), 47, 0, "Exact change only."),
    SampleTitle("Marigold Circuit", "Nao Lindqvist", listOf("Science Fiction"), 63, 0, "A garden robot refuses its update."),
)

internal const val LibrarySize = 25

internal fun sampleManga(index: Int, art: SampleArt): SManga = SManga.create().apply {
    val sample = SampleTitles[index]
    url = "/title/$index"
    title = sample.title
    author = sample.author
    artist = sample.author
    description = sample.story.ifEmpty { null }
    genre = sample.genres.joinToString()
    status = if (index % 5 == 3) SManga.COMPLETED else SManga.ONGOING
    thumbnail_url = "file://" + art.cover(index, sample.title).absolutePath
    initialized = true
}

internal enum class SourceMode { Ready, Loading, Failing, Empty, BadPages }

internal class SampleSource(
    override val name: String,
    override val lang: String,
    private val offset: Int,
    private val art: SampleArt,
    override val baseUrl: String = "https://sample.invalid",
) : HttpSource() {
    /** What MangaDex would answer, for a scene that has it. */
    override val client by lazy { network.client.newBuilder().addInterceptor(SampleDex).build() }
    override val supportsLatest = true

    /** What it answers to an update, from the chapters the app holds. */
    @Volatile var answer: (suspend (List<SChapter>) -> List<SChapter>)? = null

    /** The words that come with an [answer]. */
    @Volatile var describes: (SManga) -> Unit = {}

    /** Called for every chapter after an update has looked at what the app holds and before it writes. */
    @Volatile var beforeWriting: () -> Unit = {}

    @Suppress("OVERRIDE_DEPRECATION")
    override fun prepareNewChapter(chapter: SChapter, manga: SManga) = beforeWriting()

    private suspend fun gate(): Boolean {
        asked.incrementAndGet()
        held?.await()
        return when (mode) {
            SourceMode.Ready, SourceMode.BadPages -> true
            SourceMode.Empty -> false
            SourceMode.Loading -> awaitCancellation()
            SourceMode.Failing -> throw IOException("The source did not answer")
        }
    }

    private fun shelf(shift: Int) = SampleTitles.indices.map { SampleTitles.lastIndex - (it + shift + offset) % SampleTitles.size }

    override suspend fun getPopularManga(page: Int) =
        if (gate()) MangasPage(shelf(0).map { sampleManga(it, art) }, false) else MangasPage(emptyList(), false)
    override suspend fun getLatestUpdates(page: Int) =
        if (gate()) MangasPage(shelf(11).map { sampleManga(it, art) }, false) else MangasPage(emptyList(), false)
    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList) =
        if (gate()) MangasPage(shelf(5 + offset).take(9 - offset % 4).map { sampleManga(it, art) }, false) else MangasPage(emptyList(), false)
    override suspend fun getMangaUpdate(manga: SManga, chapters: List<SChapter>, fetchDetails: Boolean, fetchChapters: Boolean): SMangaUpdate {
        answer?.let { return SMangaUpdate(manga.also(describes), it(chapters)) }
        gate()
        return SMangaUpdate(manga, chapters)
    }
    override suspend fun getPageList(chapter: SChapter): List<Page> {
        gate()
        val kind = if (longStrip) "strip" else "page"
        return List(24) { Page(it, "/$kind/$it", "https://sample.invalid/$kind/$it") }
    }
    override suspend fun getImage(page: Page): Response {
        if (mode == SourceMode.BadPages) throw IOException("The page did not load")
        val bytes = (if (page.imageUrl!!.contains("/strip/")) art.strip(page.index % 6) else art.page(page.index % 6)).readBytes()
        return Response.Builder().request(Request.Builder().url("https://sample.invalid/page/${page.index}").build())
            .protocol(Protocol.HTTP_1_1).code(200).message("OK").body(bytes.toResponseBody("image/png".toMediaType())).build()
    }

    companion object {
        @Volatile var mode: SourceMode = SourceMode.Ready

        /** How often any of them was asked for anything. */
        val asked = java.util.concurrent.atomic.AtomicInteger()

        /** An answer waits for this. */
        @Volatile var held: kotlinx.coroutines.CompletableDeferred<Unit>? = null

        /** Chapters of images of very different heights. The app keeps lists of pages, so clear its ChapterCache with this. */
        @Volatile var longStrip = false
    }
}

internal fun seed(database: Database, sources: List<SampleSource>, art: SampleArt, now: Long) {
    val memo = JsonObject(emptyMap())
    val hour = 3_600_000L
    listOf("Reading", "Plan to read", "Finished").forEachIndexed { index, name -> database.categoriesQueries.insert(name, index.toLong(), 0L, 0L) }
    var chapterId = 0L
    SampleTitles.take(LibrarySize).forEachIndexed { index, sample ->
        val manga = sampleManga(index, art)
        val mangaId = index + 1L
        database.mangasQueries.insert(
            source = sources[index % sources.size].id, url = manga.url, artist = manga.artist, author = manga.author,
            description = manga.description, genre = sample.genres, title = manga.title, status = manga.status.toLong(),
            thumbnailUrl = manga.thumbnail_url, favorite = true, lastUpdate = now, nextUpdate = 0L, initialized = true,
            viewerFlags = 0L, chapterFlags = 0L, coverLastModified = 0L, dateAdded = now - index * 24 * hour,
            updateStrategy = UpdateStrategy.ALWAYS_UPDATE, calculateInterval = 0L, version = 1L, notes = "", memo = memo,
        )
        database.mangas_categoriesQueries.insert(mangaId, if (sample.read == sample.chapters) 3L else if (sample.read == 0) 2L else 1L)
        val fetchedToday = index % 3 != 2
        repeat(sample.chapters) { c ->
            val number = c + 1
            chapterId++
            val recent = sample.chapters - number
            val released = now - (recent * 7L + index % 5) * 24 * hour - (index % 9) * hour
            database.chaptersQueries.insert(
                mangaId = mangaId, url = "/title/$index/$number",
                name = "Chapter $number" + if (number % 3 == 0) ": ${ChapterNames[(number + index) % ChapterNames.size]}" else "",
                scanlator = "Sample Press", read = number <= sample.read, bookmark = number == 7,
                lastPageRead = if (number == sample.read + 1 && index % 4 != 3) 9L else 0L,
                chapterNumber = number.toDouble(), sourceOrder = recent.toLong(),
                dateFetch = if (recent < 3 && fetchedToday) now - (index * 5L + recent) * hour else now - 200L * 24 * hour,
                dateUpload = released, version = 1L, memo = memo,
            )
            if (number == sample.read || (number == sample.read + 1 && index % 4 != 3)) {
                database.historyQueries.upsert(chapterId, Date(now - (index * 7L + 1) * hour), 900_000L)
            }
            if (number == sample.read + 1) database.tsuzuki_page_totalsQueries.upsert(chapterId, 24L)
        }
    }
}

private val ChapterNames = listOf("The Long Way Round", "Low Water", "A Borrowed Coat", "What the Moss Said", "Closing Time", "Two Cups", "North Platform")
