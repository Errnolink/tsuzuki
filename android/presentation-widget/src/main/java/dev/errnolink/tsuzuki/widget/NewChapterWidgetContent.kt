package dev.errnolink.tsuzuki.widget

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.RemoteViews
import androidx.annotation.DrawableRes
import androidx.annotation.LayoutRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.clickable
import androidx.glance.appwidget.AndroidRemoteViews
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.ContentScale
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.unit.ColorProvider
import tachiyomi.core.common.i18n.pluralStringResource
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.MR
import tachiyomi.presentation.widget.R
import tachiyomi.presentation.widget.components.LockedWidget
import tachiyomi.presentation.widget.util.appWidgetBackgroundRadius
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale
import kotlin.math.sqrt

/**
 * Half lets any wallpaper through, so it is a dark veil under white words in both themes. Transparent has no ground at
 * all: its words have a shadow of their own, and they and the board are white or black by what Android says suits the wallpaper.
 */
@SuppressLint("RestrictedApi")
private enum class Look(val panel: Int?, val words: ColorProvider, @LayoutRes val layout: Int, @DrawableRes val board: Int) {
    Opaque(R.drawable.appwidget_background, ColorProvider(R.color.appwidget_on_secondary_container), R.layout.new_chapter_widget_words_opaque, R.drawable.new_chapter_widget_board_opaque),
    Half(R.drawable.new_chapter_widget_half, ColorProvider(Color.White), R.layout.new_chapter_widget_words_white, R.drawable.new_chapter_widget_board_white),
    White(null, ColorProvider(Color.White), R.layout.new_chapter_widget_words_white, R.drawable.new_chapter_widget_board_white),
    Black(null, ColorProvider(Color(0xFF16161A)), R.layout.new_chapter_widget_words_black, R.drawable.new_chapter_widget_board_black),
}

private fun WidgetBackground.look(lightWallpaper: Boolean) = when (this) {
    WidgetBackground.Opaque -> Look.Opaque
    WidgetBackground.Half -> Look.Half
    WidgetBackground.Transparent -> if (lightWallpaper) Look.Black else Look.White
}

@Composable
internal fun NewChapterWidgetContent(state: NewChapterWidgetState, covers: Map<Long, Bitmap>, lightWallpaper: Boolean) {
    if (state.titles.isEmpty()) {
        Box(GlanceModifier.fillMaxSize()) {}
        return
    }
    val look = state.background.look(lightWallpaper)
    val panel = GlanceModifier.fillMaxSize().appWidgetBackground().appWidgetBackgroundRadius()
        .let { if (look.panel != null) it.background(ImageProvider(look.panel)) else it }
    if (state.locked) {
        LockedWidget(foreground = look.words, modifier = panel)
        return
    }
    val context = LocalContext.current
    // Without a panel there is no edge to keep away from.
    val edge = if (look.panel != null) 10f else 4f
    val width = LocalSize.current.width.value - edge * 2
    val height = LocalSize.current.height.value - edge * 2
    val fontScale = context.resources.configuration.fontScale.coerceAtLeast(1f)
    val density = context.resources.displayMetrics.density
    val letters = Letters(density, fontScale)
    var words = state.titles.map { ShelfWords(it.shortChapter(context), if (it.count > 1) "+${it.count - 1}" else null) }
    fun plan() = planShelves(width, height, state.titles.size, fontScale, words.maxOf(letters::width), letters::counterWidth)
    var plan = plan()
    if (plan.beside && plan.more > 0) {
        // Two counts next to each other would be a riddle, and without the first there may be room for another title.
        words = words.map { it.copy(more = null) }
        plan = plan()
    }
    val alone = state.titles.size == 1

    val beside = if (plan.beside) plan.coverWidth + BesideGap else 0f
    val (size, fitted) = letters.fit(words.take(plan.shown), plan.slot - beside - if (plan.beside) BookGap / 2 else 2f, context.stringResource(MR.strings.tsuzuki_widget_new))
    val draw = Draw(look, plan, size, fontScale, density, coverPixels(context, plan, density))
    Column(panel.padding(edge.dp), verticalAlignment = Alignment.CenterVertically, horizontalAlignment = Alignment.CenterHorizontally) {
        if (alone) {
            Alone(state.titles.single(), fitted.single(), covers, draw, letters, width)
            return@Column
        }
        // The shelves start at the same place, whatever stands on them.
        val widest = plan.shelves.withIndex().maxOf { (index, count) -> plan.shelfWidth(count, if (index == plan.shelves.lastIndex) plan.counterWidth else 0f) }
        var first = 0
        plan.shelves.forEachIndexed { index, count ->
            if (index > 0) Spacer(GlanceModifier.height(BetweenShelves.dp))
            val from = first
            first += count
            Row(GlanceModifier.width(widest.dp)) {
                Shelf(
                    state.titles.subList(from, from + count),
                    fitted.subList(from, from + count),
                    covers,
                    draw,
                    more = if (index == plan.shelves.lastIndex) plan.more else 0,
                    letters,
                )
            }
        }
    }
}

