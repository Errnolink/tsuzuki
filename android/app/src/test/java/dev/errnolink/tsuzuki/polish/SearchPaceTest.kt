package dev.errnolink.tsuzuki.polish

import dev.errnolink.tsuzuki.ui.shell.ShellTopControls
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test

/** The search button grows into its field calmly and goes back from half way. */
class SearchPaceTest : RenderScenes() {
    @After
    fun reset() {
        Window.closeAll()
    }

    /** How far the field has come: 0 is the button. */
    private fun field(): Float = ShellTopControls.declarations.values.firstNotNullOf { it.search }.state.flightProgress

    @Test
    fun `the field grows calmly and turns half way`() {
        Window.configure(Look.Light)
        val window = Window.home().apply { settleImages() }
        check(window.tapStart("Search", settles = false))
        val open = window.trace(50) { field() }
        println("NOTE search open ${open.arrives(0.95f)}: $open")
        assertTrue("$open", open.arrives(0.95f) >= 320)
        val back = (window.activity as androidx.activity.ComponentActivity).onBackPressedDispatcher
        back.onBackPressed()
        val close = window.trace(9) { field() }
        check(window.tapStart("Search", settles = false)) { window.nodes().flatMap { it.label() }.takeLast(20) }
        val again = window.trace(40) { field() }
        println("NOTE search close $close again $again")
        assertTrue("it turns where it is: $close then $again", kotlin.math.abs(again.values[1] - close.values.last()) < 0.2f)
    }
}
