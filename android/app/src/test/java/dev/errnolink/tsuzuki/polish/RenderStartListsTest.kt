package dev.errnolink.tsuzuki.polish

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import dev.errnolink.tsuzuki.ui.browse.AddSourcesScreen
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.extension.model.Extension
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Test
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** Add sources with updates, what is installed and extensions by language, each a card of rows; and the library while titles are chosen. */
class RenderStartListsTest : RenderScenes() {
    private val looks = listOf(Look.Light, Look.Dark, Look.LargestText)

    private fun store(): Window {
        app.installSources()
        @Suppress("UNCHECKED_CAST")
        val installed = ExtensionManager::class.java.getDeclaredField("installedExtensionMapFlow").apply { isAccessible = true }
            .get(Injekt.get<ExtensionManager>()) as MutableStateFlow<Map<String, Extension.Installed>>
        installed.value = installed.value.entries.withIndex().associate { (nth, entry) -> entry.key to entry.value.copy(hasUpdate = nth < 2) }
        // The store has no address here, so it answers with nothing first.
        return screen(AddSourcesScreen()).apply { settle(20); offerExtensions(60); settle(20) }
    }

    /** One title chosen, and the library pushed up under the bar. */
    private fun choosing(): Window = Window.home().apply {
        settleImages()
        nodes().last { it.config.getOrNull(SemanticsActions.OnLongClick) != null }.config[SemanticsActions.OnLongClick].action?.invoke()
        settle(30)
        check(tap("Select")) { "No way to choose" }
        settle(20)
        scroll()
    }

    @Test
    fun render() = render(
        listOf(
            Scene("add-sources", looks) { store() },
            Scene("add-sources-down", looks) { store().apply { scroll() } },
            Scene("add-sources-end", Light) { store().apply { scrollToEnd() } },
            Scene("library-choosing", LightDark) { choosing() },
        ),
    )
}
