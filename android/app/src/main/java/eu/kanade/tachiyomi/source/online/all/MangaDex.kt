@file:Suppress("PropertyName")

package eu.kanade.tachiyomi.source.online.all

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import eu.kanade.domain.track.service.TrackPreferences
import eu.kanade.tachiyomi.data.database.models.Track
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.data.track.mdlist.MdList
import eu.kanade.tachiyomi.network.asObservableSuccess
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.source.model.FilterList
import exh.md.MangaDexPreferences
import exh.md.handlers.FilterHandler
import exh.md.handlers.MangaDexFeatures
import exh.md.handlers.MangaDexSearch
import exh.md.handlers.MangaDexImageFallback
import exh.md.handlers.MangaUpHandler
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.HttpException
import java.io.IOException
import java.util.UUID
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.FollowsSource
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.source.online.LoginSource
import eu.kanade.tachiyomi.source.online.MetadataSource
import eu.kanade.tachiyomi.source.online.NamespaceSource
import eu.kanade.tachiyomi.source.online.RandomMangaSource
import eu.kanade.tachiyomi.source.online.UrlImportableSource
import exh.md.dto.MangaDto
import exh.md.dto.StatisticsMangaDto
import exh.md.handlers.ApiMangaParser
import exh.md.handlers.AzukiHandler
import exh.md.handlers.BilibiliHandler
import exh.md.handlers.ComikeyHandler
import exh.md.handlers.FollowsHandler
import exh.md.handlers.MangaHandler
import exh.md.handlers.MangaHotHandler
import exh.md.handlers.MangaPlusHandler
import exh.md.handlers.NamicomiHandler
import exh.md.handlers.PageHandler
import exh.md.network.MangaDexLoginHelper
import exh.md.network.MangaDexRateLimit
import exh.md.service.MangaDexAuthService
import exh.md.service.MangaDexService
import exh.md.utils.FollowStatus
import exh.md.utils.MdApi
import exh.md.utils.MdLang
import dev.errnolink.tsuzuki.mangadex.MangaDexUpdatePrefetch
import exh.md.utils.MdUtil
import exh.metadata.metadata.MangaDexSearchMetadata
import exh.source.DelegatedHttpSource
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import okhttp3.OkHttpClient
import okhttp3.Response
import rx.Observable
import tachiyomi.core.common.util.lang.runAsObservable
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import uy.kohesive.injekt.injectLazy
import kotlin.reflect.KClass
import tachiyomi.core.common.util.lang.withIOContext

