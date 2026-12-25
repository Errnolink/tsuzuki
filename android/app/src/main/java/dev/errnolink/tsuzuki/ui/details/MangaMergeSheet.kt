package dev.errnolink.tsuzuki.ui.details

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.data.merge.edit.orderedMergeSheetReferences
import dev.errnolink.tsuzuki.data.merge.edit.resolveSingleLinkedTitleId
import dev.errnolink.tsuzuki.data.merge.use.isMergeUseEnabled
import dev.errnolink.tsuzuki.designsystem.DetentSheet
import dev.errnolink.tsuzuki.designsystem.GroupedRow
import dev.errnolink.tsuzuki.designsystem.InsetGroupedList
import dev.errnolink.tsuzuki.designsystem.groupedListGutter
import dev.errnolink.tsuzuki.designsystem.PillButton
import dev.errnolink.tsuzuki.designsystem.Search
import dev.errnolink.tsuzuki.designsystem.SearchField
import dev.errnolink.tsuzuki.designsystem.SheetKind
import dev.errnolink.tsuzuki.designsystem.SlidersHorizontal
import dev.errnolink.tsuzuki.designsystem.TsuzukiIcons
import dev.errnolink.tsuzuki.designsystem.TsuzukiText
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.designsystem.coverShape
import dev.errnolink.tsuzuki.designsystem.tsuzukiFlingBehavior
import dev.errnolink.tsuzuki.ui.shell.ShellCover
import eu.kanade.domain.source.interactor.GetEnabledSources
import eu.kanade.presentation.browse.components.SourceIcon
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.manga.MergedMangaData
import eu.kanade.tachiyomi.util.system.LocaleHelper
import exh.source.MERGED_SOURCE_ID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.manga.interactor.GetDuplicateLibraryManga
import tachiyomi.domain.manga.model.ConvertedMergeInfo
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MergedMangaReference
import tachiyomi.domain.manga.model.asMangaCover
import tachiyomi.domain.manga.repository.MergeOriginRepository
import tachiyomi.domain.source.model.Pin
import tachiyomi.domain.source.model.Source
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

@Composable
fun MangaMergeSheet(
    visible: Boolean,
    manga: Manga,
    mergedData: MergedMangaData?,
    converted: ConvertedMergeInfo? = mergedData?.converted,
    onDismissRequest: () -> Unit,
    onMergeCandidate: (Manga, () -> Unit) -> Unit,
    onDeleteMerge: (MergedMangaReference, () -> Unit) -> Unit,
    onOpenAdvancedSettings: (() -> Unit)? = null,
) {
    if (!visible) return
    val manager = remember { Injekt.get<SourceManager>() }
    val refs = remember(mergedData) {
        orderedMergeSheetReferences(mergedData)
    }
    val effectiveConverted = converted ?: mergedData?.converted
    val coverage by produceState<MergeCoverage?>(null, manga.id, effectiveConverted != null) {
        val repo = Injekt.get<ChapterRepository>()
        val chapters = when {
            effectiveConverted != null && isMergeUseEnabled() ->
                Injekt.get<MergeOriginRepository>().subscribeChaptersByConvertedMangaId(manga.id, applyFilter = true)
            manga.source == MERGED_SOURCE_ID ->
                repo.getMergedChapterByMangaIdAsFlow(manga.id, applyFilter = true)
            else ->
                repo.getChapterByMangaIdAsFlow(manga.id, applyFilter = true)
        }
        chapters.map { MergeCoverage.from(it) }.flowOn(Dispatchers.Default).collect { value = it }
    }
    val installed by produceState<List<Source>?>(null, manager) {
        Injekt.get<GetEnabledSources>().subscribe().collect { sources ->
            value = sources.distinctBy { it.id }
                .filter { it.id != MERGED_SOURCE_ID && manager.get(it.id) is HttpSource }
                .sortedByDescending { Pin.Pinned in it.pin }
        }
    }
    val available = remember(installed, refs, manga.source) {
        installed?.filterNot { source -> source.id == manga.source || refs.any { it.mangaSourceId == source.id } }
    }
    val library by produceState(emptyList<Manga>(), manga.id, available) {
        value = if (available.isNullOrEmpty()) emptyList() else withContext(Dispatchers.IO) {
            Injekt.get<GetDuplicateLibraryManga>().invoke(manga).mapNotNull { match ->
                match.manga.takeIf { candidate ->
                    candidate.title.trim().equals(manga.title.trim(), ignoreCase = true) &&
                        available.any { it.id == candidate.source }
                }
            }
        }
    }
    val linked = remember(mergedData, effectiveConverted, manga, installed, refs) {
        fun source(id: Long) = installed?.find { it.id == id } ?: manager.getOrStub(id).let {
            Source(id, it.lang, it.name, false, isStub = true)
        }
        if (refs.isEmpty()) {
            val singleTitleId = resolveSingleLinkedTitleId(manga.id, effectiveConverted)
            listOf(LinkedEdition(source(manga.source), singleTitleId, null, null))
        } else {
            refs.map { ref ->
                val otherTitle = mergedData?.manga?.get(ref.mangaId)?.title?.takeUnless { it == manga.title }
                LinkedEdition(source(ref.mangaSourceId), ref.mangaId, otherTitle, ref)
            }
        }
    }
    SourceSheet(
        manga, linked, coverage, available, library, onDismissRequest, onMergeCandidate,
        onDeleteMerge, onOpenAdvancedSettings,
    )
}

