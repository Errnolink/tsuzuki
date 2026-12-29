package dev.errnolink.tsuzuki.ui.linkcard

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.snap
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.designsystem.ActionGroup
import dev.errnolink.tsuzuki.designsystem.Bookmark
import dev.errnolink.tsuzuki.designsystem.BookmarkFilled
import dev.errnolink.tsuzuki.designsystem.GroupAction
import dev.errnolink.tsuzuki.designsystem.GrowingSheet
import dev.errnolink.tsuzuki.designsystem.GrowingSheetState
import dev.errnolink.tsuzuki.designsystem.JoinedFold
import dev.errnolink.tsuzuki.designsystem.KasaneSprings
import dev.errnolink.tsuzuki.designsystem.LocalCoverShape
import dev.errnolink.tsuzuki.designsystem.LocalWindowWidthClass
import dev.errnolink.tsuzuki.designsystem.MenuSymbols
import dev.errnolink.tsuzuki.designsystem.PullDownMenu
import dev.errnolink.tsuzuki.designsystem.SheetCard
import dev.errnolink.tsuzuki.designsystem.SkeletonCover
import dev.errnolink.tsuzuki.designsystem.SkeletonText
import dev.errnolink.tsuzuki.designsystem.SkeletonTitle
import dev.errnolink.tsuzuki.designsystem.TriangleAlert
import dev.errnolink.tsuzuki.designsystem.TsuzukiIcons
import dev.errnolink.tsuzuki.designsystem.TsuzukiLayout
import dev.errnolink.tsuzuki.designsystem.TsuzukiText
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.designsystem.WindowWidthClass
import dev.errnolink.tsuzuki.designsystem.menuMorphSource
import dev.errnolink.tsuzuki.designsystem.rememberMenuMorphSource
import dev.errnolink.tsuzuki.ui.category.ChangeCategoryDialog
import dev.errnolink.tsuzuki.ui.details.ChapterLabel
import dev.errnolink.tsuzuki.ui.details.FoldAction
import dev.errnolink.tsuzuki.ui.details.FoldActionSegment
import dev.errnolink.tsuzuki.ui.details.FoldPlace
import dev.errnolink.tsuzuki.ui.details.FoldingContinue
import dev.errnolink.tsuzuki.ui.details.LibraryMenuRows
import dev.errnolink.tsuzuki.ui.details.NewCategorySheet
import dev.errnolink.tsuzuki.ui.details.SynopsisPreview
import dev.errnolink.tsuzuki.ui.details.besideCoverWidth
import dev.errnolink.tsuzuki.ui.details.descriptionAnnotated
import dev.errnolink.tsuzuki.ui.details.descriptionInlineContent
import dev.errnolink.tsuzuki.ui.details.fittingTitle
import dev.errnolink.tsuzuki.ui.details.mangaStatusRes
import dev.errnolink.tsuzuki.ui.details.parseDescriptionBlocks
import dev.errnolink.tsuzuki.ui.details.rememberTitleCategories
import dev.errnolink.tsuzuki.ui.details.titleCaseAllCapsWords
import dev.errnolink.tsuzuki.ui.details.titleMenuWidth
import dev.errnolink.tsuzuki.ui.motion.HeroFlight
import dev.errnolink.tsuzuki.ui.motion.MangaHero
import dev.errnolink.tsuzuki.ui.motion.drawCoverBitmap
import dev.errnolink.tsuzuki.ui.motion.zoomCoverRect
import dev.errnolink.tsuzuki.ui.shell.ShellCover
import dev.errnolink.tsuzuki.ui.shell.words
import eu.kanade.presentation.manga.DuplicateMangaDialog
import eu.kanade.tachiyomi.ui.manga.MangaScreenModel
import eu.kanade.tachiyomi.util.system.openInBrowser
import java.util.Locale
import kotlinx.coroutines.delay
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.asMangaCover
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource

/** What the card asks of its activity. */
internal class LinkCardActions(
    val closed: () -> Unit,
    /** The title page in the app. [grown] is true when the card already looks like it. */
    val openPage: (mangaId: Long, grown: Boolean) -> Unit,
    val read: (Chapter) -> Unit,
    val openInBrowser: () -> Unit,
)

