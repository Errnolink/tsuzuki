package dev.errnolink.tsuzuki.polish

import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.LayoutDirection
import dev.errnolink.tsuzuki.designsystem.Ellipsis
import dev.errnolink.tsuzuki.designsystem.Search
import dev.errnolink.tsuzuki.designsystem.TsuzukiIcons
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.ui.shell.ShellTopAction
import dev.errnolink.tsuzuki.ui.shell.ShellTopControlRow
import dev.errnolink.tsuzuki.ui.shell.ShellTopControls
import dev.errnolink.tsuzuki.ui.shell.ShellTopDeclaration
import eu.kanade.tachiyomi.ui.main.MainActivity
import kotlin.math.abs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode

/** The title of a page stands in the middle, whatever buttons are beside it. */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    application = RenderApplication::class,
    shadows = [ShadowDisplayContext::class, ShadowPathIterator::class],
    instrumentedPackages = ["androidx.graphics.path"],
)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
class HeaderTitleTest {
    private val key = "header-title-test"
    private var window: Window? = null

    @After
    fun reset() {
        window?.close()
        ShellTopControls.declarations.remove(key)
    }

    private class Header(val left: Float, val right: Float, val shortened: Boolean, val width: Float, val buttons: List<ClosedFloatingPointRange<Float>>) {
        val middle get() = (left + right) / 2
        val length get() = right - left
    }

    private fun header(title: String, back: Boolean, actions: Int, direction: LayoutDirection, look: Look = Look.Light): Header {
        window?.close()
        Window.configure(look)
        val labels = listOf("First", "Second", "Third").take(actions)
        ShellTopControls.declarations[key] = ShellTopDeclaration().apply {
            this.title = title
            if (back) this.back = ShellTopAction("Back", TsuzukiIcons.Ellipsis, {})
            this.actions = labels.map { ShellTopAction(it, TsuzukiIcons.Search, {}, separate = it == "Third") }
        }
        val open = Window.open(MainActivity::class.java, Intent(Intent.ACTION_MAIN)).also { window = it }
        (open.activity as ComponentActivity).setContent {
            TsuzukiTheme(dark = false) {
                CompositionLocalProvider(LocalLayoutDirection provides direction) {
                    ShellTopControlRow(key, null, moving = false, progress = { 1f })
                }
            }
        }
        open.settle(40)
        val nodes = open.nodes()
        val words = nodes.single { it.config.getOrNull(SemanticsProperties.Text)?.firstOrNull()?.text == title }
        val layout = mutableListOf<TextLayoutResult>().also { words.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(it) }.single()
        val bounds = words.boundsInWindow
        // The text is laid out inside a small padding that is the same on both sides.
        val inset = (bounds.width - layout.size.width) / 2
        return Header(
            left = bounds.left + inset + layout.getLineLeft(0),
            right = bounds.left + inset + layout.getLineRight(0),
            shortened = layout.isLineEllipsized(0),
            width = open.activity.window.decorView.width.toFloat(),
            buttons = (labels + listOfNotNull("Back".takeIf { back })).map { label -> open.bounds(label).let { it.left..it.right } },
        )
    }

    /** One method, because Compose keeps the main dispatcher of the first app a test process starts. */
    @Test
    fun `the title is in the middle of the screen and stops before the buttons`() {
        val own = header("Backup", false, 0, LayoutDirection.Ltr).length
        for (direction in LayoutDirection.entries) for (back in listOf(true, false)) for (actions in 0..2) {
            val at = "$direction, back $back, $actions buttons"
            val short = header("Backup", back, actions, direction)
            assertEquals("in the middle: $at", short.width / 2, short.middle, 1.5f)
            assertTrue("whole and at its own size: $at", !short.shortened && abs(short.length - own) < 1f)

            val long = header("A title that is far too long for the top of any phone, however small its letters are", back, actions, direction)
            assertTrue("shortened: $at", long.shortened)
            assertTrue("clear of the buttons: $at", long.buttons.none { it.start < long.right && it.endInclusive > long.left })
        }
        val roomy = header("Extensions", true, 0, LayoutDirection.Ltr).length
        for (direction in LayoutDirection.entries) {
            val tight = header("Extensions", true, 3, direction)
            assertTrue("smaller instead of cut: $direction, ${tight.length} of $roomy", !tight.shortened && tight.length < roomy - 2f)
            assertEquals("and still in the middle: $direction", tight.width / 2, tight.middle, 1.5f)
            assertTrue("and clear of the buttons: $direction", tight.buttons.none { it.start < tight.right && it.endInclusive > tight.left })
        }
        val large = header("A title that is far too long for the top of any phone, however small its letters are", true, 2, LayoutDirection.Ltr, Look.LargestText)
        assertTrue("clear of the buttons in large text", large.buttons.none { it.start < large.right && it.endInclusive > large.left })
    }
}
