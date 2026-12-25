package dev.errnolink.tsuzuki.polish

import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.designsystem.JoinedFold
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.ui.details.FoldAction
import dev.errnolink.tsuzuki.ui.details.FoldingContinue
import eu.kanade.tachiyomi.ui.main.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ContinueWordsTest : RenderScenes() {
    @Test
    fun `actions come back beside Continue when its words get shorter`() {
        Window.configure(Look.Light)
        val short = "Continue"
        val long = "No matching chapters"
        var words by mutableStateOf(short)
        var whole = -1
        val window = Window.open(MainActivity::class.java, Intent(Intent.ACTION_MAIN))
        try {
            (window.activity as ComponentActivity).setContent {
                TsuzukiTheme(dark = false) {
                    FoldingContinue(
                        words, words, {}, List(5) { FoldAction(it) { Box(Modifier) } }, true, { Color.Black }, "",
                        JoinedFold("fold", "unfold"), { whole = it }, Modifier.width(340.dp),
                    )
                }
            }
            window.settle()
            val first = whole
            words = long
            window.settle()
            assertTrue("control: long words take room, $first then $whole", whole < first)
            words = short
            window.settle()
            assertEquals("the same words, the same actions", first, whole)
        } finally {
            window.close()
        }
    }
}