@Composable
internal fun LinkCard(model: LinkCardModel, state: LinkCardState, sheet: GrowingSheetState, actions: LinkCardActions) {
    val page = state.page
    val mangaId = page?.manga?.id
    val reduced = TsuzukiTheme.motion.reduced
    // The cover on its way: the picture, and where it lay in the card.
    var image by remember(mangaId, page?.manga?.thumbnailUrl, page?.manga?.coverLastModified) { mutableStateOf<ImageBitmap?>(null) }
    val coverAt = remember { arrayOf(Rect.Zero) }
    val growing by remember { derivedStateOf { sheet.at > SheetCard } }
    val flies = growing && !reduced && image != null && mangaId != null
    val flight = remember(mangaId) { mangaId?.let { id -> HeroFlight(id, progress = { sheet.at.coerceIn(0f, 1f) }, closing = { false }) } }
    // Once the app's page takes over, a flight left standing would hide the cover on that page too.
    var handedOver by remember(mangaId) { mutableStateOf(false) }
    SideEffect { if (flies && !handedOver) MangaHero.flight = flight else if (MangaHero.flight === flight) MangaHero.flight = null }
    androidx.compose.runtime.DisposableEffect(flight) { onDispose { if (MangaHero.flight === flight) MangaHero.flight = null } }

    // The page is laid out once the card stands still, so that the first pull finds it ready.
    var pageReady by remember(mangaId) { mutableStateOf(false) }
    LaunchedEffect(mangaId, state.described, state.chaptersKnown) {
        if (mangaId == null || !state.described) return@LaunchedEffect
        delay(if (state.chaptersKnown) 500 else 1_500)
        pageReady = true
    }
    GrowingSheet(
        state = sheet,
        title = page?.manga?.title?.takeIf { it.isNotBlank() } ?: stringResource(MR.strings.tsuzuki_loading),
        growable = page != null && state.described,
        growLabel = stringResource(MR.strings.tsuzuki_link_open_page),
        onClosed = actions.closed,
        onGrown = {
            if (mangaId != null) {
                handedOver = true
                if (MangaHero.flight === flight) MangaHero.flight = null
                TitleArrival.carry(mangaId, image)
                actions.openPage(mangaId, true)
            }
        },
        page = {
            if (page != null && (pageReady || growing)) {
                CompositionLocalProvider(
                    LocalPreviewedTitle provides PreviewedTitle(page, state.next),
                    LocalLinkCover provides image,
                ) {
                    Box(Modifier.fillMaxSize().onlyToSee()) { TitlePreview() }
                }
            }
        },
        over = {
            val corner = with(LocalDensity.current) { LocalCoverShape.current.radius.toPx() }
            if (flies) {
                Spacer(
                    Modifier.fillMaxSize().drawBehind {
                        val picture = image ?: return@drawBehind
                        val target = mangaId?.let(MangaHero::target)?.takeIf { !it.isEmpty } ?: coverAt[0]
                        drawCoverBitmap(picture, zoomCoverRect(coverAt[0], target, sheet.at), corner, 1f)
                    },
                )
            }
        },
    ) {
        CardContent(
            state = state,
            onGrow = sheet::grow,
            onImage = { image = it },
            coverModifier = Modifier
                .onGloballyPositioned { if (sheet.at <= SheetCard) coverAt[0] = it.boundsInRoot() }
                .graphicsLayer { alpha = if (flies) 0f else 1f },
            onAgain = model::again,
            onAdd = model::addToLibrary,
            onRemove = model::removeFromLibrary,
            actions = actions,
        )
    }
    Questions(model, state, actions)
}

private fun GrowingSheetState.grow() = grow(0f)
private fun LinkCardModel.addToLibrary() = addToLibrary(true)

/** Nothing in it can be touched or is read out. */
private fun Modifier.onlyToSee(): Modifier = clearAndSetSemantics {}.pointerInput(Unit) {
    awaitPointerEventScope { while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() } }
}

private val Gutter = 20.dp

