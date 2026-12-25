package dev.errnolink.tsuzuki.mangadex

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.SystemClock
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import dev.errnolink.tsuzuki.designsystem.ContextMenu
import dev.errnolink.tsuzuki.designsystem.ContextMenuAction
import dev.errnolink.tsuzuki.designsystem.DetentSheet
import dev.errnolink.tsuzuki.designsystem.GroupedRow
import dev.errnolink.tsuzuki.designsystem.InsetGroupedList
import dev.errnolink.tsuzuki.designsystem.TsuzukiCorners
import dev.errnolink.tsuzuki.designsystem.TsuzukiText
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.designsystem.rememberCoverArrivalState
import dev.errnolink.tsuzuki.designsystem.Skeleton
import dev.errnolink.tsuzuki.ui.shell.ShellBadge
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceScreen
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import eu.kanade.tachiyomi.ui.webview.WebViewActivity
import exh.md.dto.RelationshipDto
import exh.md.dto.MangaDataDto
import exh.md.dto.StatisticsDto
import exh.md.handlers.MangaDexFeatureMapper
import exh.md.handlers.MangaDexFeatures
import exh.md.handlers.MangaDexStatistics
import exh.md.service.MangaDexService
import exh.md.service.MangaDexFeatureRequests
import exh.md.service.SimilarService
import exh.md.service.ThirdPartySimilarService
import exh.md.utils.MdUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import mihon.domain.manga.model.toDomainManga
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.text.NumberFormat
import eu.kanade.tachiyomi.source.model.SManga

data class MergedRecommendationItem(
    val title: String,
    val subtitle: String,
    val badge: String,
    val coverUrl: String?,
    val dexId: String? = null,
    val searchQuery: String? = null,
    val openUrl: String? = null,
)

internal data class MangaDexDetailsData(
    val source: MangaDexContext? = null,
    val statistics: MangaDexStatistics? = null,
    val creators: List<RelationshipDto> = emptyList(),
    val altTitles: List<String> = emptyList(),
    val recommendations: List<MergedRecommendationItem> = emptyList(),
    val recsLoading: Boolean = false,
    val error: String? = null,
) {
    val isMangaDex: Boolean get() = source != null
}

/**
 * Session-scoped store so the hero rating line, About rows, Similar grid and the legacy
 * details section share ONE network pass per title instead of refetching per composable.
 */
