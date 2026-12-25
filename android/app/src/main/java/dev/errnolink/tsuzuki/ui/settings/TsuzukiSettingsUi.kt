package dev.errnolink.tsuzuki.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.clickable
import androidx.compose.material3.Icon
import dev.errnolink.tsuzuki.designsystem.ToastHostState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.stateDescription
import dev.errnolink.tsuzuki.designsystem.DetentSheet
import dev.errnolink.tsuzuki.designsystem.SheetKind
import dev.errnolink.tsuzuki.designsystem.InsetGroupedList
import dev.errnolink.tsuzuki.designsystem.LargeTitleScaffold
import dev.errnolink.tsuzuki.designsystem.PillButton
import dev.errnolink.tsuzuki.designsystem.PullDownConfirmSheet
import dev.errnolink.tsuzuki.designsystem.TsuzukiCheckMark
import dev.errnolink.tsuzuki.designsystem.TsuzukiIcons
import dev.errnolink.tsuzuki.designsystem.SliderRow
import dev.errnolink.tsuzuki.designsystem.TsuzukiTheme
import dev.errnolink.tsuzuki.designsystem.TsuzukiText
import dev.errnolink.tsuzuki.designsystem.X
import dev.errnolink.tsuzuki.designsystem.rememberGlassContext
import dev.errnolink.tsuzuki.ui.shell.LocalShellGlass
import kotlinx.coroutines.launch

/** Two panes share one line of buttons, so each says its own name above its rows, however large the text is. */
internal val LocalSettingsInPanes = androidx.compose.runtime.compositionLocalOf { false }

@Composable
internal fun settingsLargeTitles(): Boolean = dev.errnolink.tsuzuki.designsystem.largeTitlesEnabled() || LocalSettingsInPanes.current

@Composable
fun SettingsScaffold(
    title: String,
    navigateUp: (() -> Unit)?,
    modifier: Modifier = Modifier,
    state: LazyListState = rememberLazyListState(),
    reselectKey: String? = null,
    toasts: ToastHostState? = null,
    actions: List<dev.errnolink.tsuzuki.ui.shell.ShellTopAction> = emptyList(),
    search: dev.errnolink.tsuzuki.designsystem.TopBarSearch? = null,
    onTitleClick: (() -> Unit)? = null,
    bottomBar: (@Composable () -> Unit)? = null,
    itemSpacing: androidx.compose.ui.unit.Dp = dev.errnolink.tsuzuki.designsystem.TsuzukiSpacing.section,
    /** The width of this list where another pane stands beside it. */
    pane: androidx.compose.ui.unit.Dp? = null,
    content: LazyListScope.() -> Unit,
) {
    val shellGlass = LocalShellGlass.current
    val glassContext = shellGlass ?: rememberGlassContext()
    val largeTitles = settingsLargeTitles()
    val inPanes = LocalSettingsInPanes.current
    val headerSearch = search?.takeIf { it.replacesHeader }
    val collapse = dev.errnolink.tsuzuki.designsystem.rememberLargeTitleCollapse(state, largeTitles)
    val scrolledUnderChrome = remember(state) {
        derivedStateOf {
            dev.errnolink.tsuzuki.ui.shell.scrolledUnder(state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset, 0f)
        }
    }.value
    LaunchedEffect(reselectKey, state) {
        eu.kanade.tachiyomi.ui.home.HomeScreen.reselectEvents.collect { if (it == reselectKey) state.scrollToItem(0) }
    }
    dev.errnolink.tsuzuki.ui.shell.DeclareShellTop(
        title = title,
        glass = glassContext,
        navigateUp = navigateUp,
        actions = actions,
        search = search,
        searchPane = pane,
        onTitleClick = onTitleClick,
        // Two panes have two titles, and the middle of the window belongs to neither of them.
        inlineTitle = { if (inPanes) 0f else if (largeTitles) collapse.value else 1f },
        scrolledUnder = scrolledUnderChrome,
    )
    Box(modifier.fillMaxSize()) {
        LargeTitleScaffold(
            title = title,
            modifier = Modifier.fillMaxSize(),
            state = state,
            glassContext = glassContext,
            largeTitles = largeTitles,
            collapse = collapse,
            bottomBar = bottomBar,
            bottomPadding = if (headerSearch == null) dev.errnolink.tsuzuki.ui.shell.shellBottomPadding() else maxOf(dev.errnolink.tsuzuki.ui.shell.shellBottomPadding(), keyboardHeight()),
            titleAway = { headerSearch?.state?.flown ?: 0f },
            itemSpacing = itemSpacing,
            content = content,
        )
        dev.errnolink.tsuzuki.ui.shell.ShellToasts(
            toasts,
            Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = dev.errnolink.tsuzuki.ui.shell.shellBottomPadding() + 12.dp),
        )
    }
}