@Composable
private fun CardContent(
    state: LinkCardState,
    onGrow: () -> Unit,
    onImage: (ImageBitmap) -> Unit,
    coverModifier: Modifier,
    onAgain: () -> Unit,
    onAdd: () -> Unit,
    onRemove: () -> Unit,
    actions: LinkCardActions,
) {
    val page = state.page
    val compact = LocalWindowWidthClass.current == WindowWidthClass.Compact
    val reduced = TsuzukiTheme.motion.reduced
    Column(Modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth().height(24.dp), contentAlignment = Alignment.Center) {
            Spacer(Modifier.size(36.dp, 5.dp).background(TsuzukiTheme.colors.separator, CircleShape))
        }
        val scroll = rememberScrollState()
        Box(Modifier.weight(1f, fill = false).fadedEnd(scroll).verticalScroll(scroll)) {
            Column(
                Modifier.fillMaxWidth()
                    .animateContentSize(if (reduced) snap() else KasaneSprings.spatialSoft(false))
                    .padding(horizontal = Gutter),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                when {
                    page != null && state.described -> TitleFacts(state, page, onGrow, onImage, coverModifier)
                    state.trouble != null -> Trouble(state.trouble, alone = true)
                    else -> Placeholders()
                }
            }
        }
        val foot = Modifier
            .padding(start = Gutter, end = Gutter, top = 16.dp, bottom = if (compact) 12.dp else 16.dp)
            .then(if (compact) Modifier.navigationBarsPadding() else Modifier)
        if (state.trouble != null && state.next == null) {
            ActionGroup(
                listOf(
                    GroupAction("again", stringResource(MR.strings.tsuzuki_link_try_again), MenuSymbols.Refresh, onAgain, prominent = true),
                    GroupAction("browser", stringResource(MR.strings.action_open_in_browser), MenuSymbols.Globe, actions.openInBrowser),
                ),
                foot.fillMaxWidth(),
                stacked = compact && LocalDensity.current.fontScale >= 1.4f,
            )
        } else {
            ReadRow(state, onAdd, onRemove, actions.read, foot)
        }
    }
}

/** Words that go on below leave softly instead of being cut. */
private fun Modifier.fadedEnd(scroll: ScrollState): Modifier = graphicsLayer {
    compositingStrategy = if (scroll.canScrollForward) CompositingStrategy.Offscreen else CompositingStrategy.Auto
}.drawWithContent {
    drawContent()
    val left = scroll.maxValue - scroll.value
    if (left > 0 && scroll.maxValue != Int.MAX_VALUE) {
        val height = minOf(24.dp.toPx(), left.toFloat())
        drawRect(
            Brush.verticalGradient(listOf(Color.Black, Color.Transparent), size.height - height, size.height),
            topLeft = Offset(0f, size.height - height),
            size = Size(size.width, height),
            blendMode = BlendMode.DstIn,
        )
    }
}