/** What every cover of one drawing shares. [pixels] is how many pixels of a cover's picture one dp gets. */
private class Draw(val look: Look, val plan: ShelfPlan, val letterSize: Float, val fontScale: Float, val density: Float, val pixels: Float)

private fun ShelfPlan.shelfWidth(count: Int, counter: Float) = count * slot + 2 * Overhang - BookGap + counter

/** Android refuses a widget whose pictures together hold more than one and a half screens, over all sizes that it is drawn for. */
private fun coverPixels(context: Context, plan: ShelfPlan, density: Float): Float {
    val screen = context.resources.displayMetrics.let { it.widthPixels.toFloat() * it.heightPixels }
    val all = plan.shown * (plan.coverWidth + ShadowRoom * 2) * (plan.coverHeight + ShadowRoom) * density * density
    return density * sqrt(screen / 3 / all).coerceAtMost(1f)
}

/** One title. Its name stands beside the cover when all of it fits there. */
@Composable
private fun Alone(title: NewChapterTitle, words: ShelfWords, covers: Map<Long, Bitmap>, draw: Draw, letters: Letters, width: Float) {
    val plan = draw.plan
    val shelf = plan.shelfWidth(1, 0f)
    val chapterHeight = wordsHeight(draw.fontScale)
    if (plan.beside) {
        val room = width - plan.coverWidth - BesideGap - Overhang * 2
        val name = letters.fitName(title.title, room, plan.coverHeight - chapterHeight)
        if (name != null) {
            Row(GlanceModifier.fillMaxWidth().opens(title)) {
                Box(contentAlignment = Alignment.BottomStart) {
                    Board(plan.coverWidth + Overhang * 2, 0f, draw)
                    Box(GlanceModifier.padding(start = Overhang.dp - ShadowRoom.dp, bottom = BoardHeight.dp)) { Cover(covers[title.mangaId], draw, plan.coverWidth) }
                }
                Column(GlanceModifier.width((room + Overhang).dp).height((plan.coverHeight + ShadowRoom).dp).padding(start = BesideGap.dp), verticalAlignment = Alignment.CenterVertically) {
                    Words(title.title, null, name.first, draw.look, GlanceModifier.fillMaxWidth().height((plan.coverHeight - chapterHeight + ShadowRoom).dp), Gravity.START or Gravity.BOTTOM, name.second)
                    Words(words.chapter, words.more, draw.letterSize, draw.look, GlanceModifier.fillMaxWidth().height(chapterHeight.dp), Gravity.START or Gravity.CENTER_VERTICAL)
                }
            }
            return
        }
    } else {
        val room = width - shelf - BesideGap
        val name = letters.fitName(title.title, room, plan.coverHeight)
        if (name != null) {
            Row(GlanceModifier.fillMaxWidth().opens(title)) {
                Shelf(listOf(title), listOf(words), covers, draw, 0, letters, opens = false)
                Box(GlanceModifier.width((room + BesideGap).dp).height((plan.coverHeight + ShadowRoom).dp).padding(start = BesideGap.dp)) {
                    Words(title.title, null, name.first, draw.look, GlanceModifier.fillMaxSize(), Gravity.START or Gravity.CENTER_VERTICAL, name.second)
                }
            }
            return
        }
    }
    Shelf(listOf(title), listOf(words), covers, draw, 0, letters)
}

/** Covers side by side on one board, with their words, and at the end how many more titles have something new. */
@Composable
private fun Shelf(titles: List<NewChapterTitle>, words: List<ShelfWords>, covers: Map<Long, Bitmap>, draw: Draw, more: Int, letters: Letters, opens: Boolean = true) {
    val plan = draw.plan
    val counter = if (more > 0) plan.counterWidth else 0f
    val stand = plan.coverHeight + ShadowRoom
    // The board ends where the last thing on it ends, not where the words below it do.
    val spare = if (plan.beside) 0f else (plan.slot - BookGap - plan.coverWidth) / 2
    val all = plan.shelfWidth(titles.size, counter)
    Box(GlanceModifier.width(all.dp).height((stand + BoardHeight + if (plan.beside) 0f else wordsHeight(draw.fontScale)).dp)) {
        Box(GlanceModifier.padding(top = stand.dp)) { Board(all - spare * if (more > 0) 1 else 2, spare, draw) }
        Row(GlanceModifier.padding(start = (Overhang - BookGap / 2).dp)) {
            titles.forEachIndexed { index, title ->
                val slot = GlanceModifier.width(plan.slot.dp).let { if (opens) it.opens(title) else it }
                if (plan.beside) {
                    Row(slot.height(stand.dp).padding(start = (BookGap / 2 - ShadowRoom).dp), verticalAlignment = Alignment.Bottom) {
                        Cover(covers[title.mangaId], draw, plan.coverWidth)
                        Label(words[index], draw, GlanceModifier.width((plan.slot - plan.coverWidth - ShadowRoom * 2).dp).height(stand.dp).padding(start = (BesideGap - ShadowRoom).dp), Gravity.START or Gravity.CENTER_VERTICAL)
                    }
                } else {
                    Column(slot, horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(GlanceModifier.fillMaxWidth().height(stand.dp), contentAlignment = Alignment.BottomCenter) { Cover(covers[title.mangaId], draw, plan.coverWidth) }
                        Spacer(GlanceModifier.height(BoardHeight.dp))
                        Label(words[index], draw, GlanceModifier.fillMaxWidth().height(wordsHeight(draw.fontScale).dp), Gravity.CENTER)
                    }
                }
            }
            if (more > 0) {
                val said = LocalContext.current.stringResource(MR.strings.tsuzuki_widget_more, more)
                Words("+$more", null, letters.counterSize(), draw.look, GlanceModifier.width(counter.dp).height(stand.dp).semantics { contentDescription = said }, Gravity.CENTER)
            }
        }
    }
}