internal object MangaDexDetailsStore {
    private const val TTL_MS = 5 * 60 * 1000L
    private const val MAX_ENTRIES = 32
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val entries: MutableMap<Long, Entry> = java.util.Collections.synchronizedMap(
        object : java.util.LinkedHashMap<Long, Entry>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Entry>): Boolean =
                if (size > MAX_ENTRIES) {
                    eldest.value.job?.cancel()
                    true
                } else {
                    false
                }
        },
    )

    private class Entry(val state: MutableStateFlow<MangaDexDetailsData>) {
        @Volatile var job: Job? = null
        @Volatile var startedAtMs: Long = 0L
        val recsWanted = MutableStateFlow(false)
    }

    private fun entryFor(mangaId: Long): Entry =
        synchronized(entries) { entries.getOrPut(mangaId) { Entry(MutableStateFlow(MangaDexDetailsData())) } }

    fun flow(mangaId: Long): StateFlow<MangaDexDetailsData> {
        val entry = entryFor(mangaId)
        if (entry.job == null || SystemClock.elapsedRealtime() - entry.startedAtMs > TTL_MS) start(entry, mangaId)
        return entry.state
    }

    fun refresh(mangaId: Long) {
        entries[mangaId]?.let { start(it, mangaId) }
    }

    fun requestRecommendations(mangaId: Long) {
        val entry = entryFor(mangaId)
        entry.recsWanted.value = true
        if (entry.state.value.recommendations.isEmpty()) entry.state.value = entry.state.value.copy(recsLoading = true)
        if (entry.job == null) start(entry, mangaId)
    }

    private fun start(entry: Entry, mangaId: Long) {
        entry.job?.cancel()
        entry.startedAtMs = SystemClock.elapsedRealtime()
        entry.job = scope.launch { load(mangaId, entry) }
    }

    private suspend fun load(mangaId: Long, entry: Entry) {
        val state = entry.state
        withContext(Dispatchers.IO) {
            state.value = if (state.value.source != null) {
                state.value.copy(error = null)
            } else {
                MangaDexDetailsData()
            }
            val resolved = resolveMangaDex(mangaId) ?: run {
                android.util.Log.w("TsuzukiMD", "details: no MangaDex source for manga $mangaId")
                state.value = MangaDexDetailsData()
                return@withContext
            }
            val id = MdUtil.getMangaId(resolved.manga.url)
            state.value = state.value.copy(source = resolved)
            val trackerLinks = CompletableDeferred<Map<String, String>>()
            coroutineScope {
                launch { loadDetails(mangaId, id, resolved, state, trackerLinks) }
                launch { loadRecommendations(mangaId, id, resolved, entry, trackerLinks) }
            }
        }
    }

    private suspend fun loadDetails(
        mangaId: Long,
        id: String,
        resolved: MangaDexContext,
        state: MutableStateFlow<MangaDexDetailsData>,
        trackerLinks: CompletableDeferred<Map<String, String>>,
    ) {
        val client = resolved.source.baseHttpClient
        val features = MangaDexFeatures(resolved.source)
        try {
            val manga = MangaDexSharedFetch.viewManga(client, id).data
            trackerLinks.complete(MangaDexFeatureMapper.trackerLinks(manga.attributes.links))
            state.value = state.value.copy(
                creators = manga.relationships.filter { it.type == "author" || it.type == "artist" }.distinctBy { it.id },
                altTitles = manga.attributes.altTitles.mapNotNull { it["en"] ?: it.values.firstOrNull() },
            )
            val stats = features.request<StatisticsDto>(MangaDexFeatureRequests.statistics(id)).statistics.getValue(id)
            val statistics = MangaDexFeatureMapper.statistics(
                stats,
                MangaDexFeatureMapper.estimatedMissing(MangaDexSharedFetch.aggregate(client, id, features.language)),
            )
            state.value = state.value.copy(statistics = statistics)
            MangaDexHeroStatsCache.put(mangaId, MangaDexHeroStats(statistics.rating, statistics.follows))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("TsuzukiMD", "details: load failed for $mangaId", e)
            state.value = state.value.copy(error = e.message ?: "MangaDex details could not be loaded")
        } finally {
            trackerLinks.complete(emptyMap())
        }
    }

    private suspend fun loadRecommendations(
        mangaId: Long,
        id: String,
        resolved: MangaDexContext,
        entry: Entry,
        trackerLinks: CompletableDeferred<Map<String, String>>,
    ) {
        val state = entry.state
        entry.recsWanted.first { it }
        state.value = state.value.copy(recsLoading = true)
        val client = resolved.source.baseHttpClient
        val mangaDexService = MangaDexService(client, MangaDexFeatureRequests.headers)
        val lang = MangaDexFeatures(resolved.source).language
        suspend fun lookup(ids: List<String>): Map<String, MangaDataDto> =
            ids.chunked(LOOKUP_BATCH).flatMap { chunk ->
                runCatching { mangaDexService.viewMangas(chunk).data }.getOrDefault(emptyList())
            }.onEach { lookedUp.put(it.id, it) }.associateBy { it.id }
        fun coverOf(dto: MangaDataDto?): String? = dto?.let { d ->
            d.relationships.firstOrNull { it.type == "cover_art" }?.attributes?.fileName?.let { MdUtil.cdnCoverUrl(d.id, it) }
        }
        try {
            coroutineScope {
                val thirdPartyDef = async {
                    runCatching {
                        ThirdPartySimilarService(client, Injekt.get<Application>()).fetchRecommendations(id, trackerLinks.await())
                    }.getOrDefault(emptyList())
                }
                val seenDexIds = mutableSetOf(id)
                val matches = runCatching { SimilarService(client).getSimilarManga(id) }.getOrNull()
                    ?.matches.orEmpty()
                    .filter { seenDexIds.add(it.id) }
                val similarDtos = lookup(matches.map { it.id })
                val similarItems = matches.map { match ->
                    val dto = similarDtos[match.id]
                    val title = dto?.let { MdUtil.getTitleFromManga(it.attributes, lang, true) }
                        ?: match.title["en"] ?: match.title.values.firstOrNull() ?: "Similar title"
                    MergedRecommendationItem(
                        title = title,
                        subtitle = String.format("%.0f%% match", match.score * 100),
                        badge = "MangaDex",
                        coverUrl = coverOf(dto),
                        dexId = match.id,
                        searchQuery = title,
                    )
                }
                if (similarItems.isNotEmpty()) state.value = state.value.copy(recommendations = similarItems)

                val recommendedItems = runCatching { MangaDexFeatures(resolved.source).recommendations(id) }
                    .getOrDefault(emptyList())
                    .filter { seenDexIds.add(it.id) }
                    .onEach { lookedUp.put(it.id, it) }
                    .map { dto ->
                        val title = MdUtil.getTitleFromManga(dto.attributes, lang, true)
                        MergedRecommendationItem(
                            title = title,
                            subtitle = "Recommended",
                            badge = "MangaDex",
                            coverUrl = coverOf(dto),
                            dexId = dto.id,
                            searchQuery = title,
                        )
                    }
                if (recommendedItems.isNotEmpty()) {
                    state.value = state.value.copy(recommendations = similarItems + recommendedItems)
                }

                val thirdParty = thirdPartyDef.await().filter { rec -> rec.mangadexId.let { it == null || seenDexIds.add(it) } }
                val thirdPartyDtos = lookup(thirdParty.mapNotNull { it.mangadexId })
                val thirdPartyItems = thirdParty.map { rec ->
                    val dto = rec.mangadexId?.let(thirdPartyDtos::get)
                    MergedRecommendationItem(
                        title = rec.title,
                        subtitle = rec.scoreOrVotes,
                        badge = rec.source,
                        coverUrl = rec.coverUrl ?: coverOf(dto),
                        dexId = rec.mangadexId,
                        searchQuery = rec.title,
                        openUrl = rec.originalUrl,
                    )
                }
                state.value = state.value.copy(recommendations = similarItems + recommendedItems + thirdPartyItems, recsLoading = false)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("TsuzukiMD", "details: recommendations failed for $mangaId", e)
            state.value = state.value.copy(recsLoading = false)
        }
    }

    suspend fun localMangaId(item: MergedRecommendationItem, context: MangaDexContext): Long? = withContext(Dispatchers.IO) {
        val dexId = item.dexId ?: return@withContext null
        runCatching {
            val dto = lookedUp.get(dexId)
                ?: MangaDexService(context.source.baseHttpClient, MangaDexFeatureRequests.headers).viewMangas(listOf(dexId)).data.firstOrNull()
                ?: return@runCatching null
            val lang = MangaDexFeatures(context.source).language
            Injekt.get<NetworkToLocalManga>()(MdUtil.createMangaEntry(dto, lang).toDomainManga(context.source.id), updateInfo = false).id
        }.getOrNull()
    }

    private val lookedUp = android.util.LruCache<String, MangaDataDto>(256)
    private const val LOOKUP_BATCH = 100
}