@Composable
private fun ColumnScope.TitleFacts(
    state: LinkCardState,
    page: MangaScreenModel.State.Success,
    onGrow: () -> Unit,
    onImage: (ImageBitmap) -> Unit,
    coverModifier: Modifier,
) {
    val manga = page.manga
    val colors = TsuzukiTheme.colors
    val type = TsuzukiTheme.typography
    val openLabel = stringResource(MR.strings.tsuzuki_link_open_page)
    BesideCover(
        cover = {
            ShellCover(
                manga.asMangaCover(),
                manga.title,
                coverModifier.clickable(interactionSource = null, indication = null, onClickLabel = openLabel, onClick = onGrow),
                hero = false,
                onImage = onImage,
            )
        },
    ) { width ->
        TsuzukiText(
            manga.title,
            Modifier.clickable(interactionSource = null, indication = null, onClickLabel = openLabel, onClick = onGrow).semantics { heading() },
            style = fittingTitle(manga.title, width),
            maxLines = 6,
            overflow = TextOverflow.Ellipsis,
        )
        val makers = listOfNotNull(manga.author, manga.artist).filter { it.isNotBlank() }.distinct()
        if (makers.isNotEmpty()) {
            TsuzukiText(makers.joinToString { titleCaseAllCapsWords(it) }, style = type.subhead, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            mangaStatusRes(manga)?.let { Fact(stringResource(it)) }
            Fact(page.source.name)
            if (state.chaptersKnown) {
                val count = page.chapters.size
                val read = page.chapters.count { it.chapter.read }
                if (read > 0) {
                    // The numbers are written as those of the chapter count, whatever language the words are in.
                    Fact(stringResource(MR.strings.tsuzuki_read_of_total).format(Locale.ROOT, read, count))
                } else if (count > 0 || state.trouble == null) {
                    Fact(pluralStringResource(MR.plurals.manga_num_chapters, count, count))
                }
            } else if (state.trouble == null) {
                SkeletonText(Modifier.padding(vertical = 4.dp).width(88.dp), height = 12.dp)
            }
        }
    }
    state.trouble?.let { Trouble(it, alone = false) }
    val description = manga.description
    if (!description.isNullOrBlank()) {
        var whole by rememberSaveable(manga.id) { mutableStateOf(false) }
        if (whole) {
            val context = LocalContext.current
            val accent = colors.accent
            BasicText(
                remember(description, accent) { descriptionAnnotated(parseDescriptionBlocks(description), accent) { context.openInBrowser(it) } },
                Modifier.fillMaxWidth().clickable(interactionSource = null, indication = null, onClickLabel = stringResource(MR.strings.manga_info_collapse)) { whole = false },
                style = type.callout.copy(color = colors.secondary, textDirection = TextDirection.Content),
                inlineContent = remember(accent) { descriptionInlineContent(accent) },
            )
        } else {
            SynopsisPreview(manga, onOpenAbout = { whole = true }, hasTags = false, lines = 3)
        }
    }
}

/** The cover at the start and the words beside it, or under it where they have no room. */
@Composable
private fun BesideCover(cover: @Composable () -> Unit, words: @Composable ColumnScope.(width: Dp) -> Unit) {
    BoxWithConstraints {
        val scale = LocalDensity.current.fontScale
        val low = LocalConfiguration.current.screenHeightDp < 480
        val coverWidth = minOf(besideCoverWidth(maxWidth, scale), if (low) 120.dp else 148.dp)
        val wordsWidth = maxWidth - coverWidth - TsuzukiLayout.besideGap
        Row(horizontalArrangement = Arrangement.spacedBy(TsuzukiLayout.besideGap), verticalAlignment = if (scale >= 1.4f) Alignment.Top else Alignment.CenterVertically) {
            Box(Modifier.width(coverWidth)) { cover() }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) { words(wordsWidth) }
        }
    }
}

@Composable
private fun Fact(text: String) = TsuzukiText(text, style = TsuzukiTheme.typography.subhead.copy(textDirection = TextDirection.Content), color = TsuzukiTheme.colors.secondary)

@Composable
private fun ColumnScope.Placeholders() {
    val loading = stringResource(MR.strings.tsuzuki_loading)
    Column(Modifier.clearAndSetSemantics { contentDescription = loading }, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        BesideCover(cover = { SkeletonCover(Modifier.fillMaxWidth()) }) {
            SkeletonTitle(widthFraction = 0.9f, height = 20.dp)
            SkeletonTitle(widthFraction = 0.6f, height = 20.dp)
            Spacer(Modifier.height(4.dp))
            SkeletonText(widthFraction = 0.5f)
            Spacer(Modifier.height(2.dp))
            SkeletonText(widthFraction = 0.4f)
            Spacer(Modifier.height(2.dp))
            SkeletonText(widthFraction = 0.45f)
        }
        Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
            SkeletonText(widthFraction = 1f)
            SkeletonText(widthFraction = 1f)
            SkeletonText(widthFraction = 0.7f)
        }
    }
}

@Composable
private fun Trouble(trouble: LinkTrouble, alone: Boolean) {
    val words = when (trouble) {
        is LinkTrouble.NoSource -> stringResource(MR.strings.tsuzuki_link_no_source, trouble.host)
        is LinkTrouble.Unmatched -> stringResource(MR.strings.tsuzuki_link_unmatched, trouble.tracker)
        is LinkTrouble.NotFound -> stringResource(MR.strings.tsuzuki_link_not_found, trouble.source)
        LinkTrouble.NoSuchChapter -> stringResource(MR.strings.chapter_not_found)
        is LinkTrouble.Missed -> trouble.reason.words(trouble.source)
    }
    Row(
        Modifier.fillMaxWidth().padding(vertical = if (alone) 20.dp else 0.dp).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(TsuzukiIcons.TriangleAlert, null, Modifier.size(if (alone) 28.dp else 20.dp), tint = TsuzukiTheme.colors.accent)
        TsuzukiText(words, Modifier.weight(1f), style = if (alone) TsuzukiTheme.typography.headline else TsuzukiTheme.typography.callout)
    }
}

