package dev.errnolink.tsuzuki.ui.details.covers

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.Immutable
import cafe.adriel.voyager.core.model.StateScreenModel
import cafe.adriel.voyager.core.model.screenModelScope
import coil3.asDrawable
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.size.Size
import dev.errnolink.tsuzuki.mangabaka.covers.BakaCover
import dev.errnolink.tsuzuki.mangabaka.covers.BakaCovers
import dev.errnolink.tsuzuki.mangabaka.covers.BakaFind
import dev.errnolink.tsuzuki.mangabaka.covers.BakaSeries
import dev.errnolink.tsuzuki.mangadex.covers.CoverByHand
import dev.errnolink.tsuzuki.mangadex.covers.CoverLink
import dev.errnolink.tsuzuki.mangadex.covers.coverLink
import dev.icerock.moko.resources.StringResource
import eu.kanade.domain.manga.model.hasCustomCover
import eu.kanade.tachiyomi.data.saver.Image
import eu.kanade.tachiyomi.data.saver.ImageSaver
import eu.kanade.tachiyomi.data.saver.Location
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.util.system.getBitmapOrNull
import eu.kanade.tachiyomi.util.system.toShareIntent
import exh.md.handlers.MangaDexArtworkStore
import exh.md.handlers.MangaDexFeatures
import exh.md.service.MangaDexFeatureRequests
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import logcat.LogPriority
import okhttp3.Request
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.MR
import tachiyomi.source.local.isLocal
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.Locale

/** What is known about a title's other covers. */
internal enum class CoverNews {
    None, Loading, Ready, Offline,

    /** Several series could be meant, and the reader is to say which. */
    Asking,

    /** The reader said that it was none of them. */
    Declined,
}

/** Whose covers these are, as MangaBaka wants it said. @property byHand whether the reader chose the series. */
@Immutable
internal data class CoverCredit(val url: String, val byHand: Boolean)

/** A cover to look at. [artwork] is null for the title's own one when it is none of the others. */
@Immutable
internal data class CoverItem(val artwork: TitleCover?, val current: Boolean) {
    val key: String get() = artwork?.id ?: Own

    companion object { const val Own = "own" }
}

@Immutable
internal data class CoverState(
    val manga: Manga? = null,
    /** Whether other covers can be found for this title, null until that is known. */
    val linked: Boolean? = null,
    val news: CoverNews = CoverNews.None,
    val covers: List<TitleCover> = emptyList(),
    /** Whether MangaBaka is asked, since MangaDex doesn't have the title. */
    val baka: Boolean = false,
    val candidates: List<BakaSeries> = emptyList(),
    val credit: CoverCredit? = null,
    val language: String? = null,
    val original: String? = null,
    val custom: Boolean = false,
    val chosen: String? = null,
    /** Whether the title shows another cover than its source gives it. */
    val changed: Boolean = false,
    /** Whether the cover follows the chapters, null when it can't. */
    val follows: Boolean? = null,
    val busy: Boolean = false,
) {
    val current: TitleCover? = CoverShelves.current(covers, manga?.thumbnailUrl, custom, chosen)
    val currentKey: String get() = current?.id ?: CoverItem.Own

    /** A cover can be set only for a title that is kept. */
    val editable: Boolean get() = manga != null && (manga.favorite || manga.isLocal())

    /** Whether there is anything beside the cover the title has. */
    val hasMore: Boolean get() = when (news) {
        CoverNews.None -> false
        // A series the reader chose can be chosen anew, also when it has no covers.
        CoverNews.Ready -> credit?.byHand == true || covers.any { it.id != current?.id }
        CoverNews.Loading, CoverNews.Offline, CoverNews.Asking, CoverNews.Declined -> true
    }

    /** Whether there is a choice of covers to set. At MangaBaka that is known only once there are some. */
    val settable: Boolean get() = linked == true && (!baka || covers.isNotEmpty())

    fun languages(): List<String?> = CoverShelves.languages(covers, language, original, current)

    /** All that can be swiped through, in the order of the grid. */
    fun items(languages: List<String?>): List<CoverItem> = buildList {
        if (current == null) add(CoverItem(null, true))
        CoverShelves.shelves(covers, languages).forEach { shelf -> shelf.covers.forEach { add(CoverItem(it, it.id == current?.id)) } }
    }
}

