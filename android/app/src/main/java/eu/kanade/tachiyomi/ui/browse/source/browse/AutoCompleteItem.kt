package eu.kanade.tachiyomi.ui.browse.source.browse

import android.os.SystemClock
import android.view.ViewConfiguration
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.InputChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastForEach
import androidx.compose.ui.window.PopupProperties
import dev.errnolink.tsuzuki.designsystem.PullDownMenu
import dev.errnolink.tsuzuki.designsystem.PullDownMenuItem
import dev.errnolink.tsuzuki.designsystem.menuMorphSource
import dev.errnolink.tsuzuki.designsystem.rememberMenuMorphSource
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tachiyomi.presentation.core.components.SettingsItemsPaddings
import tachiyomi.presentation.core.util.runOnEnterKeyPressed

@Composable
fun AutoCompleteItem(
    name: String,
    state: ImmutableList<String>,
    hint: String,
    values: ImmutableList<String>,
    skipAutoFillTags: ImmutableList<String>,
    validPrefixes: ImmutableList<String>,
    onChange: (List<String>) -> Unit,
) {
    Column(
        Modifier.fillMaxWidth()
            .padding(
                horizontal = SettingsItemsPaddings.Horizontal,
                vertical = SettingsItemsPaddings.Vertical,
            ),
    ) {
        AutoCompleteTextField(
            values = values,
            label = name,
            placeholder = hint,
            onValueFilter = { tag ->
                val prefix = validPrefixes.find { tag.startsWith(it) }
                val tagNoPrefix = if (prefix != null) {
                    tag.removePrefix(prefix)
                } else {
                    tag
                }

                Pair({ it.contains(tagNoPrefix, true) }, prefix)
            },
            onSubmit = { tag ->
                val tagNoPrefix = validPrefixes.find { tag.startsWith(it) }?.let { tag.removePrefix(it).trim() } ?: tag
                if (tagNoPrefix !in skipAutoFillTags) {
                    onChange(state + tag)
                    true
                } else {
                    false
                }
            },
        )
        FlowRow(
            modifier = Modifier.padding(end = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            state.forEach {
                InputChip(
                    selected = false,
                    onClick = {
                        onChange(state - it)
                    },
                    label = {
                        Text(
                            text = it,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    trailingIcon = {
                        Icon(Icons.Default.Close, contentDescription = it)
                    },
                    colors = InputChipDefaults.inputChipColors(
                        containerColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f),
                        labelColor = MaterialTheme.colorScheme.onSurface,
                    ),
                )
            }
        }
    }
}

@Composable
fun AutoCompleteTextField(
    label: String? = null,
    placeholder: String? = null,
    values: ImmutableList<String>,
    onValueFilter: ((String) -> (Pair<(String) -> Boolean, String?>)),
    onSubmit: (String) -> Boolean,
) {
    var expanded by remember { mutableStateOf(false) }
    var value by remember { mutableStateOf(TextFieldValue("")) }
    val focusManager = LocalFocusManager.current
    fun submit() {
        if (onSubmit(value.text)) {
            focusManager.clearFocus()
            value = TextFieldValue("")
        }
    }
    BackHandler(expanded) {
        focusManager.clearFocus()
        expanded = false
    }

    val filteredValues by produceState(emptyList(), value) {
        withContext(Dispatchers.Default) {
            val (filter, prefix) = onValueFilter(value.text)
            this@produceState.value = values.asSequence()
                .filter(filter)
                .take(100)
                .let {
                    if (prefix != null) {
                        it.map { tag ->
                            prefix + tag
                        }
                    } else {
                        it
                    }
                }
                .toList()
        }
    }

    var field by remember { mutableStateOf(FieldPlace()) }
    // A touch on the field also counts as one outside the menu, and must not open it again.
    val closedAt = remember { longArrayOf(0L) }
    Box(Modifier.fillMaxWidth().onGloballyPositioned { field = FieldPlace(it.positionInWindow().y, it.size, it.findRootCoordinates().size.height) }) {
        ExposedDropdownMenuBox(
            expanded = expanded,
            onExpandedChange = { expanded = it && SystemClock.uptimeMillis() - closedAt[0] > ViewConfiguration.getLongPressTimeout() },
        ) {
            OutlinedTextField(
                value = value,
                onValueChange = {
                    value = it
                    expanded = true // todo remove if focus bug is fixed
                },
                label = if (label != null) {
                    { Text(label) }
                } else {
                    null
                },
                placeholder = if (placeholder != null) {
                    { Text(placeholder) }
                } else {
                    null
                },
                modifier = Modifier
                    .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryEditable)
                    .fillMaxWidth()
                    .runOnEnterKeyPressed { submit() },
                singleLine = true,
                keyboardActions = KeyboardActions { submit() },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                trailingIcon = {
                    ExposedDropdownMenuDefaults.TrailingIcon(
                        expanded = expanded,
                    )
                },
                colors = ExposedDropdownMenuDefaults.textFieldColors(),
            )
        }
        TagSuggestions(
            open = expanded && value.text.length > 2 && filteredValues.isNotEmpty(),
            dismiss = {
                expanded = false
                closedAt[0] = SystemClock.uptimeMillis()
            },
            label = label,
            tags = filteredValues,
            field = field,
            choose = {
                value = TextFieldValue(it, TextRange(it.length))
                submit()
            },
        )
    }
}

/** Where the field stands in its window, in pixels. */
private data class FieldPlace(val top: Float = 0f, val size: IntSize = IntSize.Zero, val window: Int = 0)

/** The menu leaves what is typed in sight: it opens under it, or above it where the keyboard leaves more room there. The field keeps the keyboard. */
@Composable
private fun BoxScope.TagSuggestions(
    open: Boolean,
    dismiss: () -> Unit,
    label: String?,
    tags: List<String>,
    field: FieldPlace,
    choose: (String) -> Unit,
) {
    // What was found last stays in the menu while it closes.
    val shown = remember { arrayOf(tags) }
    if (open) shown[0] = tags
    val source = rememberMenuMorphSource(borderless = true)
    val density = LocalDensity.current
    val bars = WindowInsets.systemBars.getTop(density)
    val covered = maxOf(WindowInsets.ime.getBottom(density), WindowInsets.navigationBars.getBottom(density))
    val gap = with(density) { (MenuPlace + 3.dp + 16.dp).toPx() }
    val below = field.window - covered - bars - field.top - field.size.height - gap
    val above = field.top - bars - gap
    val up = above > below && below < with(density) { 200.dp.toPx() }
    Box(
        Modifier.align(if (up) Alignment.TopStart else Alignment.BottomStart)
            .offset(y = if (up) -(MenuPlace + 3.dp) else MenuPlace + 3.dp)
            .size(MenuPlace)
            .menuMorphSource(source),
    ) {
        PullDownMenu(
            expanded = open,
            onDismissRequest = dismiss,
            paneTitle = label,
            properties = PopupProperties(focusable = false),
            width = with(density) { field.size.width.toDp() } + 12.dp,
            maxHeight = with(density) { maxOf(if (up) above else below, 96.dp.toPx()).toDp() },
            // No room under the field makes it grow upwards.
            bottomInset = if (up) with(density) { field.window.toDp() } else 0.dp,
            morphSource = source,
        ) {
            shown[0].fastForEach {
                PullDownMenuItem(text = it, onClick = { choose(it) }, modifier = Modifier.heightIn(min = 48.dp))
            }
        }
    }
}

private val MenuPlace = 8.dp
