package dev.errnolink.tsuzuki.ui.details

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ChapterLabelTest {

    @Test
    fun `formatRowTitle formats displayByNumber cleanly`() {
        assertEquals(
            "Chapter 12",
            ChapterLabel.formatRowTitle(
                name = "Vol. 1 Ch. 12: Title",
                number = 12.0,
                displayByNumber = true,
                chapterNumberPattern = "Chapter %1\$s",
                chapterShortPattern = "Ch. %1\$s",
            ),
        )
    }

    @Test
    fun `formatRowTitle normalizes volume and chapter prefixes`() {
        assertEquals(
            "Vol. 2 · Ch. 10",
            ChapterLabel.formatRowTitle(
                name = "Vol.2 Ch.10",
                number = 10.0,
                displayByNumber = false,
                chapterNumberPattern = "Chapter %1\$s",
                chapterShortPattern = "Ch. %1\$s",
            ),
        )
        assertEquals(
            "Ch. 5: Beginning",
            ChapterLabel.formatRowTitle(
                name = "Chapter 05: Beginning",
                number = 5.0,
                displayByNumber = false,
                chapterNumberPattern = "Chapter %1\$s",
                chapterShortPattern = "Ch. %1\$s",
            ),
        )
    }

    @Test
    fun `formatShortName normalizes recognized numbers and fallback volume chapters`() {
        assertEquals(
            "Ch. 7.5",
            ChapterLabel.formatShortName(
                chapterNumber = 7.5,
                isRecognized = true,
                name = "Vol. 1 Ch. 7.5",
                chapterShortPattern = "Ch. %1\$s",
            ),
        )
        assertEquals(
            "Vol. 2 · Ch. 10",
            ChapterLabel.formatShortName(
                chapterNumber = -1.0,
                isRecognized = false,
                name = "Volume 2 Chapter 10",
                chapterShortPattern = "Ch. %1\$s",
            ),
        )
    }

    @Test
    fun `a row says the number once, in front of the rest of the name`() {
        fun split(name: String, number: Double, byNumber: Boolean = false) = ChapterLabel.splitNumber(name, number, byNumber)

        assertEquals(NumberedChapter("1202", "I Want To Live", null), split("Ch. 1202 - I Want To Live", 1202.0))
        assertEquals(NumberedChapter("10.5", "Low Water", "Vol. 2"), split("Vol.2 Ch.10.5: Low Water", 10.5))
        // Nothing to repeat beside the number.
        assertEquals(NumberedChapter("12", null, null), split("Chapter 12", 12.0))
        assertEquals(NumberedChapter("12", null, null), split("Chapter 12: Title", 12.0, byNumber = true))
        // Its own words stay when they do not carry this number.
        assertEquals(NumberedChapter("3", "Extra: A Borrowed Coat", null), split("Extra: A Borrowed Coat", 3.0))
        assertEquals(NumberedChapter("40", "Chapter 4 part 2", null), split("Chapter 4 part 2", 40.0))
        assertEquals(NumberedChapter(null, "Oneshot", null), split("Oneshot", -1.0))
        // The number in other shapes, and in the middle of a name.
        listOf("105. Low Water", "#105 Low Water", "Ep. 105 - Low Water", "Chapter 105: 105. Low Water", "Episode 105 Low Water").forEach {
            assertEquals(NumberedChapter("105", "Low Water", null), split(it, 105.0), it)
        }
        assertEquals(NumberedChapter("105", null, null), split("105", 105.0))
        assertEquals(NumberedChapter(null, "Extra 3", null), split("Extra 3", 3.0))
        assertEquals(NumberedChapter("7", "100 Ways Home", null), split("Ch. 7 100 Ways Home", 7.0))
        assertEquals(NumberedChapter("3", "3rd Street", null), split("Ch. 3: 3rd Street", 3.0))
    }
}