data class MangaDexHeroStats(val rating: Double?, val follows: Long?)

private object MangaDexHeroStatsCache {
    private val prefs by lazy {
        Injekt.get<Application>().getSharedPreferences("tsuzuki_md_hero_stats", android.content.Context.MODE_PRIVATE)
    }

    fun get(mangaId: Long): MangaDexHeroStats? {
        val raw = prefs.getString(mangaId.toString(), null) ?: return null
        val (rating, follows) = raw.split('|').takeIf { it.size == 2 } ?: return null
        return MangaDexHeroStats(rating.toDoubleOrNull(), follows.toLongOrNull()).takeIf { it.rating != null || it.follows != null }
    }

    fun warmUp() {
        prefs.all
    }

    fun put(mangaId: Long, stats: MangaDexHeroStats) {
        if (stats.rating == null && stats.follows == null) return
        prefs.edit().putString(mangaId.toString(), "${stats.rating ?: ""}|${stats.follows ?: ""}").apply()
    }
}

internal fun warmUpMangaDexHeroStatsCache() {
    MangaDexHeroStatsCache.warmUp()
}

@Composable
fun rememberMangaDexHeroStats(mangaId: Long): MangaDexHeroStats? {
    val data by MangaDexDetailsStore.flow(mangaId).collectAsState()
    val cached = remember(mangaId) { MangaDexHeroStatsCache.get(mangaId) }
    val stats = data.statistics ?: return cached
    return remember(stats) { MangaDexHeroStats(stats.rating, stats.follows) }
}

