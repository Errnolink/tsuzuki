package dev.errnolink.tsuzuki.polish

import eu.kanade.tachiyomi.ui.home.HomeScreen
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.robolectric.RuntimeEnvironment
import java.util.Locale

/** Words of one script in an app of the other: the app in Arabic, a synopsis in English and one in Arabic. */
class ArabicTextTest : RenderScenes() {
    private val more = "المزيد"

    private val usual = Locale.getDefault()

    @Before
    fun arabic() {
        Window.configure(Look.Light)
        RuntimeEnvironment.setQualifiers("+ar-ldrtl")
        // The app keeps some number formats for as long as the process lives, and the next tests share it.
        Locale.setDefault(usual)
    }

    @After
    fun reset() {
        RuntimeEnvironment.setQualifiers("+en-rUS-ldltr")
        Locale.setDefault(usual)
    }

    /** The synopsis with the word that opens the rest of it. */
    private fun ends(story: String, start: String): Pair<Word, Word> {
        sql("UPDATE mangas SET description = '$story' WHERE _id = 2", "mangas")
        val window = screen(MangaScreen(2))
        try {
            window.settleImages()
            return window.words { it.startsWith(start) }.first() to window.words { it == more }.first()
        } finally {
            window.close()
        }
    }

    /** What ends in dots among the words of a page. */
    private fun cut(tab: HomeScreen.Tab): List<String> = tab(tab).run {
        try {
            settleImages()
            faults().filter { it.startsWith("cut") && it.endsWith("ends in dots") }
        } finally {
            close()
        }
    }

    @Test
    fun `the name of a page is whole`() {
        for ((tab, name) in listOf(HomeScreen.Tab.Browse() to "تصفَّح", HomeScreen.Tab.History to "اليوم")) {
            val cut = cut(tab)
            assertTrue("$name: $cut", cut.none { name in it })
        }
    }

    @Test
    fun `more stands where the words of the synopsis end`() {
        val (english, afterEnglish) = ends("A lighthouse keeper writes down every ship that passes in the night. ".repeat(6), "A lighthouse")
        assertEquals("English ends at the right", english.right, afterEnglish.right, 1f)
        val (arabic, afterArabic) = ends("يكتب حارس المنارة أسماء كل السفن التي تمر في الليل. ".repeat(6), "يكتب حارس")
        assertEquals("Arabic ends at the left", arabic.left, afterArabic.left, 1f)
    }
}
