package dev.errnolink.tsuzuki.ui.shell

import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.designsystem.WindowWidthClass
import eu.kanade.domain.ui.model.TabletUiMode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ShellTabletLayoutTest {
    @Test
    fun `automatic keeps the width rules`() {
        val layout = tabletLayout(TabletUiMode.AUTOMATIC, landscape = false)

        assertFalse(shellIsWide(layout, WindowWidthClass.Compact))
        assertTrue(shellIsWide(layout, WindowWidthClass.Medium))
        assertFalse(settingsUsesTwoPane(layout, WindowWidthClass.Medium, 700f))
        assertTrue(settingsUsesTwoPane(layout, WindowWidthClass.Expanded, 1280f))
    }

    @Test
    fun `never keeps the bar and a single settings pane on wide windows`() {
        val layout = tabletLayout(TabletUiMode.NEVER, landscape = true)

        assertFalse(shellIsWide(layout, WindowWidthClass.Expanded))
        assertFalse(settingsUsesTwoPane(layout, WindowWidthClass.Expanded, 1280f))
    }

    @Test
    fun `always lays the shell out wide, and the bar still stays at the foot of a phone`() {
        val layout = tabletLayout(TabletUiMode.ALWAYS, landscape = false)

        assertTrue(shellIsWide(layout, WindowWidthClass.Compact))
        assertEquals(NavigationPlace.Bottom, navigationPlace(wide = true, widthDp = 412f))
    }

    @Test
    fun `always and landscape split settings only once both panes fit`() {
        for (mode in listOf(TabletUiMode.ALWAYS, TabletUiMode.LANDSCAPE)) {
            val layout = tabletLayout(mode, landscape = true)

            assertFalse(settingsUsesTwoPane(layout, WindowWidthClass.Compact, 400f))
            assertTrue(settingsUsesTwoPane(layout, WindowWidthClass.Medium, 700f))
            assertTrue(shellIsWide(layout, WindowWidthClass.Medium))
        }
    }

    @Test
    fun `landscape mode follows the window shape, not the width class`() {
        val portrait = tabletLayout(TabletUiMode.LANDSCAPE, landscape = false)

        assertFalse(shellIsWide(portrait, WindowWidthClass.Expanded))
        assertFalse(settingsUsesTwoPane(portrait, WindowWidthClass.Expanded, 1280f))
        assertTrue(shellIsWide(tabletLayout(TabletUiMode.LANDSCAPE, landscape = true), WindowWidthClass.Medium))
    }

    @Test
    fun `the place of a wide window's bar is one value`() {
        for (width in listOf(600f, 673f, 800f, 892f, 1280f)) {
            assertEquals(WideNavigationPlace, navigationPlace(wide = true, widthDp = width))
            assertEquals(NavigationPlace.Bottom, navigationPlace(wide = true, widthDp = width, wanted = NavigationPlace.Bottom))
            assertEquals(NavigationPlace.Bottom, navigationPlace(wide = false, widthDp = width))
        }
    }

    @Test
    fun `the bar gives up names before it reaches the title or the buttons`() {
        val widths = mapOf(NamesShown.Every to 400.dp, NamesShown.Chosen to 270.dp, NamesShown.None to 208.dp)
        fun names(row: Int, buttons: Int = 100, text: Float = 1f) = namesThatFit(row.dp, 16.dp, buttons.dp, text) { widths.getValue(it) }
        assertEquals(NamesShown.Every, names(1280))
        assertEquals(NamesShown.Every, names(800))
        assertEquals(NamesShown.Chosen, names(673))
        assertEquals(NamesShown.None, names(500))
        assertEquals(NamesShown.None, names(673, buttons = 180))
        assertEquals(null, names(673, buttons = 220))
        for (row in 480..1400 step 20) for (buttons in listOf(0, 54, 102, 150, 198)) {
            val shown = names(row, buttons) ?: continue
            assertTrue(row / 2f - widths.getValue(shown).value / 2 >= buttons + 16 + 12, "$row with $buttons")
        }
    }

    @Test
    fun `the width of the bar follows its names`() {
        val named = listOf(100f, 90f, 110f)
        assertEquals(308f, besideBarWidth(named, 48f, 8f, NamesShown.Every))
        assertEquals(214f, besideBarWidth(named, 48f, 8f, NamesShown.Chosen))
        assertEquals(152f, besideBarWidth(named, 48f, 8f, NamesShown.None))
    }

    @Test
    fun `an upright tablet splits settings, a foldable does not, and only in a style laid out for it`() {
        val automatic = tabletLayout(TabletUiMode.AUTOMATIC, landscape = false)

        assertTrue(settingsUsesTwoPane(automatic, WindowWidthClass.Medium, 800f))
        assertFalse(settingsUsesTwoPane(automatic, WindowWidthClass.Medium, 700f))
        assertFalse(settingsUsesTwoPane(automatic, WindowWidthClass.Medium, 800f, fontScale = 1.5f))
        assertFalse(settingsUsesTwoPane(automatic, WindowWidthClass.Compact, 590f, fontScale = 0.75f))
        assertTrue(settingsUsesTwoPane(automatic, WindowWidthClass.Expanded, 1280f, fontScale = 2f))
        assertFalse(settingsUsesTwoPane(tabletLayout(TabletUiMode.NEVER, landscape = false), WindowWidthClass.Medium, 800f))
    }

    @Test
    fun `the page of a setting is never narrower than a phone`() {
        for (width in listOf(776f, 800f, 840f, 900f, 1199f, 1200f, 1280f, 1600f)) {
            val page = width - settingsListWidth(width, 800f).value - 24f
            assertTrue(page >= 412f, "$width leaves $page")
        }
        assertEquals(320.dp, settingsListWidth(892f, 412f))
        assertEquals(412.dp, settingsListWidth(1280f, 800f))
    }
}