@Composable
private fun ReadRow(state: LinkCardState, onAdd: () -> Unit, onRemove: () -> Unit, onRead: (Chapter) -> Unit, modifier: Modifier) {
    val next = state.next
    val accent = TsuzukiTheme.colors.accent
    val continued = next != null && if (state.wantsChapter) next.lastPageRead > 0 && !next.read else next.lastPageRead > 0 || state.page?.chapters.orEmpty().any { it.chapter.read }
    val chapter = next?.let {
        ChapterLabel.formatShortName(it.chapterNumber, it.isRecognizedNumber, it.name, stringResource(MR.strings.tsuzuki_chapter_n))
    }.orEmpty()
    val named = if (chapter.isEmpty()) null else stringResource(if (continued) MR.strings.tsuzuki_link_continue else MR.strings.tsuzuki_link_read, chapter)
    val word = when {
        next == null -> null
        state.wantsChapter && named != null -> named
        !continued -> stringResource(MR.strings.action_start)
        next.read -> stringResource(MR.strings.tsuzuki_start_over)
        else -> stringResource(MR.strings.tsuzuki_continue)
    }
    val waits = stringResource(MR.strings.tsuzuki_loading)
    FoldingContinue(
        title = word,
        spoken = if (word == null) null else if (word == stringResource(MR.strings.tsuzuki_start_over)) "$word, $chapter" else named ?: word,
        onContinue = { next?.let(onRead) },
        actions = listOf(FoldAction("library") { LibraryButton(state, it, onAdd, onRemove) }),
        enabled = next != null,
        color = { accent },
        unknown = waits,
        fold = JoinedFold("", ""),
        onWhole = {},
        modifier = modifier,
        standIn = stringResource(MR.strings.tsuzuki_continue),
        folds = false,
    )
}

@Composable
private fun LibraryButton(state: LinkCardState, place: FoldPlace, onAdd: () -> Unit, onRemove: () -> Unit) {
    val manga = state.page?.manga?.takeIf { state.described }
    val inLibrary = manga?.favorite == true
    var menu by remember { mutableStateOf(false) }
    var newCategory by remember { mutableStateOf(false) }
    val source = rememberMenuMorphSource()
    Box(Modifier.menuMorphSource(source).then(if (manga == null) Modifier.graphicsLayer { alpha = 0.4f }.semantics { disabled() } else Modifier)) {
        FoldActionSegment(
            place = place,
            icon = if (inLibrary) TsuzukiIcons.BookmarkFilled else TsuzukiIcons.Bookmark,
            label = stringResource(MR.strings.label_library),
            onClick = { if (inLibrary) menu = true else if (manga != null) onAdd() },
            active = inLibrary,
            isToggle = true,
            on = inLibrary,
        )
        if (inLibrary) {
            val categories = rememberTitleCategories(manga.id)
            PullDownMenu(
                expanded = menu,
                onDismissRequest = { menu = false },
                morphSource = source,
                width = titleMenuWidth(),
                paneTitle = stringResource(MR.strings.label_library),
            ) {
                LibraryMenuRows(categories, onNewCategory = { newCategory = true }, onRemoveFromLibrary = { menu = false; onRemove() })
            }
            NewCategorySheet(newCategory, categories, onDismissRequest = { newCategory = false })
        }
    }
}

/** What adding a title asks, in the sheets of the title page. */
@Composable
private fun Questions(model: LinkCardModel, state: LinkCardState, actions: LinkCardActions) {
    when (val ask = state.ask) {
        null -> Unit
        is LinkCardState.Ask.Duplicates -> DuplicateMangaDialog(
            duplicates = ask.found,
            onDismissRequest = model::asked,
            onConfirm = { model.addToLibrary(checkDuplicates = false) },
            onOpenManga = { actions.openPage(it.id, false) },
            // Moving a title over is work for its page, with its own questions.
            onMigrate = { actions.openPage(ask.manga.id, false) },
            targetManga = ask.manga,
        )
        is LinkCardState.Ask.Categories -> ChangeCategoryDialog(
            initialSelection = ask.choice,
            onDismissRequest = model::asked,
            onEditCategories = { state.page?.let { actions.openPage(it.manga.id, false) } },
            onConfirm = { include, _ -> model.addTo(include) },
        )
    }
}