internal class CoverModel(
    private val mangaId: Long,
    private val getManga: GetManga = Injekt.get(),
    private val byHand: CoverByHand = CoverByHand(),
    private val findLink: suspend (Manga) -> CoverLink? = ::coverLink,
    private val now: () -> Long = System::currentTimeMillis,
    private val baka: () -> BakaCovers = { BakaCovers() },
) : StateScreenModel<CoverState>(CoverState()) {
    private val news = Channel<StringResource>(Channel.BUFFERED)
    val messages = news.receiveAsFlow()
    private var link: CoverLink? = null
    private var loading: Job? = null
    private val otherCovers by lazy(baka)

    init {
        screenModelScope.launch(Dispatchers.IO) {
            getManga.subscribe(mangaId).collect { manga -> manga?.let(::show) }
        }
        load()
    }

    private fun show(manga: Manga) = mutableState.update {
        it.copy(
            manga = manga,
            custom = manga.hasCustomCover(),
            chosen = byHand.chosen(mangaId),
            changed = byHand.changed(manga),
            follows = if (manga.favorite && link?.reads == true) byHand.follows(manga) else null,
        )
    }

    fun load() {
        if (loading?.isActive == true) return
        loading = screenModelScope.launch(Dispatchers.IO) {
            val manga = getManga.await(mangaId) ?: return@launch
            val link = link ?: findLink(manga)?.also { link = it }
            if (link == null) return@launch loadBaka(manga)
            mutableState.update { it.copy(linked = true) }
            show(manga)
            val savedAt = MangaDexArtworkStore.coversSavedAt(link.id)
            if (savedAt == null) {
                mutableState.update { it.copy(news = CoverNews.Loading, language = link.language, original = link.original) }
            } else {
                ready(link, MangaDexArtworkStore.covers(link.id).map { it.asCover() })
                if (now() - savedAt < AskAgainAfterMillis) return@launch
            }
            try {
                ready(link, MangaDexFeatures(link.source).covers(link.id).map { it.asCover() })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.WARN, e) { "Could not get the covers" }
                if (savedAt == null) mutableState.update { it.copy(news = CoverNews.Offline) }
            }
        }
    }

    /** The covers of MangaBaka, for a title MangaDex doesn't have. */
    private suspend fun loadBaka(manga: Manga) {
        val language = chapterLanguage(manga)
        mutableState.update { it.copy(linked = true, baka = true, news = CoverNews.Loading, covers = emptyList(), candidates = emptyList(), credit = null, language = language) }
        try {
            when (val found = otherCovers.find(manga)) {
                is BakaFind.Ask -> mutableState.update { it.copy(news = CoverNews.Asking, candidates = found.candidates) }
                BakaFind.Declined -> mutableState.update { it.copy(news = CoverNews.Declined) }
                BakaFind.Nothing -> mutableState.update { it.copy(news = CoverNews.Ready) }
                is BakaFind.Known -> {
                    val series = found.series
                    mutableState.update { it.copy(credit = CoverCredit("https://mangabaka.org/${series.id}", found.byHand), original = series.original) }
                    otherCovers.covers(manga, series) { CoverShelves.wanted(it, language, series.original) }.collect { covers ->
                        mutableState.update { it.copy(news = CoverNews.Ready, covers = covers.map(BakaCover::asCover)) }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "Could not get the covers of MangaBaka" }
            mutableState.update { if (it.news == CoverNews.Loading) it.copy(news = CoverNews.Offline) else it }
        }
    }

    private fun chapterLanguage(manga: Manga): String =
        Injekt.get<SourceManager>().get(manga.source)?.lang?.takeIf { it.isNotEmpty() && it !in NoLanguage } ?: Locale.getDefault().toLanguageTag()

    fun confirm(series: BakaSeries?) = answer { otherCovers.confirm(it, series) }

    fun askAgain() = answer { otherCovers.forget(it) }

    private fun answer(block: suspend (Manga) -> Unit) {
        val before = loading
        loading = screenModelScope.launch(Dispatchers.IO) {
            before?.cancelAndJoin()
            val manga = getManga.await(mangaId) ?: return@launch
            block(manga)
            loadBaka(manga)
        }
    }

    private fun ready(link: CoverLink, covers: List<TitleCover>) = mutableState.update {
        it.copy(
            news = CoverNews.Ready,
            covers = covers,
            language = link.language,
            original = link.original ?: Originals.firstOrNull { language -> covers.any { cover -> cover.language == language } },
        )
    }

    fun say(what: StringResource) { news.trySend(what) }

    fun set(artwork: TitleCover) = change { manga ->
        if (state.value.baka) {
            otherCovers.picture(artwork.url).use { response ->
                response.body.byteStream().use { byHand.set(manga, it, artwork.url) }
            }
            return@change
        }
        val source = requireNotNull(link).source
        val request = Request.Builder().url(artwork.url).headers(MangaDexFeatureRequests.headers).build()
        source.client.newCall(request).awaitSuccess().use { response ->
            response.body.byteStream().use { byHand.set(manga, it, artwork.url) }
        }
    }

    fun set(context: Context, picture: Uri) = change { manga ->
        requireNotNull(context.contentResolver.openInputStream(picture)).use { byHand.set(manga, it, null) }
    }

    fun restore() = change { byHand.restore(it) }

    fun follow() = change(said = null) { byHand.follow(it) }

    private fun change(said: StringResource? = MR.strings.cover_updated, block: suspend (Manga) -> Unit) = work(MR.strings.notification_cover_update_failed) {
        val manga = requireNotNull(getManga.await(mangaId))
        if (!manga.favorite && !manga.isLocal()) {
            news.send(MR.strings.tsuzuki_add_to_library_to_edit_cover)
            return@work
        }
        block(manga)
        getManga.await(mangaId)?.let(::show)
        said?.let { news.send(it) }
    }

    fun save(context: Context, item: CoverItem) = work(MR.strings.error_saving_cover) {
        store(context, item, Location.Pictures.create())
        news.send(MR.strings.cover_saved)
    }

    fun share(context: Context, item: CoverItem) = work(MR.strings.error_sharing_cover) {
        val uri = store(context, item, Location.Cache)
        withContext(Dispatchers.Main) { context.startActivity(uri.toShareIntent(context)) }
    }

    private suspend fun store(context: Context, item: CoverItem, location: Location): Uri {
        val manga = requireNotNull(state.value.manga)
        val picture = context.imageLoader.execute(
            ImageRequest.Builder(context).data(item.artwork?.url ?: manga).size(Size.ORIGINAL).build(),
        ).image?.asDrawable(context.resources)?.getBitmapOrNull()
        val name = listOfNotNull(manga.title, item.artwork?.label).joinToString(" ")
        return Injekt.get<ImageSaver>().save(Image.Cover(checkNotNull(picture), name, location))
    }

    /** One thing at a time, and a word when it fails. */
    private fun work(failed: StringResource, block: suspend () -> Unit) {
        if (state.value.busy) return
        mutableState.update { it.copy(busy = true) }
        screenModelScope.launch(Dispatchers.IO) {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e)
                news.send(failed)
            } finally {
                mutableState.update { it.copy(busy = false) }
            }
        }
    }

    private companion object {
        const val AskAgainAfterMillis = 24 * 60 * 60 * 1000L

        /** What sources of several languages say. */
        val NoLanguage = setOf("all", "other", "multi")

        /** Where titles come from whose own page doesn't say it. */
        val Originals = listOf("ja", "ko", "zh", "zh-hk")
    }
}
