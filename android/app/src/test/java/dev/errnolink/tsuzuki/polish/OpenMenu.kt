package dev.errnolink.tsuzuki.polish

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.AnnotatedString
import eu.kanade.tachiyomi.ui.manga.MangaScreen

/** The page of a title in Blend. */
internal fun RenderScenes.titlePage(id: Long = 2, look: Look = Look.Light): Window {
    Window.configure(look)
    return screen(MangaScreen(id)).apply { settleImages() }
}

internal fun Window.menu(label: String) = check(tap(label)) { "no $label" }

internal fun Window.controls() = nodes().filter { it.config.getOrNull(SemanticsActions.OnClick) != null }

/** The words of the rows of the open menu, from the top. */
internal fun Window.rows(title: String): List<String> {
    val pane = nodes().first { it.config.getOrNull(SemanticsProperties.PaneTitle) == title }
    val out = mutableListOf<String>()
    fun words(node: SemanticsNode): List<String> = node.label() + node.children.flatMap(::words)
    fun visit(node: SemanticsNode) {
        if (node.config.getOrNull(SemanticsActions.OnClick) != null) words(node).firstOrNull()?.let(out::add) else node.children.forEach(::visit)
    }
    visit(pane)
    return out
}

internal fun Window.isOpen(title: String) = nodes().any { it.config.getOrNull(SemanticsProperties.PaneTitle) == title }

internal fun Window.state(label: String) =
    nodes().first { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true && it.config.getOrNull(SemanticsProperties.StateDescription) != null }
        .config[SemanticsProperties.StateDescription]

internal fun Window.back() { (activity as ComponentActivity).onBackPressedDispatcher.onBackPressed(); settle(20) }

internal fun Window.ticked(name: String): ToggleableState? =
    generateSequence(nodes().first { it.label().contains(name) && it.boundsInWindow.width > 0 }) { it.parent }
        .firstNotNullOfOrNull { it.config.getOrNull(SemanticsProperties.ToggleableState) }

internal fun Window.type(label: String, text: String) {
    val value = nodes().first { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true && it.config.getOrNull(SemanticsProperties.StateDescription) != null }
    value.config[SemanticsActions.OnClick].action!!.invoke()
    settle(6)
    val field = nodes().first { it.config.getOrNull(SemanticsActions.SetText) != null }
    field.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString(text))
    settle(3)
    nodes().first { it.config.getOrNull(SemanticsActions.OnImeAction) != null }.config[SemanticsActions.OnImeAction].action!!.invoke()
    settle(30)
}
