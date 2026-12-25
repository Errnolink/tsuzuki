package dev.errnolink.tsuzuki.polish

import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import eu.kanade.tachiyomi.ui.reader.viewer.pager.PagerConfig
import org.junit.Test
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** Two pages without a fold, on half closed glass, and with a hinge between them, also with the controls open. */
class RenderHingeTest : RenderScenes() {
    private val preferences get() = Injekt.get<ReaderPreferences>()

    private fun scene(name: String, gap: Int, menus: Boolean = false) = Scene(
        name,
        looks = listOf(Look.Light, Look.Dark, Look.LargestText),
        pageIsContent = true,
        undo = {
            SampleFolds.remove()
            preferences.pageLayout().delete()
            preferences.defaultReadingMode().delete()
        },
    ) {
        SampleFolds.install()
        preferences.pageLayout().set(PagerConfig.PageLayout.DOUBLE_PAGES)
        preferences.defaultReadingMode().set(ReadingMode.RIGHT_TO_LEFT.flagValue)
        reader(2, 98, menus = false).apply {
            (activity as ReaderActivity).composeReaderHost!!.jumpToPageIndex(12)
            val view = activity.window.decorView
            if (gap >= 0) SampleFolds.set(SampleFold(android.graphics.Rect(view.width / 2 - gap / 2, 0, view.width / 2 + gap / 2, view.height), hinge = gap > 0))
            settleImages()
            (activity as ReaderActivity).viewModel.showMenus(menus)
            settle(40)
        }
    }

    @Test
    fun hinge() = render(
        listOf(scene("pages-plain", -1), scene("pages-half-closed", 0), scene("pages-hinge", 68), scene("pages-hinge-controls", 68, menus = true)),
    )
}
