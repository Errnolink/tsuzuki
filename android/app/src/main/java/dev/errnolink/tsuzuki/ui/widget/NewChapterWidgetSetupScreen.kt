package dev.errnolink.tsuzuki.ui.widget

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.designsystem.IconButton
import dev.errnolink.tsuzuki.designsystem.InsetGroupedList
import dev.errnolink.tsuzuki.designsystem.PillButton
import dev.errnolink.tsuzuki.designsystem.RadioRow
import dev.errnolink.tsuzuki.designsystem.SearchField
import dev.errnolink.tsuzuki.designsystem.SelectionMark
import dev.errnolink.tsuzuki.designsystem.TsuzukiCorners
import dev.errnolink.tsuzuki.designsystem.TsuzukiIcon
import dev.errnolink.tsuzuki.designsystem.TsuzukiIcons
import dev.errnolink.tsuzuki.designsystem.TsuzukiSpacing
import dev.errnolink.tsuzuki.designsystem.TsuzukiText
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.ui.details.EditionCover
import dev.errnolink.tsuzuki.widget.NewChapterWidgetConfig
import dev.errnolink.tsuzuki.widget.WidgetBackground
import dev.errnolink.tsuzuki.widget.showInLibrary
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MergeOriginRepository
import tachiyomi.domain.merge.MergeUseSwitch
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.widget.R
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** The library as this screen offers it: [shown] by name, and every id in it, hidden categories included. */
private class Library(val shown: List<Manga>, val ids: Set<Long>)

private suspend fun loadLibrary(pinned: Set<Long>): Library {
    val library = Injekt.get<GetLibraryManga>().await()
    val categories = Injekt.get<GetCategories>().await().associateBy { it.id }
    val showHidden = Injekt.get<LibraryPreferences>().showHiddenCategories().get()
    val shown = library.filter { item -> item.categories.mapNotNull(categories::get).showInLibrary(showHidden) }
        .map { it.manga }
        // What is pinned already stands first, so it can be found and taken off.
        .sortedWith(compareBy<Manga> { it.id !in pinned }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.title })
    return Library(shown, library.mapTo(mutableSetOf()) { it.id })
}

/** Two steps: the titles, then the background. */
@Composable
internal fun NewChapterWidgetSetupScreen(
    before: NewChapterWidgetConfig?,
    onCancel: () -> Unit,
    onSave: (titles: List<Long>, background: WidgetBackground) -> Unit,
) {
    val pinned = remember(before) { before?.titles.orEmpty().map { it.mangaId } }
    var picked by rememberSaveable { mutableStateOf(pinned) }
    val library by produceState<Library?>(null, before) {
        val resolvedPinned = if (MergeUseSwitch.enabled) {
            val originRepo = runCatching { Injekt.get<MergeOriginRepository>() }.getOrNull()
            if (originRepo != null) pinned.map { originRepo.currentMangaId(it) }.distinct() else pinned
        } else {
            pinned
        }
        if (resolvedPinned != picked && picked == pinned) {
            picked = resolvedPinned
        }
        value = loadLibrary(resolvedPinned.toSet())
    }
    var background by rememberSaveable { mutableStateOf(before?.background ?: WidgetBackground.Half) }
    var query by rememberSaveable { mutableStateOf("") }
    var choosingBackground by rememberSaveable { mutableStateOf(false) }
    // A pinned title that has left the library cannot be shown here, so it is not kept either.
    val kept = picked.filter { id -> library?.ids?.contains(id) != false }

    BackHandler(choosingBackground) { choosingBackground = false }
    Box(Modifier.fillMaxSize().background(TsuzukiTheme.colors.background).safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 640.dp).fillMaxSize()) {
            if (choosingBackground) {
                Heading(stringResource(MR.strings.tsuzuki_widget_background)) { choosingBackground = false }
                BackgroundStep(background, Modifier.weight(1f)) { background = it }
                Footer(stringResource(MR.strings.tsuzuki_widget_stays_hidden), stringResource(MR.strings.action_save)) { onSave(kept, background) }
            } else {
                Heading(stringResource(MR.strings.tsuzuki_widget_pick_titles), onCancel)
                TitlesStep(library, kept, query, { query = it }) { id -> picked = if (id in kept) kept - id else kept + id }
                Footer(
                    if (kept.isEmpty()) stringResource(MR.strings.tsuzuki_widget_pick_none) else pluralStringResource(MR.plurals.tsuzuki_widget_titles_picked, kept.size, kept.size),
                    stringResource(MR.strings.tsuzuki_widget_next),
                    enabled = library != null && kept.isNotEmpty(),
                ) { choosingBackground = true }
            }
        }
    }
}

@Composable
private fun Heading(title: String, onBack: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = TsuzukiSpacing.gutter, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        IconButton(stringResource(MR.strings.tsuzuki_back), onBack) { TsuzukiIcon(TsuzukiIcons.Back, null, Modifier.size(22.dp)) }
        TsuzukiText(title, Modifier.weight(1f).semantics { heading() }, TsuzukiTheme.typography.title2)
    }
}

@Composable
private fun Footer(note: String, action: String, enabled: Boolean = true, onAction: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = TsuzukiSpacing.gutter, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        TsuzukiText(note, Modifier.weight(1f), TsuzukiTheme.typography.footnote, TsuzukiTheme.colors.secondary)
        PillButton(action, onAction, enabled = enabled, large = true)
    }
}

