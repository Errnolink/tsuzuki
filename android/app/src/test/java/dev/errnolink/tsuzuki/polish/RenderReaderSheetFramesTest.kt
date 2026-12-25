package dev.errnolink.tsuzuki.polish

import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import java.io.File
import org.junit.Assume.assumeTrue
import org.junit.Test
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** Every frame of a sheet of the reader opening, to lay beside those of another build. */
class RenderReaderSheetFramesTest : RenderScenes() {
    @Test
    fun frames() {
        assumeTrue(System.getProperty("polish.render") == "blend")
        val preferences = Injekt.get<ReaderPreferences>()
        for (look in listOf(Look.Light, Look.Dark)) {
            Window.configure(look)
            preferences.defaultReadingMode().set(ReadingMode.RIGHT_TO_LEFT.flagValue)
            val window = reader(2, 98)
            window.settleImages()
            val model = (window.activity as ReaderActivity).viewModel
            for ((name, open) in listOf("settings" to model::openSettingsDialog, "chapters" to model::openChapterListDialog)) {
                open()
                repeat(16) { frame ->
                    window.frame()
                    window.save(File(System.getProperty("polish.out"), "$name-${look.suffix}-%02d.png".format(frame)))
                }
                model.closeDialog()
                window.settle(40)
            }
            window.close()
        }
        preferences.defaultReadingMode().delete()
    }
}
