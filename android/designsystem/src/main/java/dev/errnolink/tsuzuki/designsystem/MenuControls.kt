package dev.errnolink.tsuzuki.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/* Controls that stand in a row of a menu and leave it open: a value between minus and plus, a value
   to press, a round button. What a finger can hit is 48 dp; the grey behind it is lower. */

private val ControlRowHeight = 48.dp
private val ControlTouch = 48.dp
private val PillHeight = 34.dp

/** How far the touch area of a control reaches past the grey it stands on. */
private val PillOutreach = 14.dp
private val RowEdge = 16.dp

@Composable
private fun controlFill(): Color = TsuzukiTheme.colors.text.copy(alpha = if (TsuzukiTheme.colors.isDark) 0.10f else 0.06f)

/** Parts two groups of a menu, from edge to edge. It is drawn in the text's colour, which shows on dark glass too. */
@Composable
fun MenuLine(modifier: Modifier = Modifier) {
    Box(modifier.padding(vertical = 6.dp).fillMaxWidth().height(TsuzukiSpacing.hairline).background(TsuzukiTheme.colors.text.copy(alpha = 0.14f)))
}

/**
 * A row that is no choice itself. A finger that slides over it chooses nothing, neither here nor in
 * the row beside it.
 */
private fun Modifier.menuControlRow(): Modifier = composed {
    val session = LocalMenuDragSession.current ?: return@composed Modifier
    val group = LocalMenuGroup.current
    val key = remember { Any() }
    DisposableEffect(session, key) { onDispose { session.rows.remove(key) } }
    onGloballyPositioned { session.rows[key] = MenuDragRow(it, enabled = true, group = group, submenu = false, onClick = {}) }
        .pointerInput(session) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Final)
                session.release()
            }
        }
}

/** [label] at the start and a control at the end. The control brings its own touch area up to the edge of the menu. */
@Composable
fun MenuControlRow(label: String, modifier: Modifier = Modifier, control: @Composable RowScope.() -> Unit) {
    Row(
        modifier.fillMaxWidth().heightIn(min = ControlRowHeight).menuControlRow().padding(start = RowEdge, end = RowEdge - PillOutreach),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TsuzukiText(label, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        control()
    }
}

/** What belongs to the whole menu: what it is about and its round buttons. */
@Composable
fun MenuHeaderRow(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Row(modifier.fillMaxWidth().heightIn(min = ControlRowHeight).menuControlRow(), verticalAlignment = Alignment.CenterVertically, content = content)
}

/** A round button of 34 dp in a touch area of 48 dp; without [filled] only its sign. */
@Composable
fun MenuRoundButton(icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, filled: Boolean = true) {
    Box(
        modifier.size(ControlTouch).clip(CircleShape).clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(PillHeight).then(if (filled) Modifier.background(controlFill(), CircleShape) else Modifier), contentAlignment = Alignment.Center) {
            TsuzukiIcon(icon, null, Modifier.size(20.dp), tint = TsuzukiTheme.colors.text)
        }
    }
}