@Suppress("OverridingDeprecatedMember")
class MangaDex(delegate: HttpSource, val context: Context) :
    DelegatedHttpSource(delegate),
    MetadataSource<MangaDexSearchMetadata, Triple<MangaDto, List<String>, StatisticsMangaDto>>,
    UrlImportableSource,
    FollowsSource,
    LoginSource,
    RandomMangaSource,
    NamespaceSource {
    override val lang: String = delegate.lang

    private val mdLang by lazy {
        MdLang.fromExt(lang) ?: MdLang.ENGLISH
    }

    override val matchingHosts: List<String> = listOf("mangadex.org", "www.mangadex.org")

    val trackPreferences: TrackPreferences by injectLazy()
    val mdList: MdList by lazy { Injekt.get<TrackerManager>().mdList }

    private val sourcePreferences: SharedPreferences by lazy {
        context.getSharedPreferences("source_$id", 0x0000)
    }

    private val loginHelper = MangaDexLoginHelper(network.client, headers, trackPreferences, mdList, mdList.interceptor)

    override val baseHttpClient: OkHttpClient = MangaDexRateLimit.limited(
        delegate.client.newBuilder(),
    )
        .addInterceptor(mdList.interceptor)
        .build()

    private fun dataSaver() = sourcePreferences.getBoolean(getDataSaverPreferenceKey(mdLang.lang), false)
    private fun usePort443Only() = sourcePreferences.getBoolean(getStandardHttpsPreferenceKey(mdLang.lang), false)
    private fun blockedGroups() = sourcePreferences.getString(getBlockedGroupsPrefKey(mdLang.lang), "").orEmpty()
    private fun blockedUploaders() = sourcePreferences.getString(getBlockedUploaderPrefKey(mdLang.lang), "").orEmpty()
    private fun tryUsingFirstVolumeCover() = sourcePreferences.getBoolean(getTryUsingFirstVolumeCoverKey(mdLang.lang), false)
    private fun altTitlesInDesc() = sourcePreferences.getBoolean(getAltTitlesInDescKey(mdLang.lang), false)
    private fun finalChapterInDesc() = sourcePreferences.getBoolean(getFinalChapterInDescPrefKey(mdLang.lang), false)
    private fun preferExtensionLangTitle() = sourcePreferences.getBoolean(getPreferExtensionLangTitlePrefKey(mdLang.extLang), true)
    private val parityPreferences = MangaDexPreferences()
    private fun chapterLanguages() = parityPreferences.languages(mdLang.lang)
    private fun allBlockedGroups() = (blockedGroups().split(',') + parityPreferences.blockedGroups().get()).joinToString(",")
    private fun allBlockedUploaders() = (blockedUploaders().split(',') + parityPreferences.blockedUploaders().get()).joinToString(",")

    init {
        migrateLegacyCoverQuality()
    }

    private fun migrateLegacyCoverQuality() {
        val legacy = sourcePreferences.getString("thumbnailQuality_${mdLang.lang}", null) ?: return
        sourcePreferences.edit().remove("thumbnailQuality_${mdLang.lang}").apply()
        if (legacy == ".256.jpg" || legacy == ".512.jpg") {
            parityPreferences.coverQuality().set(exh.md.utils.MangaDexCoverQuality.DATA_SAVER.value)
        }
    }

    private val mangadexService by lazy {
        MangaDexService(MangaDexRateLimit.limited(client.newBuilder()).build(), headers)
    }
    private val mangadexAuthService by lazy {
        MangaDexAuthService(baseHttpClient, headers)
    }
    private val apiMangaParser by lazy {
        ApiMangaParser(mdLang.lang)
    }
    private val followsHandler by lazy {
        FollowsHandler(mdLang.lang, mangadexAuthService)
    }
    private val mangaHandler by lazy {
        MangaHandler(mdLang.lang, mangadexService, apiMangaParser)
    }
    private val mangaPlusHandler by lazy {
        MangaPlusHandler(network.client)
    }
    private val comikeyHandler by lazy {
        ComikeyHandler(network.client, network.defaultUserAgentProvider())
    }
    private val bilibiliHandler by lazy {
        BilibiliHandler(network.client)
    }
    private val azukHandler by lazy {
        AzukiHandler(network.client, network.defaultUserAgentProvider())
    }
    private val mangaHotHandler by lazy {
        MangaHotHandler(network.client, network.defaultUserAgentProvider())
    }
    private val namicomiHandler by lazy {
        NamicomiHandler(network.client, network.defaultUserAgentProvider())
    }
    private val pageHandler by lazy {
        PageHandler(
            headers,
            mangadexService,
            mangaPlusHandler,
            comikeyHandler,
            bilibiliHandler,
            azukHandler,
            mangaHotHandler,
            namicomiHandler,
            MangaUpHandler(network.client),
        )
    }


    override fun getFilterList(): FilterList =
        FilterHandler(parityPreferences.visibleRatings().get(), parityPreferences.showRatingFilter().get()).getMDFilterList()

    override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage =
        MangaDexSearch(this).search(page, query, filters)

    @Deprecated("Use the suspend API instead")
    override fun fetchSearchManga(page: Int, query: String, filters: FilterList): Observable<MangasPage> =
        runAsObservable { getSearchManga(page, query, filters) }

    override suspend fun getPopularManga(page: Int): MangasPage = getSearchManga(page, "", getFilterList())

    @Deprecated("Use the suspend API instead")
    override fun fetchPopularManga(page: Int): Observable<MangasPage> = runAsObservable { getPopularManga(page) }
    // UrlImportableSource methods
    override suspend fun mapUrlToMangaUrl(uri: Uri): String? {
        val lcFirstPathSegment = uri.pathSegments.firstOrNull()?.lowercase() ?: return null

        return if (lcFirstPathSegment == "title" || lcFirstPathSegment == "manga") {
            MdUtil.buildMangaUrl(uri.pathSegments[1])
        } else {
            null
        }
    }

    override fun mapUrlToChapterUrl(uri: Uri): String? {
        if (!uri.pathSegments.firstOrNull().equals("chapter", true)) return null
        val id = uri.pathSegments.getOrNull(1) ?: return null
        return MdApi.chapter + '/' + id
    }

    override suspend fun mapChapterUrlToMangaUrl(uri: Uri): String? {
        val id = uri.pathSegments.getOrNull(1) ?: return null
        return mangaHandler.getMangaFromChapterId(id)?.let { MdUtil.buildMangaUrl(it) }
    }

    @Deprecated("Use the suspend API instead", replaceWith = ReplaceWith("getLatestUpdates"))
    override fun fetchLatestUpdates(page: Int): Observable<MangasPage> {
        return runAsObservable { getLatestUpdates(page) }
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage {
        val features = MangaDexFeatures(this)
        val result = features.feed((page - 1).coerceAtLeast(0) * 100, followed = false)
        return MangasPage(result.entries.distinctBy { it.manga.id }.map { MdUtil.createMangaEntry(it.manga, mdLang.lang) }, result.hasNext)
    }

    // KMK -->
    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate = coroutineScope {
        if (fetchDetails && fetchChapters) {
            // The chapter feed's numbers replace the details' aggregate request.
            val (chapterList, numbers) = mangaHandler.getChapterListWithNumbers(
                manga, allBlockedGroups(), allBlockedUploaders(), chapterLanguages(), parityPreferences.includeUnavailable().get(),
            )
            return@coroutineScope SMangaUpdate(getMangaDetails(manga, numbers), chapterList)
        }
        val asyncManga = if (fetchDetails) async { getMangaDetails(manga) } else null
        val asyncChapters = if (fetchChapters) async { getChapterList(manga) } else null
        SMangaUpdate(asyncManga?.await() ?: manga, asyncChapters?.await() ?: chapters)
    }

    /** Batches details and statistics for a library update's titles; see [MangaDexUpdatePrefetch]. */
    suspend fun <T> prefetchForUpdate(mangaUrls: List<String>, block: suspend () -> T): T =
        MangaDexUpdatePrefetch.around(mangadexService, mangaUrls.map { MdUtil.getMangaId(it) }, block)
    // KMK <--

    @Deprecated("Use the combined suspend API instead", replaceWith = ReplaceWith("getMangaUpdate"))
    override fun fetchMangaDetails(manga: SManga): Observable<SManga> {
        return mangaHandler.fetchMangaDetailsObservable(
            manga,
            id,
            tryUsingFirstVolumeCover(),
            altTitlesInDesc(),
            finalChapterInDesc(),
            preferExtensionLangTitle(),
        )
    }

    internal suspend fun getMangaDetails(manga: SManga, simpleChapters: List<String>? = null): SManga {
        return mangaHandler.getMangaDetails(
            manga,
            id,
            tryUsingFirstVolumeCover(),
            altTitlesInDesc(),
            finalChapterInDesc(),
            preferExtensionLangTitle(),
            simpleChapters,
        )
    }

    @Deprecated("Use the combined suspend API instead", replaceWith = ReplaceWith("getMangaUpdate"))
    override fun fetchChapterList(manga: SManga): Observable<List<SChapter>> {
        return runAsObservable { getChapterList(manga) }
    }

    /** Which of these chapter addresses MangaDex still offers to read, whatever the reader's filters say. */
    suspend fun readableChapters(urls: List<String>): Set<String> = withIOContext {
        val byId = urls.associateBy(MdUtil::getChapterId).filterKeys { runCatching { UUID.fromString(it) }.isSuccess }
        byId.keys.chunked(100).flatMap { mangadexService.viewChaptersById(it).data }
            .filterNot { it.attributes.isUnavailable }
            .mapNotNullTo(hashSetOf()) { byId[it.id] }
    }

    private suspend fun getChapterList(manga: SManga): List<SChapter> {
        return mangaHandler.getChapterList(
            manga, allBlockedGroups(), allBlockedUploaders(), chapterLanguages(), parityPreferences.includeUnavailable().get(),
        )
    }

    @Deprecated("Use the suspend API instead", replaceWith = ReplaceWith("getPageList"))
    override fun fetchPageList(chapter: SChapter): Observable<List<Page>> {
        return runAsObservable { pageHandler.fetchPageList(chapter, usePort443Only(), dataSaver(), delegate) }
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        return pageHandler.fetchPageList(chapter, usePort443Only(), dataSaver(), delegate)
    }

    override suspend fun getImage(page: Page): Response {
        pageHandler.getImageCall(page)?.let { return it.awaitSuccess() }
        try {
            val response = super.getImage(page)
            if (response.isSuccessful) return response
            val fallback = MangaDexImageFallback.url(page.imageUrl, page.url)
            if (fallback == null || response.code !in 500..599) return response
            response.close()
            return network.client.newCall(GET(fallback, headers)).awaitSuccess()
        } catch (e: Exception) {
            if (e !is IOException && e !is HttpException) throw e
            val fallback = MangaDexImageFallback.url(page.imageUrl, page.url) ?: throw e
            return network.client.newCall(GET(fallback, headers)).awaitSuccess()
        }
    }

    @Deprecated("Use the suspend API instead", replaceWith = ReplaceWith("getImageUrl"))
    override fun fetchImageUrl(page: Page): Observable<String> {
        return pageHandler.fetchImageUrl(page) {
            @Suppress("DEPRECATION")
            super.fetchImageUrl(it)
        }
    }

    override suspend fun getImageUrl(page: Page): String {
        return pageHandler.getImageUrl(page) {
            super.getImageUrl(page)
        }
    }

    // MetadataSource methods
    override val metaClass: KClass<MangaDexSearchMetadata> = MangaDexSearchMetadata::class

    override fun newMetaInstance() = MangaDexSearchMetadata()

    override suspend fun parseIntoMetadata(
        metadata: MangaDexSearchMetadata,
        input: Triple<MangaDto, List<String>, StatisticsMangaDto>,
    ) {
        apiMangaParser.parseIntoMetadata(
            metadata,
            input.first,
            input.second,
            input.third,
            null,
            altTitlesInDesc(),
            finalChapterInDesc(),
            preferExtensionLangTitle(),
        )
    }

    // LoginSource methods
    override val requiresLogin: Boolean = false

    override val twoFactorAuth = LoginSource.AuthSupport.NOT_SUPPORTED

    override fun isLogged(): Boolean {
        return mdList.isLoggedIn
    }

    override fun getUsername(): String {
        return mdList.getUsername()
    }

    override fun getPassword(): String {
        return mdList.getPassword()
    }

    suspend fun login(authCode: String, verifier: String): Boolean {
        return loginHelper.login(authCode, verifier)
    }

    override suspend fun logout(): Boolean {
        return loginHelper.logout()
    }

    // FollowsSource methods
    override suspend fun fetchFollows(page: Int): MangasPage {
        return followsHandler.fetchFollows(page)
    }

    override suspend fun fetchAllFollows(): List<Pair<SManga, MangaDexSearchMetadata>> {
        return followsHandler.fetchAllFollows()
    }

    suspend fun updateFollowStatus(mangaID: String, followStatus: FollowStatus): Boolean {
        return followsHandler.updateFollowStatus(mangaID, followStatus)
    }

    suspend fun fetchTrackingInfo(url: String): Track {
        return followsHandler.fetchTrackingInfo(url)
    }

    suspend fun fetchTrackingInfo(urls: List<String>): Map<String, Track> {
        return followsHandler.fetchTrackingInfo(urls)
    }

    // Tracker methods
    /*suspend fun updateReadingProgress(track: Track): Boolean {
        return followsHandler.updateReadingProgress(track)
    }*/

    suspend fun updateRating(track: Track): Boolean {
        return followsHandler.updateRating(track)
    }

    // RandomMangaSource method
    override suspend fun fetchRandomMangaUrl(): String {
        return mangaHandler.fetchRandomMangaId()
    }

    suspend fun getMangaMetadata(track: Track): SManga {
        return mangaHandler.getMangaMetadata(
            track,
            id,
            tryUsingFirstVolumeCover(),
            altTitlesInDesc(),
            finalChapterInDesc(),
            preferExtensionLangTitle(),
        )
    }

    companion object {
        private const val dataSaverPref = "dataSaverV5"
        fun getDataSaverPreferenceKey(dexLang: String): String {
            return "${dataSaverPref}_$dexLang"
        }

        private const val standardHttpsPortPref = "usePort443"
        fun getStandardHttpsPreferenceKey(dexLang: String): String {
            return "${standardHttpsPortPref}_$dexLang"
        }

        private const val blockedGroupsPref = "blockedGroups"
        fun getBlockedGroupsPrefKey(dexLang: String): String {
            return "${blockedGroupsPref}_$dexLang"
        }

        private const val blockedUploaderPref = "blockedUploader"
        fun getBlockedUploaderPrefKey(dexLang: String): String {
            return "${blockedUploaderPref}_$dexLang"
        }

        private const val tryUsingFirstVolumeCoverPref = "tryUsingFirstVolumeCover"
        fun getTryUsingFirstVolumeCoverKey(dexLang: String): String {
            return "${tryUsingFirstVolumeCoverPref}_$dexLang"
        }

        private const val altTitlesInDescPref = "altTitlesInDesc"
        fun getAltTitlesInDescKey(dexLang: String): String {
            return "${altTitlesInDescPref}_$dexLang"
        }

        private const val finalChapterInDescPref = "finalChapterInDesc"
        fun getFinalChapterInDescPrefKey(dexLang: String): String {
            return "${finalChapterInDescPref}_$dexLang"
        }

        private const val preferExtensionLangTitlePref = "preferExtensionLangTitle"
        fun getPreferExtensionLangTitlePrefKey(dexLang: String): String {
            return "${preferExtensionLangTitlePref}_$dexLang"
        }
    }
}