@Composable
fun MangaDexRatingSheet(
    mangaId: Long,
    visible: Boolean,
    onDismissRequest: () -> Unit,
) {
    val data by MangaDexDetailsStore.flow(mangaId).collectAsState()
    val stats = data.statistics ?: return
    DetentSheet(
        visible,
        "Rating distribution",
        onDismissRequest = onDismissRequest,
    ) {
        RatingDistributionRows(stats)
    }
}

@Composable
fun MangaDexAboutRows(mangaId: Long) {
    val data by MangaDexDetailsStore.flow(mangaId).collectAsState()
    val sourceContext = data.source ?: return
    val activity = LocalContext.current
    val manga = sourceContext.manga
    val numbers = remember { NumberFormat.getIntegerInstance() }
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        data.statistics?.let { stats ->
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                TsuzukiText("MangaDex rating", style = TsuzukiTheme.typography.footnote, color = TsuzukiTheme.colors.secondary)
                Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    TsuzukiText(
                        stats.rating?.let { String.format("%.2f", it) } ?: "Not rated",
                        style = TsuzukiTheme.typography.title1,
                    )
                    RatingDistributionRows(
                        stats,
                        modifier = Modifier.weight(1f),
                        labelStyle = false,
                    )
                }
            }
        }
        InsetGroupedList(title = "Information") {
            manga.author?.takeIf { it.isNotBlank() }?.let { GroupedRow("Author", value = it) }
            manga.artist?.takeIf { it.isNotBlank() && it != manga.author }?.let { GroupedRow("Artist", value = it) }
            val status = when (manga.status.toInt()) {
                SManga.ONGOING -> MR.strings.ongoing
                SManga.COMPLETED -> MR.strings.completed
                SManga.LICENSED -> MR.strings.licensed
                SManga.PUBLISHING_FINISHED -> MR.strings.publishing_finished
                SManga.CANCELLED -> MR.strings.cancelled
                SManga.ON_HIATUS -> MR.strings.on_hiatus
                else -> null
            }
            status?.let { GroupedRow("Status", value = stringResource(it)) }
            data.statistics?.let { stats ->
                GroupedRow("Follows", value = stats.follows?.let(numbers::format) ?: "Not available")
                GroupedRow(
                    "Comments",
                    value = numbers.format(stats.comments),
                    chevron = stats.threadId != null,
                    onClick = stats.threadId?.let { thread ->
                        { sourceContext.openThread(activity, thread) }
                    },
                )
                stats.estimatedMissing?.let { missing ->
                    GroupedRow("Estimated missing chapters", value = numbers.format(missing))
                }
                if (stats.unavailable > 0) GroupedRow("Unavailable chapters", value = numbers.format(stats.unavailable))
            }
            if (data.altTitles.isNotEmpty()) {
                GroupedRow("Alt titles", subtitle = data.altTitles.joinToString("\n"))
            }
        }
        val namedCreators = remember(data.creators) { data.creators.filter { !it.attributes?.name.isNullOrBlank() } }
        if (namedCreators.isNotEmpty()) {
            InsetGroupedList(title = "Creators") {
                namedCreators.forEach { creator ->
                    CreatorBrowseRow(
                        creator = creator,
                        sourceId = sourceContext.source.id,
                    )
                }
            }
        }
    }
}

