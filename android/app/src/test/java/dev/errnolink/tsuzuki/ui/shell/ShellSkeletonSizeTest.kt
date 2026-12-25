package dev.errnolink.tsuzuki.ui.shell

import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.polish.Look
import dev.errnolink.tsuzuki.polish.RenderScenes
import dev.errnolink.tsuzuki.polish.Window
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The loading rows of Sources, Updates and the MangaDex feed keep the height Blend had before the
 * other styles went (measured on blend/next-1226): 8 dp above and below content that is at least
 * 48 dp tall.
 */
class ShellSkeletonSizeTest : RenderScenes() {
    @Test
    fun `a source row is 64 dp and an update row 76 dp tall`() {
        Window.configure(Look.Light)
        val window = Window.open(ComponentActivity::class.java, Intent(Intent.ACTION_MAIN))
        val heights = mutableMapOf<String, Float>()
        fun probe(name: String) = Modifier.onSizeChanged { heights[name] = it.height / window.density }
        (window.activity as ComponentActivity).setContent {
            TsuzukiTheme(dark = false) {
                Column(Modifier.fillMaxWidth()) {
                    SourceRowSkeleton(RoundedCornerShape(12.dp), 0, probe("source"))
                    UpdateRowSkeleton(RoundedCornerShape(12.dp), 0, probe("update"))
                }
            }
        }
        window.settle()
        println("ShellSkeletonSize: $heights dp")
        assertEquals(64f, heights.getValue("source"), 0.5f)
        assertEquals(76f, heights.getValue("update"), 0.5f)
    }
}
