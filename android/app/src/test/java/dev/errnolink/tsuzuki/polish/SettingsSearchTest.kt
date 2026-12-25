package dev.errnolink.tsuzuki.polish

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import eu.kanade.tachiyomi.util.system.GLUtil
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import java.security.Provider
import java.security.Security
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

internal fun Window.searchField(): SemanticsNode? =
    nodes().lastOrNull { it.config.getOrNull(SemanticsActions.SetText) != null && "Search settings" in it.label() }

internal fun Window.type(words: String) {
    checkNotNull(searchField()) { "No search field" }.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString(words))
    settle(30)
}

/** A search reads every page of the settings, also Security and Advanced: this lends the JVM the key store and the texture size they ask for. */
internal fun lendPhoneParts() {
    if (Security.getProvider("LentKeyStore") == null) {
        Security.addProvider(object : Provider("LentKeyStore", 1.0, "") { init { put("KeyStore.AndroidKeyStore", "sun.security.pkcs12.PKCS12KeyStore") } })
    }
    mockkObject(GLUtil)
    every { GLUtil.DEVICE_TEXTURE_LIMIT } returns 4096
    every { GLUtil.CUSTOM_TEXTURE_LIMIT_OPTIONS } returns listOf(4096, 3072, 2048)
}

internal fun takePhonePartsBack() {
    Security.removeProvider("LentKeyStore")
    unmockkObject(GLUtil)
}

/** The header of the settings is their search field: no other page, the list stays, closing brings the header back. */
class SettingsSearchTest : RenderScenes() {
    private lateinit var window: Window

    @Before fun blend() {
        lendPhoneParts()
    }

    @After fun reset() {
        Window.closeAll()
        takePhonePartsBack()
    }

    private fun open(room: Room = Room.Phone) {
        Window.configure(Look.Light, room)
        window = settings()
        assertTrue(window.tap("Search"))
        window.settle(40)
    }

    private fun shows(text: String) = window.words { it == text }.any { it.alpha > 0.9f && it.bottom > 0 && it.bottom < window.activity.window.decorView.height }
    private fun has(label: String) = window.nodes().any { label in it.label() }
    private fun back() {
        window.activity.let { (it as androidx.activity.ComponentActivity).onBackPressedDispatcher.onBackPressed() }
        window.settle(45)
    }

    @Test fun theHeaderTurnsIntoTheFieldAndTheListStays() {
        open()
        val field = checkNotNull(window.searchField()) { "No field" }
        assertTrue("The list is still there", shows("Appearance"))
        assertFalse("There is no second title", shows("Settings") || shows("Search settings") && window.words { it == "Search settings" }.size > 1)
        val row = window.words { it == "Appearance" }.first()
        assertTrue("in the header's place", field.boundsInWindow.top < 90 * window.density)
        assertTrue("and the list begins right below it", row.bottom < 170 * window.density)
        val close = window.bounds("Close search")
        assertTrue("The close stands beside the field", close.left > field.boundsInWindow.right)
        assertEquals("as round as it is high", close.width, close.height, 1.5f)
        assertEquals("at the edge of the rows", window.activity.window.decorView.width - close.right, 16 * window.density, 1.5f)
        assertTrue(window.tap("Close search"))
        window.settle(40)
        assertTrue("The title is back", shows("Settings"))
        assertTrue("and so is the button", has("Search"))
        assertTrue(shows("Appearance"))
        assertEquals("No field is left", null, window.searchField())
    }

    @Test fun wordsReplaceTheListAndTheCrossClearsBeforeItCloses() {
        open()
        window.type("backup ")
        assertFalse("Results stand in place of the list", shows("Appearance"))
        assertTrue(has("Create backup"))
        assertTrue("Each says where it is", has("Backup & sync"))
        assertTrue(window.tap("Clear search"))
        window.settle(30)
        assertTrue("Without words the list is there again", shows("Appearance"))
        assertNotNull("and the field still open", window.searchField())
        window.type("qqqq")
        assertTrue(shows("No matching settings"))
        back()
        assertEquals("Back closes the search", null, window.searchField())
        assertTrue("and stays in the settings", shows("Settings") && shows("Appearance"))
    }

    @Test fun aResultOpensAndBackReturnsToTheResults() {
        open()
        window.type("backup")
        window.coverScreen()
        assertTrue(window.nodes().first { "Create backup" in it.label() }.let { node ->
            generateSequence(node) { it.parent }.first { it.config.getOrNull(SemanticsActions.OnClick) != null }.config[SemanticsActions.OnClick].action!!.invoke()
        })
        window.settle(60)
        assertEquals("The field stays behind", null, window.searchField())
        assertTrue(shows("Backup & sync"))
        back()
        val field = checkNotNull(window.searchField()) { "The search is gone" }
        assertEquals("backup", field.config[SemanticsProperties.EditableText].text)
        assertFalse("The keyboard waits for a tap", field.config[SemanticsProperties.Focused])
        assertTrue(has("Create backup"))
    }

    @Test fun aPageOpenedWithoutWordsLeavesNoSearchBehind() {
        open()
        assertTrue(window.tap("Appearance", opensScreen = false))
        window.settle(60)
        back()
        assertEquals(null, window.searchField())
        assertTrue(shows("Settings"))
    }

    @Test fun besideAPageTheFieldKeepsToTheListOnATablet() = besideAPage(Room.TabletLandscape)

    @Test fun besideAPageTheFieldKeepsToTheListOnAPhoneOnItsSide() = besideAPage(Room.Landscape)

    private fun besideAPage(room: Room) {
        open(room)
        val close = window.bounds("Close search")
        assertTrue("The field and its close stay above the list", close.right < 420 * window.density)
        val row = window.nodes().first { "Appearance" in it.label() }.let { word -> generateSequence(word) { it.parent }.first { it.config.getOrNull(SemanticsActions.OnClick) != null } }
        assertEquals("and end with it", row.boundsInWindow.right, close.right, 1.5f)
        window.type("backup")
        assertTrue(window.tap("Create backup"))
        window.settle(60)
        assertNotNull("The results stay beside the page they open", window.searchField())
        assertTrue("The page beside the list opens", window.words { it == "Create backup" }.any { it.left > close.right })
    }

    @Test fun aRowOfThePageThatIsOpenAlreadyIsBroughtIntoView() {
        open(Room.Landscape)
        val list = window.bounds("Close search").right
        window.type("relative timestamps")
        fun beside() = window.words { it == "Relative timestamps" }.filter { it.left > list && it.bottom < window.activity.window.decorView.height }
        assertTrue("It is further down at first", beside().isEmpty())
        assertTrue(window.tap("Relative timestamps"))
        window.settle(60)
        assertEquals(1, beside().size)
    }

    @Test fun rightToLeftTheFieldStandsInTheHeaderToo() {
        Window.configure(Look.Light, Room.Phone)
        org.robolectric.RuntimeEnvironment.setQualifiers("+ar-ldrtl")
        window = settings()
        val d = window.density
        window.nodes().filter { it.config.getOrNull(SemanticsActions.OnClick) != null && it.boundsInWindow.let { at -> at.top < 90 * d && at.width in 40 * d..60 * d } }
            .minBy { it.boundsInWindow.left }.config[SemanticsActions.OnClick].action!!.invoke()
        window.settle(40)
        val field = window.nodes().last { it.config.getOrNull(SemanticsActions.SetText) != null && it.boundsInWindow.top < 90 * d }.boundsInWindow
        assertTrue("$field", field.left > 72 * d && field.right <= window.activity.window.decorView.width - 16 * d && field.width > 200 * d)
    }
}