@Composable
fun MangaDexSimilarGrid(mangaId: Long, modifier: Modifier = Modifier) {
    LaunchedEffect(mangaId) { MangaDexDetailsStore.requestRecommendations(mangaId) }
    val data by MangaDexDetailsStore.flow(mangaId).collectAsState()
    if (data.recommendations.isEmpty() && !data.recsLoading) {
        Box(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 32.dp), contentAlignment = Alignment.Center) {
            TsuzukiText(
                when {
                    data.error != null -> "Couldn't load similar titles. Pull to refresh or try again later."
                    data.source == null -> "Similar titles come from MangaDex and aren't available for this title."
                    else -> "No similar titles found."
                },
                style = TsuzukiTheme.typography.subhead,
                color = TsuzukiTheme.colors.secondary,
            )
        }
        return
    }
    if (data.recommendations.isEmpty()) {
        LazyVerticalGrid(
            columns = GridCells.Fixed(3),
            modifier = modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(6) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Skeleton(
                        Modifier
                            .fillMaxWidth()
                            .aspectRatio(2f / 3f)
                            .clip(RoundedCornerShape(TsuzukiCorners.cover)),
                    )
                    Skeleton(
                        Modifier
                            .fillMaxWidth(0.9f)
                            .height(14.dp)
                            .clip(RoundedCornerShape(4.dp)),
                    )
                    Skeleton(
                        Modifier
                            .fillMaxWidth(0.55f)
                            .height(12.dp)
                            .clip(RoundedCornerShape(4.dp)),
                    )
                }
            }
        }
        return
    }
    val arrivals = rememberCoverArrivalState()
    val source = data.source ?: return
    val showBadge = remember(data.recommendations) {
        data.recommendations.mapTo(HashSet()) { it.badge }.size > 1
    }
    LazyVerticalGrid(
        flingBehavior = dev.errnolink.tsuzuki.designsystem.tsuzukiFlingBehavior(),
        columns = GridCells.Fixed(3),
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        gridItems(data.recommendations, key = { it.dexId ?: it.openUrl ?: it.title }) { item ->
            RecommendationCard(item, source, arrivals, showBadge = showBadge)
        }
    }
}

@Composable
fun MangaDexDetailsSection(mangaId: Long) {
    LaunchedEffect(mangaId) { MangaDexDetailsStore.requestRecommendations(mangaId) }
    val context = LocalContext.current
    val navigator = LocalNavigator.currentOrThrow
    val state by MangaDexDetailsStore.flow(mangaId).collectAsState()
    val source = state.source ?: return
    var showDistribution by remember { mutableStateOf(false) }
    val numbers = remember { NumberFormat.getIntegerInstance() }
    val namedCreators = remember(state.creators) { state.creators.filter { !it.attributes?.name.isNullOrBlank() } }
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        InsetGroupedList(
            title = "MangaDex",
            footer = if (state.statistics?.estimatedMissing != null) {
                "Missing-chapter estimates use MangaDex aggregate numbering; specials and volume resets may affect them."
            } else {
                null
            },
        ) {
            state.statistics?.let { stats ->
                GroupedRow("Rating", value = stats.rating?.let { String.format(java.util.Locale.getDefault(), "%.2f / 10", it) } ?: "Not rated", chevron = true, onClick = { showDistribution = true })
                GroupedRow("Follows", value = stats.follows?.let(numbers::format) ?: "Not available")
                GroupedRow(
                    "Comments",
                    value = numbers.format(stats.comments),
                    chevron = stats.threadId != null,
                    onClick = stats.threadId?.let { thread -> { source.openThread(context, thread) } },
                )
                stats.estimatedMissing?.let { missing ->
                    GroupedRow("Estimated missing chapters", value = numbers.format(missing))
                }
                if (stats.unavailable > 0) GroupedRow("Unavailable chapters", value = numbers.format(stats.unavailable))
            }
            state.error?.let { GroupedRow("Statistics unavailable", subtitle = it, value = "Retry", onClick = { MangaDexDetailsStore.refresh(mangaId) }) }
            if (state.statistics == null && state.error == null) GroupedRow("Loading statistics…")
        }
        if (namedCreators.isNotEmpty()) InsetGroupedList(title = "Creators") {
            namedCreators.forEach { creator ->
                CreatorBrowseRow(
                    creator = creator,
                    sourceId = source.source.id,
                )
            }
        }
        if (state.recommendations.isNotEmpty()) {
            val arrivals = rememberCoverArrivalState()
            val showBadge = remember(state.recommendations) {
                state.recommendations.mapTo(HashSet()) { it.badge }.size > 1
            }
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                TsuzukiText("Recommendations", Modifier.padding(horizontal = 20.dp), TsuzukiTheme.typography.title3)
                LazyRow(
                    flingBehavior = dev.errnolink.tsuzuki.designsystem.tsuzukiFlingBehavior(),
                    contentPadding = PaddingValues(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    items(state.recommendations, key = { it.dexId ?: it.openUrl ?: it.title }) { item ->
                        RecommendationCard(item, source, arrivals, width = 138.dp, showBadge = showBadge)
                    }
                }
            }
        }
    }
    state.statistics?.let { stats ->
        DetentSheet(
            showDistribution,
            "Rating distribution",
            onDismissRequest = { showDistribution = false },
        ) {
            RatingDistributionRows(stats)
        }
    }
}