/** A value to press, on a small grey pill. [quiet] while there is none yet. */
@Composable
fun MenuValueButton(value: String, onClick: () -> Unit, label: String, modifier: Modifier = Modifier, quiet: Boolean = false) {
    val fill = controlFill()
    Box(
        modifier
            .heightIn(min = ControlTouch)
            .padding(end = PillOutreach)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = "$label, $value" }
            .drawBehind { drawPill(fill, 0f) }
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        TsuzukiText(value, color = if (quiet) TsuzukiTheme.colors.secondary else TsuzukiTheme.colors.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

private fun DrawScope.drawPill(color: Color, inset: Float) {
    // Large text makes the pill grow with it.
    val height = maxOf(PillHeight.toPx(), size.height - (ControlTouch - PillHeight).toPx())
    drawRoundRect(
        color,
        topLeft = Offset(inset, (size.height - height) / 2f),
        size = Size(size.width - 2f * inset, height),
        cornerRadius = CornerRadius(height / 2f),
    )
}

/** What may be typed into a [MenuStepper]. [accepts] says whether a text is a value; [take] is called with one that is. */
class MenuTyping(val keyboard: KeyboardType, val accepts: (String) -> Boolean, val take: (String) -> Unit)

/**
 * Minus, a value and plus on one small grey pill. Held, a sign repeats and gets faster. A press on the
 * value opens it for typing where [typing] allows that; what is no value is red and is not taken.
 * [fieldModifier] belongs to the field while something is typed.
 */
@Composable
fun MenuStepper(
    value: String,
    label: String,
    canStep: (Int) -> Boolean,
    onStep: (Int) -> Unit,
    modifier: Modifier = Modifier,
    /** What a screen reader says for [value]. */
    spoken: String = value,
    /** What stands in the field when typing starts. */
    typed: String = value,
    typing: MenuTyping? = null,
    fieldModifier: Modifier = Modifier,
) {
    val fill = controlFill()
    val labels = LocalTsuzukiComponentLabels.current
    var field by remember { mutableStateOf<TextFieldValue?>(null) }
    val latestTyping by rememberUpdatedState(typing)
    fun finish() {
        val text = field?.text ?: return
        field = null
        latestTyping?.let { if (it.accepts(text)) it.take(text) }
    }
    // A menu that closes, or turns to something else, takes what was typed.
    DisposableEffect(Unit) { onDispose { finish() } }
    fun step(direction: Int) {
        finish()
        onStep(direction)
    }
    Row(modifier.drawBehind { drawPill(fill, PillOutreach.toPx()) }, verticalAlignment = Alignment.CenterVertically) {
        StepperSign(MenuSymbols.Remove, labels.decreaseItem(label), leading = true, enabled = canStep(-1)) { step(-1) }
        val text = field
        Box(Modifier.heightIn(min = ControlTouch).defaultMinSize(minWidth = 44.dp), contentAlignment = Alignment.Center) {
            if (text == null) {
                Box(
                    Modifier
                        .heightIn(min = ControlTouch)
                        .defaultMinSize(minWidth = 44.dp)
                        .then(
                            if (typing != null) {
                                Modifier.clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, role = Role.Button) {
                                    field = TextFieldValue(typed, TextRange(0, typed.length))
                                }
                            } else {
                                Modifier
                            },
                        )
                        .semantics(mergeDescendants = true) {
                            contentDescription = label
                            stateDescription = spoken
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    TsuzukiText(value, maxLines = 1)
                }
            } else {
                StepperField(
                    value = text,
                    wrong = text.text.isNotEmpty() && typing?.accepts?.invoke(text.text) == false,
                    keyboard = typing?.keyboard ?: KeyboardType.Number,
                    label = label,
                    onValueChange = { field = it },
                    onDone = ::finish,
                    modifier = fieldModifier,
                )
            }
        }
        StepperSign(MenuSymbols.Add, labels.increaseItem(label), leading = false, enabled = canStep(1)) { step(1) }
    }
}

@Composable
private fun StepperField(
    value: TextFieldValue,
    wrong: Boolean,
    keyboard: KeyboardType,
    label: String,
    onValueChange: (TextFieldValue) -> Unit,
    onDone: () -> Unit,
    modifier: Modifier,
) {
    val colors = TsuzukiTheme.colors
    val focus = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { focus.requestFocus() }
    BasicTextField(
        value = value,
        onValueChange = { if (it.text.length <= 6 && '\n' !in it.text) onValueChange(it) },
        modifier = modifier
            .width(with(LocalDensity.current) { 44.sp.toDp() })
            .focusRequester(focus)
            .onFocusChanged {
                if (focused && !it.isFocused) onDone()
                focused = it.isFocused
            }
            .semantics { contentDescription = label },
        textStyle = TsuzukiTheme.typography.body.copy(color = if (wrong) colors.destructive else colors.text, textAlign = TextAlign.Center),
        cursorBrush = SolidColor(colors.accent),
        keyboardOptions = KeyboardOptions(keyboardType = keyboard, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { onDone() }),
        singleLine = true,
    )
}

@Composable
private fun StepperSign(icon: ImageVector, label: String, leading: Boolean, enabled: Boolean, onStep: () -> Unit) {
    val haptics = TsuzukiTheme.haptics
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val step by rememberUpdatedState(onStep)
    val can by rememberUpdatedState(enabled)
    // Lifting a finger that held the sign adds no step of its own.
    val held = remember { booleanArrayOf(false) }
    LaunchedEffect(pressed) {
        if (!pressed) return@LaunchedEffect
        held[0] = false
        delay(StepperHoldMs)
        var n = 1
        while (isActive && can) {
            held[0] = true
            haptics.select()
            step()
            delay(stepperRepeatIntervalMs(n++).toLong())
        }
    }
    val tint = TsuzukiTheme.colors.secondary
    Box(
        Modifier
            .width(ControlTouch)
            .height(ControlTouch)
            .clickable(interactionSource = interaction, indication = null, enabled = enabled, role = Role.Button) {
                if (!held[0]) {
                    haptics.select()
                    step()
                }
                held[0] = false
            }
            .semantics { contentDescription = label }
            .padding(start = if (leading) PillOutreach else 0.dp, end = if (leading) 0.dp else PillOutreach),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(30.dp).clip(CircleShape).background(if (pressed) controlFill() else Color.Transparent), contentAlignment = Alignment.Center) {
            TsuzukiIcon(icon, null, Modifier.size(18.dp), tint = if (enabled) tint else tint.copy(alpha = 0.35f))
        }
    }
}