internal data class LinkedEdition(
    val source: Source,
    val titleId: Long?,
    val otherTitle: String?,
    val reference: MergedMangaReference?,
)

@Composable
internal fun SourceSheet(
    manga: Manga,
    linked: List<LinkedEdition>,
    coverage: MergeCoverage?,
    available: List<Source>?,
    library: List<Manga>,
    dismiss: () -> Unit,
    attach: (Manga, () -> Unit) -> Unit,
    detach: (MergedMangaReference, () -> Unit) -> Unit,
    settings: (() -> Unit)?,
) {
    val focus = LocalFocusManager.current
    val overview = rememberLazyListState()
    var selection by remember { mutableStateOf<List<Source>?>(null) }
    var filter by remember { mutableStateOf("") }
    var removing by remember { mutableStateOf<MergedMangaReference?>(null) }
    var busy by remember { mutableStateOf(false) }
    val targets = remember(selection, available) {
        val requested = selection
        when {
            requested == null -> emptyList()
            requested.size == 1 -> available.orEmpty().filter { it.id == requested.single().id }
            else -> {
                val ids = requested.mapTo(hashSetOf()) { it.id }
                available.orEmpty().filter { it.id in ids }
            }
        }
    }
    val linkIds = remember(linked) { linked.map { it.reference?.id } }
    LaunchedEffect(linkIds) {
        busy = false
        removing = null
    }
    fun back() {
        focus.clearFocus()
        selection = null
        removing = null
    }
    fun select(choices: List<Source>) {
        focus.clearFocus()
        selection = choices
    }
    fun merge(candidate: Manga) {
        if (busy) return
        busy = true
        back()
        filter = ""
        attach(candidate) {
            busy = false
            removing = null
        }
    }
    LaunchedEffect(busy) { if (busy) overview.scrollToItem(0) }
    DetentSheet(
        visible = true,
        title = when (targets.size) {
            0 -> stringResource(MR.strings.tsuzuki_merge_chapters)
            1 -> targets.first().name
            else -> stringResource(MR.strings.tsuzuki_all_sources)
        },
        onDismissRequest = dismiss,
        scrollContent = false,
        kind = SheetKind.Free,
    ) {
        BackHandler(enabled = targets.isNotEmpty() || removing != null) { back() }
        if (targets.isNotEmpty()) {
            EditionSearch(manga.title, targets, coverage, ::back, ::merge)
            return@DetentSheet
        }
        val colors = TsuzukiTheme.colors
        val gutter = groupedListGutter()
        val filtered = remember(available, filter) {
            available.orEmpty().filter { it.visualName.contains(filter.trim(), ignoreCase = true) }
        }
        LazyColumn(
            state = overview,
            modifier = Modifier.fillMaxSize(),
            flingBehavior = tsuzukiFlingBehavior(),
            contentPadding = PaddingValues(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            item("summary") { CoverageHeader(manga, coverage, busy) }
            item("linked") {
                InsetGroupedList {
                    linked.forEachIndexed { index, edition ->
                        val ref = edition.reference
                        val main = index == 0
                        val pending = ref != null && ref == removing
                        val exclusive = coverage?.exclusive(edition.titleId).orEmpty()
                        val numbers = coverage?.numbers(edition.titleId).orEmpty()
                        val subtitle = listOfNotNull(
                            edition.otherTitle,
                            when {
                                ref?.getChapterUpdates == false -> stringResource(MR.strings.tsuzuki_merge_paused)
                                numbers.isEmpty() -> null
                                main -> stringResource(MR.strings.tsuzuki_merge_range, remember(numbers) { numbers.releaseList() })
                                exclusive.isNotEmpty() -> stringResource(MR.strings.tsuzuki_merge_only_here, remember(exclusive) { exclusive.releaseList() })
                                else -> stringResource(MR.strings.tsuzuki_merge_also_available)
                            },
                        ).joinToString(" · ").ifBlank { null }
                        GroupedRow(
                            title = edition.source.name,
                            subtitle = subtitle,
                            leading = { SourceIcon(edition.source, Modifier.size(28.dp)) },
                            trailing = {
                                if (main || ref == null) {
                                    TsuzukiText(stringResource(MR.strings.tsuzuki_merge_main), style = TsuzukiTheme.typography.footnote, color = colors.secondary)
                                } else if (pending) {
                                    TextAction(stringResource(MR.strings.action_undo), enabled = !busy) { removing = null }
                                } else {
                                    TextAction(
                                        stringResource(MR.strings.action_remove), color = colors.destructive,
                                        description = stringResource(MR.strings.tsuzuki_remove_source, edition.source.name),
                                        enabled = !busy,
                                    ) { removing = ref }
                                }
                            },
                        )
                        if (pending) {
                            Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                TsuzukiText(
                                    stringResource(MR.strings.tsuzuki_remove_merge_confirm, edition.source.name),
                                    style = TsuzukiTheme.typography.subhead, color = colors.secondary,
                                )
                                PillButton(
                                    label = if (linked.size == 2) stringResource(MR.strings.tsuzuki_merge_return, linked.first().source.name) else stringResource(MR.strings.action_remove),
                                    destructive = true, large = true, enabled = !busy, modifier = Modifier.fillMaxWidth(),
                                    onClick = {
                                        busy = true
                                        detach(ref) {
                                            busy = false
                                            removing = null
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
            }
            if (removing != null || busy) return@LazyColumn
            if (library.isNotEmpty()) {
                item("library") {
                    InsetGroupedList(title = stringResource(MR.strings.tsuzuki_merge_from_library)) {
                        library.forEachIndexed { index, candidate ->
                            val source = available?.firstOrNull { it.id == candidate.source } ?: return@forEachIndexed
                            key(candidate.id) { EditionRow(candidate, source, coverage, index < library.lastIndex, ::merge) }
                        }
                    }
                }
            }
            if (available != null && available.isNotEmpty()) {
                item("sources") {
                    val context = LocalContext.current
                    InsetGroupedList(title = stringResource(MR.strings.tsuzuki_add_merge_source)) {
                        if (available.size > 6) {
                            SearchField(
                                value = filter, onValueChange = { filter = it },
                                onSearch = { focus.clearFocus() }, placeholder = stringResource(MR.strings.tsuzuki_merge_filter),
                                modifier = Modifier.fillMaxWidth().padding(10.dp),
                            )
                        }
                        if (available.size > 1 && filter.isBlank()) {
                            GroupedRow(
                                title = stringResource(MR.strings.tsuzuki_search_all_sources),
                                leading = { Icon(TsuzukiIcons.Search, null, Modifier.size(26.dp), tint = colors.accent) },
                                chevron = true, onClick = { select(available) },
                            )
                        }
                        if (filtered.isEmpty()) {
                            GroupedRow(title = stringResource(MR.strings.tsuzuki_no_matches))
                        }
                        filtered.forEach { source ->
                            GroupedRow(
                                title = source.name, value = LocaleHelper.getSourceDisplayName(source.lang, context),
                                leading = { SourceIcon(source, Modifier.size(28.dp)) },
                                chevron = true, onClick = { select(listOf(source)) },
                            )
                        }
                    }
                }
            } else if (available != null) {
                item("empty") {
                    TsuzukiText(
                        stringResource(MR.strings.tsuzuki_merge_no_other), Modifier.padding(horizontal = gutter + 16.dp),
                        TsuzukiTheme.typography.subhead, colors.secondary,
                    )
                }
            }
            if (settings != null) {
                item("settings") {
                    InsetGroupedList {
                        GroupedRow(
                            title = stringResource(MR.strings.tsuzuki_advanced_merge_settings),
                            leading = { Icon(TsuzukiIcons.SlidersHorizontal, null, Modifier.size(24.dp), tint = colors.secondary) },
                            chevron = true, onClick = settings,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CoverageHeader(manga: Manga, coverage: MergeCoverage?, busy: Boolean) {
    val colors = TsuzukiTheme.colors
    val type = TsuzukiTheme.typography
    Row(
        Modifier.fillMaxWidth().padding(horizontal = groupedListGutter() + 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        EditionCover(manga, large = true)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            TsuzukiText(manga.title, style = type.title2, color = colors.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val numbers = coverage?.available.orEmpty()
            if (busy || coverage == null) {
                TsuzukiText(stringResource(if (busy) MR.strings.tsuzuki_merging else MR.strings.tsuzuki_loading_chapters), style = type.subhead, color = colors.secondary)
            } else if (numbers.isNotEmpty()) {
                val span = stringResource(MR.strings.tsuzuki_merge_range, remember(numbers) { numbers.chapterSpan() })
                val count = pluralStringResource(MR.plurals.manga_num_chapters, numbers.size, numbers.size)
                TsuzukiText("$span  ·  $count", style = type.subhead, color = colors.secondary)
            }
            if (coverage != null && coverage.missing.isNotEmpty()) {
                TsuzukiText(stringResource(MR.strings.tsuzuki_merge_gaps, coverage.missing.releaseList()), style = type.footnote, color = colors.warning)
            }
        }
    }
}

@Composable
internal fun EditionCover(manga: Manga, large: Boolean = false) {
    val width = if (large) 68.dp else 46.dp
    Box(Modifier.size(width, width * 1.45f).clip(coverShape()).background(TsuzukiTheme.colors.elevated)) {
        ShellCover(manga.asMangaCover(), manga.title, Modifier.fillMaxSize(), fixedRatio = 1f / 1.45f, hero = false)
    }
}

@Composable
internal fun TextAction(
    label: String,
    color: Color = TsuzukiTheme.colors.accent,
    description: String = label,
    enabled: Boolean = true,
    action: () -> Unit,
) {
    Box(
        Modifier.clip(CircleShape).clickable(enabled, onClickLabel = description, role = Role.Button, onClick = action)
            .heightIn(min = 48.dp).padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        TsuzukiText(label, style = TsuzukiTheme.typography.subhead, color = color)
    }
}
