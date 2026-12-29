package dev.errnolink.tsuzuki.ui.reader.viewer

import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.polish.Look
import dev.errnolink.tsuzuki.polish.RenderApplication
import dev.errnolink.tsuzuki.polish.ShadowDisplayContext
import dev.errnolink.tsuzuki.polish.ShadowPathIterator
import dev.errnolink.tsuzuki.polish.Window
import dev.errnolink.tsuzuki.reader.engine.model.ReaderChapter
import dev.errnolink.tsuzuki.reader.engine.model.ReaderNavCommand
import dev.errnolink.tsuzuki.reader.engine.model.ReaderPage
import dev.errnolink.tsuzuki.reader.engine.model.ReaderUiItem
import dev.errnolink.tsuzuki.reader.engine.viewer.ViewerNavigation
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import tachiyomi.domain.chapter.model.Chapter

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    application = RenderApplication::class,
    shadows = [ShadowDisplayContext::class, ShadowPathIterator::class],
    instrumentedPackages = ["androidx.graphics.path"],
)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
class WebtoonSeamTest {
    private fun chapter(id: Long): List<ReaderUiItem> {
        val chapter = ReaderChapter(Chapter.create().copy(id = id, url = "/chapter/$id", chapterNumber = id.toDouble()))
        val pages = List(5) { ReaderPage(index = it, url = "u$it", imageUrl = "i$it").apply { this.chapter = chapter } }
        chapter.state = ReaderChapter.State.Loaded(pages)
        return pages.map { ReaderUiItem.Page(it) }
    }

    private val items = chapter(1L) + chapter(2L)
    private var config by mutableStateOf(
        WebtoonViewerConfigUiModel(
            initialIndex = 4,
            activeChapterId = 1L,
            navigator = mockk<ViewerNavigation>(relaxed = true),
        ),
    )
    private val commands = MutableSharedFlow<ReaderNavCommand>(extraBufferCapacity = 8)
    private var place = -1

    private lateinit var window: Window

    private fun frames() = repeat(20) { window.frame() }

    private fun scrolled(): Float =
        window.nodes().firstNotNullOf { it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) }.value()

    private fun go(command: ReaderNavCommand) {
        commands.tryEmit(command)
        frames()
    }

    private fun withStrip(check: () -> Unit) {
        Window.configure(Look.Light)
        window = Window.open(ComponentActivity::class.java, Intent())
        try {
            (window.activity as ComponentActivity).setContent {
                TsuzukiTheme(reducedMotion = true) {
                    ComposeWebtoonViewer(
                        items = items,
                        config = config,
                        navCommands = commands,
                        onActiveItemChanged = { place = it },
                        onPageSelected = {},
                        onTransitionSelected = {},
                        onPageLongTap = {},
                        onNavigateAdjacent = {},
                    )
                }
            }
            frames()
            check()
        } finally {
            window.close()
        }
    }

    @Test
    fun turningBackAtTheSeamKeepsThePlaceWhenTheNextChapterBecomesActiveLate() = withStrip {
        go(ReaderNavCommand.SnapToPage(pageIndex = 1, chapterId = 2L))
        assertTrue("in the next chapter: $place", place >= 5)
        go(ReaderNavCommand.SnapToPage(pageIndex = 0, chapterId = 1L))
        assertTrue("back before the seam: $place", place in 0..2)
        // The active page is named differently at the top of another chapter; the strip itself must not move.
        val back = scrolled()
        Snapshot.withMutableSnapshot { config = config.copy(activeChapterId = 2L, initialIndex = 8) }
        frames()
        assertEquals(back, scrolled())
    }

    @Test
    fun aChapterChosenByHandIsJumpedToWhereverTheStripStood() = withStrip {
        go(ReaderNavCommand.SnapToPage(pageIndex = 2, chapterId = 1L))
        Snapshot.withMutableSnapshot { config = config.copy(activeChapterId = 2L, openedByHand = 2L, initialIndex = 8) }
        frames()
        assertEquals(8, place)
        Snapshot.withMutableSnapshot { config = config.copy(activeChapterId = 1L, openedByHand = 1L, initialIndex = 1) }
        frames()
        assertEquals(1, place)
    }
}