@Composable
private fun ColumnScope.TitlesStep(library: Library?, picked: List<Long>, query: String, onQuery: (String) -> Unit, onToggle: (Long) -> Unit) {
    SearchField(
        value = query,
        onValueChange = onQuery,
        onSearch = {},
        modifier = Modifier.fillMaxWidth().padding(horizontal = TsuzukiSpacing.gutter),
        placeholder = stringResource(MR.strings.action_search_hint),
    )
    val found = remember(library, query) { library?.shown.orEmpty().filter { it.title.contains(query.trim(), ignoreCase = true) } }
    if (found.isEmpty()) {
        val message = when {
            library == null -> MR.strings.loading
            library.shown.isEmpty() -> MR.strings.information_empty_library
            else -> MR.strings.no_results_found
        }
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            TsuzukiText(stringResource(message), color = TsuzukiTheme.colors.secondary)
        }
        return
    }
    LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(vertical = 8.dp)) {
        items(found, key = { it.id }) { manga ->
            val selected = manga.id in picked
            Row(
                Modifier.fillMaxWidth()
                    .toggleable(selected, role = Role.Checkbox) { onToggle(manga.id) }
                    .padding(horizontal = TsuzukiSpacing.gutter, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                // The row says the title already.
                Box(Modifier.clearAndSetSemantics {}) { EditionCover(manga) }
                TsuzukiText(manga.title, Modifier.weight(1f), TsuzukiTheme.typography.subhead, maxLines = 3)
                SelectionMark(selected)
            }
        }
    }
}

@Composable
private fun BackgroundStep(background: WidgetBackground, modifier: Modifier, onPick: (WidgetBackground) -> Unit) {
    BoxWithConstraints(modifier) {
        if (maxHeight < 360.dp && maxWidth >= 480.dp) {
            // A phone on its side has no height for both, and the choices must be in view.
            Row(Modifier.verticalScroll(rememberScrollState()).padding(vertical = 8.dp)) {
                Preview(background, Modifier.weight(1f))
                BackgroundChoices(background, Modifier.weight(1f), onPick)
            }
        } else {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(TsuzukiSpacing.section)) {
                Preview(background, Modifier.fillMaxWidth())
                BackgroundChoices(background, Modifier, onPick)
            }
        }
    }
}

@Composable
private fun BackgroundChoices(background: WidgetBackground, modifier: Modifier, onPick: (WidgetBackground) -> Unit) {
    InsetGroupedList(modifier.selectableGroup()) {
        WidgetBackground.entries.forEach { option ->
            RadioRow(
                stringResource(
                    when (option) {
                        WidgetBackground.Opaque -> MR.strings.tsuzuki_widget_opaque
                        WidgetBackground.Half -> MR.strings.tsuzuki_widget_half
                        WidgetBackground.Transparent -> MR.strings.tsuzuki_widget_transparent
                    },
                ),
                background == option,
                { onPick(option) },
                Modifier.heightIn(min = TsuzukiSpacing.touchTarget),
            )
        }
    }
}

/** Books on a shelf in the widget's own colours, over a wallpaper that goes from light to dark. */
@Composable
private fun Preview(background: WidgetBackground, modifier: Modifier) {
    val panel = when (background) {
        WidgetBackground.Opaque -> colorResource(R.color.appwidget_secondary_container)
        WidgetBackground.Half -> colorResource(R.color.new_chapter_widget_half)
        WidgetBackground.Transparent -> Color.Transparent
    }
    val words = if (background == WidgetBackground.Opaque) colorResource(R.color.appwidget_on_secondary_container) else Color.White
    val board = if (background == WidgetBackground.Opaque) colorResource(R.color.new_chapter_widget_board) else Color.White.copy(alpha = 0.65f)
    val shadow = if (background == WidgetBackground.Transparent) Shadow(Color.Black.copy(alpha = 0.9f), blurRadius = 8f) else null
    // As in the widget: words that do not fit drop their count.
    val roomForCount = LocalDensity.current.fontScale < 1.2f
    val style = TsuzukiTheme.typography.footnote.copy(shadow = shadow)
    Box(
        modifier.padding(horizontal = TsuzukiSpacing.gutter).clip(RoundedCornerShape(TsuzukiCorners.group))
            .background(Brush.linearGradient(listOf(Color(0xFFF3E7D3), Color(0xFF8FB3C9), Color(0xFF1D2B45))))
            .padding(vertical = 20.dp)
            .clearAndSetSemantics {},
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.clip(RoundedCornerShape(20.dp)).background(panel).padding(14.dp).width(IntrinsicSize.Min),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(Modifier.padding(horizontal = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PreviewBooks.forEach { (color, _, _) -> Box(Modifier.size(60.dp, 90.dp).shadow(4.dp, RoundedCornerShape(4.dp)).background(color)) }
            }
            Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(2.dp)).background(board))
            Row(Modifier.padding(top = 4.dp)) {
                PreviewBooks.forEach { (_, chapter, more) ->
                    TsuzukiText(
                        listOfNotNull(stringResource(MR.strings.tsuzuki_ch_short, chapter), more.takeIf { roomForCount }).joinToString(" "),
                        Modifier.width(72.dp),
                        style.copy(textAlign = TextAlign.Center),
                        words,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

private val PreviewBooks = listOf(
    Triple(Color(0xFFC96F53), "46", "+2"),
    Triple(Color(0xFF2F5D62), "112", null),
    Triple(Color(0xFFE0A93B), "9", "+1"),
)