@Composable
private fun GlanceModifier.opens(title: NewChapterTitle): GlanceModifier {
    val context = LocalContext.current
    val count = context.pluralStringResource(MR.plurals.tsuzuki_widget_new_chapters, title.count, title.count)
    return clickable(actionStartActivity(readChapterIntent(context, title.mangaId, title.chapterId)))
        .semantics { contentDescription = listOf(title.title, title.chapterName, count).joinToString() }
}

/** The whole cover with its shadow. Its foot is the bottom of this picture. */
@Composable
private fun Cover(cover: Bitmap?, draw: Draw, width: Float) {
    val (wide, high) = if (cover != null) wholeCover(cover, width, width * 1.5f) else width to width * 1.5f
    val provider = if (cover == null) {
        ImageProvider(R.drawable.appwidget_cover_error)
    } else {
        ImageProvider(remember(cover, wide, draw.pixels) { standing(cover, wide.px(draw.pixels), high.px(draw.pixels), ShadowRoom.px(draw.pixels)) })
    }
    val around = if (cover == null) GlanceModifier.padding(start = ShadowRoom.dp, top = ShadowRoom.dp, end = ShadowRoom.dp) else GlanceModifier
    Box(around) {
        val margin = if (cover == null) 0f else ShadowRoom
        Image(provider, null, GlanceModifier.size((wide + margin * 2).dp, (high + margin).dp), ContentScale.FillBounds)
    }
}

@Composable
private fun Board(width: Float, start: Float, draw: Draw) {
    Box(GlanceModifier.padding(start = start.dp)) {
        Box(GlanceModifier.size(width.dp, BoardHeight.dp).background(ImageProvider(draw.look.board))) {}
    }
}

@Composable
private fun Label(words: ShelfWords, draw: Draw, modifier: GlanceModifier, gravity: Int) = Words(words.chapter, words.more, draw.letterSize, draw.look, modifier, gravity)

/** Glance has no text shadow and no alignment by the baseline, so words come from a layout of their own. */
@Composable
private fun Words(text: String, more: String?, size: Float, look: Look, modifier: GlanceModifier, gravity: Int, lines: Int = 1) {
    val views = RemoteViews(LocalContext.current.packageName, look.layout)
    fun set(words: Int, first: Int, second: Int) {
        views.setTextViewText(first, text)
        views.setTextViewTextSize(first, TypedValue.COMPLEX_UNIT_DIP, size)
        views.setInt(first, "setMaxLines", lines)
        views.setViewVisibility(second, if (more == null) View.GONE else View.VISIBLE)
        views.setTextViewText(second, more)
        views.setTextViewTextSize(second, TypedValue.COMPLEX_UNIT_DIP, size)
        views.setInt(words, "setGravity", gravity)
    }
    set(R.id.words, R.id.chapter, R.id.more)
    when (look) {
        Look.White, Look.Black -> {
            set(R.id.shade, R.id.shade_chapter, R.id.shade_more)
            set(R.id.shade_near, R.id.shade_near_chapter, R.id.shade_near_more)
        }
        // The veil is ground enough.
        Look.Half -> listOf(R.id.shade, R.id.shade_near).forEach { views.setViewVisibility(it, View.GONE) }
        Look.Opaque -> Unit
    }
    Box(modifier) { AndroidRemoteViews(views, GlanceModifier.fillMaxSize()) }
}

private val chapterNumbers = DecimalFormat("#.###", DecimalFormatSymbols(Locale.ROOT))

private fun NewChapterTitle.shortChapter(context: Context): String =
    if (chapterNumber >= 0) context.stringResource(MR.strings.tsuzuki_ch_short, chapterNumbers.format(chapterNumber)) else chapterName

/**
 * Opens [chapterId] in the reader. The category makes this intent differ from every other cover's: intents that differ only
 * in extras share one PendingIntent, and all covers would open the same chapter (https://issuetracker.google.com/issues/238793260).
 * The task is cleared because the reader is a single task that ignores a second intent: one left open would come back with its old chapter.
 */
internal fun readChapterIntent(context: Context, mangaId: Long, chapterId: Long): Intent = Intent()
    .setClassName(context, "eu.kanade.tachiyomi.ui.reader.ReaderActivity")
    .putExtra("manga", mangaId)
    .putExtra("chapter", chapterId)
    .addCategory("$mangaId/$chapterId")
    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