/** Where the keyboard ends up, so the page makes room once and not on every frame of its way. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun keyboardHeight(): androidx.compose.ui.unit.Dp = WindowInsets.imeAnimationTarget.asPaddingValues().calculateBottomPadding()

@Composable
fun SettingsIconButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: @Composable () -> Unit,
) {
    dev.errnolink.tsuzuki.designsystem.IconButton(
        label = label,
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        icon = icon,
    )
}

@Composable
fun <T> ChoiceSheet(
    visible: Boolean,
    title: String,
    entries: List<Pair<T, String>>,
    selected: T?,
    onDismissRequest: () -> Unit,
    onSelect: (T) -> Unit,
) {
    DetentSheet(visible = visible, title = title, onDismissRequest = onDismissRequest, kind = SheetKind.Picker) {
        InsetGroupedList {
            entries.forEach { (key, label) ->
                val selected = selected == key
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = dev.errnolink.tsuzuki.designsystem.TsuzukiSpacing.rowMin)
                        .selectable(
                            selected = selected,
                            role = Role.RadioButton,
                        ) {
                            onDismissRequest()
                            onSelect(key)
                        }
                        .semantics {
                            if (selected) stateDescription = CheckStateOn else stateDescription = CheckStateOff
                        }
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TsuzukiText(label, Modifier.weight(1f))
                    if (selected) TsuzukiCheckMark()
                }
            }
        }
    }
}

@Composable
fun MultiChoiceSheet(
    visible: Boolean,
    title: String,
    footer: String? = null,
    doneLabel: String? = null,
    onDone: (() -> Unit)? = null,
    options: List<Triple<String, Boolean, (Boolean) -> Unit>>,
    onDismissRequest: () -> Unit,
) {
    DetentSheet(visible = visible, title = title, onDismissRequest = onDismissRequest, kind = SheetKind.Picker) {
        InsetGroupedList {
            options.forEach { (label, checked, onChange) ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = dev.errnolink.tsuzuki.designsystem.TsuzukiSpacing.rowMin)
                        .toggleable(
                            value = checked,
                            role = Role.Checkbox,
                            onValueChange = { onChange(it) },
                        )
                        .semantics {
                            stateDescription = if (checked) CheckStateOn else CheckStateOff
                        }
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TsuzukiText(label, Modifier.weight(1f))
                    if (checked) TsuzukiCheckMark()
                }
            }
        }
        footer?.let {
            TsuzukiText(
                it,
                Modifier.padding(horizontal = 16.dp),
                TsuzukiTheme.typography.footnote,
                TsuzukiTheme.colors.secondary,
            )
        }
        if (doneLabel != null && onDone != null) {
            PillButton(doneLabel, onDone, modifier = Modifier.fillMaxWidth(), large = true)
        }
    }
}

@Composable
fun TriStateChoiceSheet(
    visible: Boolean,
    title: String,
    message: String? = null,
    doneLabel: String,
    options: List<Triple<String, Int, (Int) -> Unit>>,
    onDismissRequest: () -> Unit,
    onDone: () -> Unit,
) {
    DetentSheet(visible = visible, title = title, onDismissRequest = onDismissRequest, kind = SheetKind.Picker) {
        message?.let {
            TsuzukiText(it, Modifier.padding(horizontal = 16.dp), TsuzukiTheme.typography.footnote, TsuzukiTheme.colors.secondary)
        }
        InsetGroupedList {
            options.forEach { (label, state, onCycle) ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = dev.errnolink.tsuzuki.designsystem.TsuzukiSpacing.rowMin)
                        .clickable(role = Role.Button) { onCycle((state + 1) % 3) }
                        .semantics {
                            stateDescription = when (state) {
                                1 -> "Only these"
                                2 -> "Hidden"
                                else -> "Any"
                            }
                        }
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TsuzukiText(label, Modifier.weight(1f))
                    when (state) {
                        1 -> TsuzukiCheckMark()
                        2 -> Icon(TsuzukiIcons.X, null, Modifier.size(18.dp), tint = TsuzukiTheme.colors.destructive)
                    }
                }
            }
        }
        PillButton(doneLabel, onDone, modifier = Modifier.fillMaxWidth(), large = true)
    }
}

@Composable
fun TextEntrySheet(
    visible: Boolean,
    title: String,
    initialValue: String,
    confirmLabel: String,
    errorText: String?,
    supportsConfirm: (String) -> Boolean,
    onConfirm: suspend (String) -> Boolean,
    onDismissRequest: () -> Unit,
    message: String? = null,
    placeholder: String? = null,
    centered: Boolean = false,
    dismissLabel: String? = null,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardType: KeyboardType = KeyboardType.Text,
) {
    if (!visible) return
    val scope = rememberCoroutineScope()
    var fieldValue by rememberSaveable(visible, stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(initialValue))
    }
    var saving by remember { mutableStateOf(false) }
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }
    DetentSheet(visible = true, title = title, onDismissRequest = onDismissRequest, centered = centered, kind = SheetKind.Picker) {
        message?.let {
            TsuzukiText(
                it,
                Modifier.padding(horizontal = 16.dp),
                TsuzukiTheme.typography.footnote,
                TsuzukiTheme.colors.secondary,
            )
        }
        BaseTextFieldRow(
            value = fieldValue,
            onValueChange = { fieldValue = it },
            modifier = Modifier.focusRequester(focusRequester),
            placeholder = placeholder,
            visualTransformation = visualTransformation,
            keyboardType = keyboardType,
        )
        if (fieldValue.text.isNotEmpty() && errorText != null && !supportsConfirm(fieldValue.text)) {
            TsuzukiText(
                errorText,
                Modifier.padding(horizontal = 16.dp),
                TsuzukiTheme.typography.footnote,
                TsuzukiTheme.colors.destructive,
            )
        }
        Row(
            Modifier.align(if (centered) Alignment.CenterHorizontally else Alignment.End),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (dismissLabel != null) {
                PillButton(dismissLabel, onDismissRequest, prominent = false)
            }
            PillButton(
                confirmLabel,
                enabled = supportsConfirm(fieldValue.text) && !saving,
                onClick = {
                    scope.launch {
                        saving = true
                        if (onConfirm(fieldValue.text)) onDismissRequest()
                        saving = false
                    }
                },
            )
        }
    }
}

@Composable
fun ConfirmSheet(
    visible: Boolean,
    title: String,
    message: String? = null,
    confirmLabel: String,
    destructive: Boolean = false,
    onConfirm: () -> Unit,
    onDismissRequest: () -> Unit,
) {
    PullDownConfirmSheet(
        visible = visible,
        title = title,
        message = message,
        confirmLabel = confirmLabel,
        onConfirm = onConfirm,
        onDismissRequest = onDismissRequest,
        destructive = destructive,
    )
}

@Composable
fun TsuzukiSliderRow(
    title: String,
    value: Int,
    valueString: String,
    range: IntProgression,
    enabled: Boolean,
    onChange: (Int) -> Unit,
) {
    SliderRow(
        title = title,
        value = value,
        valueString = valueString,
        range = range,
        enabled = enabled,
        onChange = onChange,
    )
}