@Composable
private fun RatingDistributionRows(
    stats: MangaDexStatistics,
    modifier: Modifier = Modifier,
    labelStyle: Boolean = true,
) {
    val max = stats.distribution.values.maxOrNull()?.coerceAtLeast(1) ?: 1
    val numbers = remember { NumberFormat.getIntegerInstance() }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(5.dp)) {
        stats.distribution.entries.sortedByDescending { it.key }.forEach { (rating, votes) ->
            val fraction = votes.toFloat() / max
            val fill by animateFloatAsState(
                fraction,
                if (TsuzukiTheme.motion.reduced) snap() else tween(220),
                label = "Rating bar fill",
            )
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (labelStyle) {
                    TsuzukiText(rating.toString(), Modifier.width(24.dp), TsuzukiTheme.typography.footnote)
                }
                Box(Modifier.weight(1f).height(8.dp).background(TsuzukiTheme.colors.elevated)) {
                    Box(Modifier.fillMaxWidth(fill.coerceIn(0f, 1f)).height(8.dp).background(TsuzukiTheme.colors.accent))
                }
                if (labelStyle) {
                    TsuzukiText(numbers.format(votes), Modifier.widthIn(min = 54.dp), TsuzukiTheme.typography.caption1)
                }
            }
        }
    }
}

@Composable
private fun CreatorBrowseRow(creator: RelationshipDto, sourceId: Long) {
    val context = LocalContext.current
    val navigator = LocalNavigator.currentOrThrow
    val name = creator.attributes?.name ?: return
    val browse = { navigator.push(BrowseSourceScreen(sourceId, "author:${creator.id}")); Unit }
    ContextMenu(
        name,
        listOf(
            ContextMenuAction("Browse titles", onClick = browse),
            ContextMenuAction("Copy name") { (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Creator", name)) },
        ),
        onClick = browse,
    ) {
        GroupedRow(name, subtitle = creator.type.replaceFirstChar(Char::uppercase), chevron = true)
    }
}

@Composable
private fun RecommendationCard(
    item: MergedRecommendationItem,
    context: MangaDexContext,
    arrivals: dev.errnolink.tsuzuki.designsystem.CoverArrivalState,
    width: androidx.compose.ui.unit.Dp? = null,
    showBadge: Boolean = true,
) {
    val navigator = LocalNavigator.currentOrThrow
    val activity = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var opening by remember(item) { mutableStateOf(false) }
    var heroId by remember(item) { mutableStateOf<Long?>(null) }
    Column(
        (if (width != null) Modifier.width(width) else Modifier).clickable(enabled = !opening) {
            opening = true
            scope.launch {
                val localId = MangaDexDetailsStore.localMangaId(item, context)
                when {
                    localId != null -> {
                        heroId = localId
                        androidx.compose.runtime.withFrameNanos { }
                        androidx.compose.runtime.withFrameNanos { }
                        navigator.push(MangaScreen(localId, true))
                    }
                    item.searchQuery != null -> navigator.push(BrowseSourceScreen(context.source.id, item.searchQuery))
                    item.openUrl != null -> activity.startActivity(WebViewActivity.newIntent(activity, item.openUrl, context.source.id, item.title))
                }
                opening = false
            }
        },
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box {
            MangaDexRemoteCover(
                url = item.coverUrl,
                contentDescription = item.title,
                modifier = Modifier.fillMaxWidth(),
                arrivals = arrivals,
                heroMangaId = heroId,
            )
            if (showBadge && item.badge.isNotBlank()) {
                Box(Modifier.align(Alignment.TopEnd).padding(6.dp)) {
                    ShellBadge(item.badge)
                }
            }
        }
        TsuzukiText(
            item.title,
            modifier = Modifier.heightIn(min = 40.dp),
            style = TsuzukiTheme.typography.subhead,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        TsuzukiText(item.subtitle, style = TsuzukiTheme.typography.caption1, color = TsuzukiTheme.colors.secondary, maxLines = 1)
    }
}

private fun MangaDexContext.openThread(context: Context, threadId: Long) {
    context.startActivity(
        WebViewActivity.newIntent(context, "https://forums.mangadex.org/threads/$threadId", source.id, "MangaDex comments"),
    )
}
