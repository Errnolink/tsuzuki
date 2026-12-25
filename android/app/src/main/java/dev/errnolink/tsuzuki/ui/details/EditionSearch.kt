package dev.errnolink.tsuzuki.ui.details

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.designsystem.ChevronLeft
import dev.errnolink.tsuzuki.designsystem.GroupedRow
import dev.errnolink.tsuzuki.designsystem.InsetGroupedList
import dev.errnolink.tsuzuki.designsystem.groupedListGutter
import dev.errnolink.tsuzuki.designsystem.PillButton
import dev.errnolink.tsuzuki.designsystem.ProgressMark
import dev.errnolink.tsuzuki.designsystem.SearchField
import dev.errnolink.tsuzuki.designsystem.TsuzukiIcons
import dev.errnolink.tsuzuki.designsystem.TsuzukiText
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.designsystem.tsuzukiFlingBehavior
import eu.kanade.domain.manga.model.toSManga
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import mihon.domain.manga.model.toDomainManga
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.chapter.service.unavailable
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.model.Source
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

private suspend fun <T> Source.readOnlyRequest(request: suspend (HttpSource) -> T): Result<T> =
    withContext(Dispatchers.IO) {
        try {
            val provider = Injekt.get<SourceManager>().get(id) as? HttpSource ?: error("Source not installed")
            Result.success(request(provider))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

@Composable
internal fun EditionSearch(
    title: String,
    sources: List<Source>,
    coverage: MergeCoverage?,
    back: () -> Unit,
    merge: (Manga) -> Unit,
) {
    val focus = LocalFocusManager.current
    val gutter = groupedListGutter()
    val colors = TsuzukiTheme.colors
    val scroll = rememberLazyListState()
    var text by remember { mutableStateOf(title) }
    val query = text.trim()
    val results = remember(query, sources) { mutableStateMapOf<Long, Result<List<Manga>>>() }
    val retries = remember(query, sources) { mutableStateMapOf<Long, Int>() }
    val permits = remember { Semaphore(3) }
    var submitted by remember { mutableStateOf(title.trim()) }
    LaunchedEffect(query, sources) {
        scroll.scrollToItem(0)
        if (query.isBlank()) return@LaunchedEffect
        if (query != title.trim()) delay(350)
        submitted = query
    }
    if (query.isNotEmpty() && submitted == query) {
        sources.forEach { source ->
            key(source.id) {
                LaunchedEffect(query, sources, retries[source.id]) {
                    results.remove(source.id)
                    results[source.id] = permits.withPermit {
                        source.readOnlyRequest { provider ->
                            val page = provider.getSearchManga(1, query, provider.getFilterList())
                            val titles = page.mangas.distinctBy { it.url }.map { it.toDomainManga(source.id) }
                            orderMergeCandidates(titles, query)
                        }
                    }
                }
            }
        }
    }
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(start = gutter, end = gutter, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                Modifier.clickable(role = Role.Button, onClick = back).padding(top = 14.dp, bottom = 14.dp, end = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(TsuzukiIcons.ChevronLeft, null, Modifier.size(20.dp), tint = colors.accent)
                TsuzukiText(stringResource(MR.strings.label_sources), style = TsuzukiTheme.typography.subhead, color = colors.accent)
            }
            SearchField(
                value = text, onValueChange = { text = it },
                onSearch = { submitted = query; focus.clearFocus() },
                placeholder = stringResource(MR.strings.tsuzuki_search_for_this_title), modifier = Modifier.weight(1f),
            )
        }
        LazyColumn(
            modifier = Modifier.weight(1f), state = scroll, flingBehavior = tsuzukiFlingBehavior(),
            contentPadding = PaddingValues(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (query.isEmpty()) return@LazyColumn
            if (results.size < sources.size) {
                item("progress") {
                    Row(Modifier.padding(horizontal = gutter + 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        val label = stringResource(MR.strings.tsuzuki_searching_sources)
                        ProgressMark(results.size.toFloat() / sources.size, label)
                        TsuzukiText(label, style = TsuzukiTheme.typography.subhead, color = colors.secondary)
                    }
                }
            } else if (results.values.all { it.getOrNull()?.isEmpty() == true }) {
                item("none") {
                    TsuzukiText(
                        if (sources.size == 1) stringResource(MR.strings.tsuzuki_no_matches_on_source, sources.first().name)
                        else stringResource(MR.strings.tsuzuki_no_matches_any_source),
                        Modifier.padding(horizontal = gutter + 12.dp), TsuzukiTheme.typography.body, colors.secondary,
                    )
                }
            }
            sources.forEach { source ->
                val result = results[source.id] ?: return@forEach
                val titles = result.getOrNull()
                if (titles == null) {
                    item(source.id) {
                        InsetGroupedList {
                            GroupedRow(
                                title = if (sources.size == 1) stringResource(MR.strings.tsuzuki_search_failed) else source.visualName,
                                subtitle = if (sources.size > 1) stringResource(MR.strings.tsuzuki_search_failed) else null,
                                trailing = {
                                    TextAction(stringResource(MR.strings.action_retry)) { retries[source.id] = (retries[source.id] ?: 0) + 1 }
                                },
                            )
                        }
                    }
                } else if (titles.isNotEmpty()) {
                    item(source.id) {
                        InsetGroupedList(title = if (sources.size > 1) source.visualName else null) {
                            titles.forEachIndexed { index, candidate ->
                                key(candidate.url) { EditionRow(candidate, source, coverage, index < titles.lastIndex, merge) }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun EditionRow(
    manga: Manga,
    source: Source,
    coverage: MergeCoverage?,
    divider: Boolean,
    merge: (Manga) -> Unit,
) {
    var expanded by remember(manga.source, manga.url) { mutableStateOf(false) }
    val colors = TsuzukiTheme.colors
    val compare = stringResource(MR.strings.tsuzuki_merge_preview)
    Row(
        Modifier.fillMaxWidth().padding(end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.weight(1f)
                .clickable(role = Role.Button, onClickLabel = if (expanded) null else compare) { expanded = !expanded }
                .padding(start = 16.dp, end = 8.dp, top = 14.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            EditionCover(manga)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                TsuzukiText(
                    if (manga.id > 0) source.visualName else manga.title,
                    style = TsuzukiTheme.typography.headline, color = colors.text, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                manga.author?.takeIf(String::isNotBlank)?.let {
                    TsuzukiText(it, style = TsuzukiTheme.typography.footnote, color = colors.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (!expanded) TsuzukiText(compare, style = TsuzukiTheme.typography.footnote, color = colors.accent)
            }
        }
        PillButton(
            label = stringResource(MR.strings.tsuzuki_merge),
            onClick = { merge(manga) }, minWidth = 72.dp, tinted = true, prominent = false,
        )
    }
    if (expanded) {
        var attempt by remember { mutableIntStateOf(0) }
        val preview by produceState<Result<Set<Double>>?>(null, manga.source, manga.url, attempt) {
            value = null
            if (manga.id > 0 && attempt == 0) {
                val cached = Injekt.get<ChapterRepository>().getChapterByMangaId(manga.id, applyFilter = true)
                if (cached.isNotEmpty()) {
                    value = Result.success(cached.mapNotNullTo(mutableSetOf()) {
                        it.chapterNumber.takeIf { number -> it.isRecognizedNumber && number.isFinite() && !it.unavailable }
                    })
                    return@produceState
                }
            }
            value = source.readOnlyRequest { provider ->
                val update = provider.getMangaUpdate(manga.toSManga(), emptyList(), fetchDetails = false, fetchChapters = true)
                readableNumbers(manga.title, update.chapters)
            }
        }
        val numbers = preview?.getOrNull()
        val gain = remember(numbers, coverage) { numbers.orEmpty() - coverage?.available.orEmpty() }
        val fills = remember(numbers, coverage) { gain.intersect(coverage?.missing.orEmpty()) }
        val detail = when {
            preview == null || coverage == null -> stringResource(MR.strings.tsuzuki_loading_chapters)
            numbers == null -> stringResource(MR.strings.tsuzuki_merge_compare_failed)
            numbers.isEmpty() -> stringResource(MR.strings.tsuzuki_merge_no_numbers)
            gain.isEmpty() -> stringResource(MR.strings.tsuzuki_merge_overlap)
            else -> listOfNotNull(
                if (fills.isNotEmpty()) stringResource(MR.strings.tsuzuki_merge_fills, fills.releaseList()) else null,
                if (gain.size > fills.size) stringResource(MR.strings.tsuzuki_merge_adds, (gain - fills).releaseList()) else null,
            ).joinToString(" · ")
        }
        GroupedRow(
            title = detail,
            subtitle = if (!numbers.isNullOrEmpty()) {
                stringResource(MR.strings.tsuzuki_merge_range, remember(numbers) { numbers.releaseList() })
            } else null,
            trailing = if (preview?.isFailure == true) {
                { TextAction(stringResource(MR.strings.action_retry)) { attempt++ } }
            } else null,
        )
    } else if (divider) {
        Box(Modifier.fillMaxWidth().padding(start = 74.dp).height(0.5.dp).background(colors.separator))
    }
}
