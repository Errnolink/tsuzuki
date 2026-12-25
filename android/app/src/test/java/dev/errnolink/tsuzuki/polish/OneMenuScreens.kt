package dev.errnolink.tsuzuki.polish

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import cafe.adriel.voyager.core.screen.Screen
import dev.errnolink.tsuzuki.designsystem.LocalGlassContext
import dev.errnolink.tsuzuki.designsystem.TsuzukiText
import dev.errnolink.tsuzuki.designsystem.glassSource
import dev.errnolink.tsuzuki.designsystem.rememberGlassContext
import dev.errnolink.tsuzuki.ui.details.ChapterDownloadIndicator
import eu.kanade.presentation.browse.components.BrowseSourceSimpleToolbar
import eu.kanade.presentation.manga.components.MangaCover
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.ui.browse.source.browse.SourceFilterDialog
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.runBlocking
import mihon.feature.migration.list.MigrationListScreenContent
import mihon.feature.migration.list.models.MigratingManga
import tachiyomi.domain.library.model.LibraryDisplayMode
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** The app's own parts, each with a list that notes what its menu asks for. */
internal val asked = mutableListOf<String>()

private fun title(id: Long): Manga = runBlocking { Injekt.get<GetManga>().await(id)!! }

/** One chapter row's button for each state a download can have. */
internal object DownloadsPage : Screen {
    private fun readResolve(): Any = DownloadsPage
    val states = Download.State.entries

    @Composable
    override fun Content() = Column(Modifier.fillMaxSize().padding(top = 100.dp, start = 16.dp, end = 16.dp)) {
        states.forEachIndexed { index, state ->
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                TsuzukiText("Chapter ${index + 1}")
                ChapterDownloadIndicator(true, { state }, { 40 }, { asked += "$state $it" }, quiet = true)
            }
        }
    }
}

internal object MatchesPage : Screen {
    private fun readResolve(): Any = MatchesPage
    private val items by lazy {
        fun item(id: Long, match: Long?) = MigratingManga(title(id), 48, 48.0, "Sample source", EmptyCoroutineContext).apply {
            searchResult.value = match?.let { MigratingManga.SearchResult.Success(title(it), 47, 47.0, "Other source") } ?: MigratingManga.SearchResult.NotFound
        }
        persistentListOf(item(1, 2), item(3, null), item(4, 5))
    }

    @Composable
    override fun Content() = MigrationListScreenContent(
        items = items, migrationComplete = true, finishedCount = 3, onItemClick = {},
        onSearchManually = { asked += "search ${it.manga.id}" }, onSkip = { asked += "skip $it" },
        onMigrate = { asked += "migrate $it" }, onCopy = { asked += "copy $it" },
        openMigrationDialog = {}, onCancel = {}, openOptionsDialog = {}, navigateUp = {},
    )
}

internal object RelatedPage : Screen {
    private fun readResolve(): Any = RelatedPage
    var mode by mutableStateOf<LibraryDisplayMode>(LibraryDisplayMode.CompactGrid)

    @Composable
    override fun Content() {
        val glass = rememberGlassContext()
        CompositionLocalProvider(LocalGlassContext provides glass) { Page(Modifier.glassSource(glass)) }
    }

    @Composable
    private fun Page(content: Modifier) = Scaffold(topBar = {
        BrowseSourceSimpleToolbar(
            navigateUp = {}, title = "Paper Lanterns for Winter", displayMode = mode,
            onDisplayModeChange = { asked += "$it"; mode = it },
            scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior(), toggleSelectionMode = { asked += "select" }, isRunning = false,
        )
    }) { room ->
        Column(content.padding(room).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            listOf(2L..4L, 5L..7L).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    row.forEach { MangaCover.Book(data = title(it), modifier = Modifier.weight(1f)) }
                }
            }
        }
    }
}

internal class Tags(state: List<String> = emptyList()) : Filter.AutoComplete(
    "Tags", "female:glasses, comedy", listOf("comedy", "comet hunters", "comrades", "drama", "romantic comedy", "comics about comics", "common ground"),
    skipAutoFillTags = listOf("romantic comedy"), validPrefixes = listOf("-"), state = state,
)

internal class TagsPage(private val before: Int = 0) : Screen {
    val tags = Tags()
    private var changes by mutableStateOf(0)

    @Composable
    override fun Content() = SourceFilterDialog(
        onDismissRequest = { asked += "sheet closed" },
        // A new list after every change, as the app's own pages give it.
        filters = FilterList(List(before + changes * 0) { object : Filter.CheckBox("Option ${it + 1}") {} } + tags + List(4) { object : Filter.CheckBox("Later ${it + 1}") {} }),
        onReset = {}, onFilter = {}, onUpdate = { changes++ }, startExpanded = true, savedSearches = emptyList<tachiyomi.domain.source.model.EXHSavedSearch>().toImmutableList(),
        onSave = {}, onSavedSearch = {}, onSavedSearchPress = {}, onSavedSearchPressDesc = "", openMangaDexRandom = null, openMangaDexFollows = null,
    )
}

internal fun Window.tagField() = nodes().first { it.config.getOrNull(SemanticsActions.SetText) != null }

internal fun Window.typeTag(text: String) {
    tagField().config[SemanticsActions.RequestFocus].action!!.invoke()
    tagField().config[SemanticsActions.SetText].action!!.invoke(AnnotatedString(text))
    settle(25)
}
