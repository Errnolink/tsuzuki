package dev.errnolink.tsuzuki.polish

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import eu.kanade.tachiyomi.ui.download.DownloadQueueScreen
import org.junit.Test

/** A pick of a category frame by frame, and the message after a cancel. */
class RenderMotionTest : RenderScenes() {
    @Test
    fun render() = render(
        buildList {
            for (far in listOf(false, true)) for (frame in PickFrames) {
                add(Scene("pick-${if (far) "far" else "near"}-${"%03d".format(frame * 16)}", LightDark, waitForImages = false, undo = ::fewCategories) { pick(frame, far) })
            }
            for (frame in PickFrames) {
                add(Scene("pick-back-${"%03d".format(frame * 16)}", LightDark, waitForImages = false, undo = ::fewCategories) { pickBack(frame) })
            }
            add(Scene("names-over", LightDark, waitForImages = false, undo = ::fewCategories) { names("Reading", 200f) })
            add(Scene("names-few", LightDark, waitForImages = false, undo = ::fewCategories) { names("One title", 0f) })
            val cancelled = LightDark + Look.LargestText
            add(Scene("cancel-one", cancelled, waitForImages = false, undo = ::forgetDownloads) { cancelled(1) })
            add(Scene("cancel-three", cancelled, waitForImages = false, undo = ::forgetDownloads) { cancelled(3) })
        },
    )

    private fun pick(frame: Int, far: Boolean): Window {
        listOf("Weekend", "Someday").forEachIndexed { index, name ->
            sql("INSERT INTO categories(name, sort, flags, hidden, manga_order) VALUES ('$name', ${index + 3}, 0, 0, '')", "categories")
            sql("INSERT INTO mangas_categories(manga_id, category_id) SELECT mangas._id, categories._id FROM mangas, categories WHERE categories.name = '$name' AND mangas._id % 3 = $index", "mangas_categories")
        }
        return Window.home().apply {
            settleImages()
            scrolled(90f)
            check(tapStart("Reading"))
            check(tap(if (far) "Finished" else "Plan to read", settles = false))
            repeat(frame) { frame() }
        }
    }

    /** From a category at its top to one that is scrolled. */
    private fun pickBack(frame: Int): Window = pick(40, far = true).apply {
        check(tapStart("Finished"))
        check(tap("Reading", settles = false))
        repeat(frame) { frame() }
    }

    private fun names(category: String, scroll: Float): Window {
        sql("INSERT INTO categories(name, sort, flags, hidden, manga_order) VALUES ('One title', 3, 0, 0, '')", "categories")
        sql("INSERT INTO mangas_categories(manga_id, category_id) SELECT 1, _id FROM categories WHERE name = 'One title'", "mangas_categories")
        return Window.home().apply {
            settleImages()
            if (scroll > 0f) scrolled(scroll)
            if (category != "Reading") {
                check(tapStart("Reading"))
                check(tap(category))
                settle(20)
            }
            check(tapStart(category))
            settle(20)
        }
    }

    private fun fewCategories() {
        sql("DELETE FROM mangas_categories WHERE category_id IN (SELECT _id FROM categories WHERE sort > 2)", "mangas_categories")
        sql("DELETE FROM categories WHERE sort > 2", "categories")
    }

    private fun Window.scrolled(dp: Float) {
        val page = activity.window.decorView
        val from = Offset(page.width / 2f, page.height * 0.7f)
        drag(from, from.copy(y = from.y - (dp + 8f) * density), lift = false, steps = 6)
        settle(20)
        touch(android.view.MotionEvent.ACTION_CANCEL, listOf(from))
        settle(20)
    }

    private fun cancelled(times: Int): Window {
        queueDownloads(running = true)
        return screen(DownloadQueueScreen).apply {
            settleImages()
            repeat(times) {
                press(
                    nodes().first { node ->
                        node.config.getOrNull(SemanticsActions.OnClick) != null && node.label().any { it.startsWith("Cancel ") } && node.boundsInWindow.top > 100 * density
                    }.boundsInWindow.center,
                )
                settle(8)
            }
            settle(16)
        }
    }

    private companion object {
        val PickFrames = listOf(2, 5, 8, 11, 15, 24, 28)
    }
}
