package dev.errnolink.tsuzuki.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp

/**
 * Kasane's connected button group (`components/button.css` group rules), in place of segmented buttons:
 * 2 dp gaps, inner corners that tighten while held, and a selected item that rounds out into a full
 * pill; the shape is the feedback, not the size. Single or multi select via each item's `selected`.
 * Buttons that do something, and widen under the finger, are an [ActionGroup].
 */

/**
 * Corner radii [topStart, topEnd, bottomEnd, bottomStart] of a connected-group item: the outer ends
 * stay full, the inner corners tighten while held, and a selected item rounds into a full pill.
 */
internal fun connectedGroupRadii(
    index: Int,
    count: Int,
    height: Dp,
    selected: Boolean,
    pressFraction: Float,
    inner: Dp = 8.dp,
    innerPressed: Dp = 4.dp,
): List<Dp> {
    val capsule = height / 2
    if (count <= 1 || index < 0 || index >= count) return listOf(capsule, capsule, capsule, capsule)
    if (selected) return listOf(capsule, capsule, capsule, capsule)
    val innerRadius = lerp(inner, innerPressed, pressFraction.coerceIn(0f, 1f))
    return when {
        index == 0 -> listOf(capsule, innerRadius, innerRadius, capsule)
        index == count - 1 -> listOf(innerRadius, capsule, capsule, innerRadius)
        else -> listOf(innerRadius, innerRadius, innerRadius, innerRadius)
    }
}

fun buttonGroupContentColor(selected: Boolean?, colors: TsuzukiColors): Color =
    if (selected == true) colors.onAccent else colors.text

private class ButtonItemSpec(
    val onClick: () -> Unit,
    val modifier: Modifier,
    val enabled: Boolean,
    val selected: Boolean?,
    val content: @Composable RowScope.() -> Unit,
)

interface ButtonGroupScope {
    /**
     * One item. Pass [selected] to make it a toggle: the group then reports selection semantics and
     * draws it as the rounded-out pill.
     */
    fun item(
        onClick: () -> Unit,
        modifier: Modifier = Modifier,
        enabled: Boolean = true,
        selected: Boolean? = null,
        content: @Composable RowScope.() -> Unit,
    )
}

@Composable
fun ButtonGroup(
    modifier: Modifier = Modifier,
    /** Items share the row equally. */
    fill: Boolean = false,
    height: Dp = 40.dp,
    content: ButtonGroupScope.() -> Unit,
) {
    val scope = remember { ButtonGroupScopeImpl() }
    scope.items.clear()
    content(scope)
    val reduced = TsuzukiTheme.motion.reduced
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        scope.items.forEachIndexed { index, spec -> ConnectedItem(index, scope.items.size, height, fill, reduced, spec) }
    }
}

@Composable
private fun RowScope.ConnectedItem(
    index: Int,
    count: Int,
    height: Dp,
    fill: Boolean,
    reduced: Boolean,
    spec: ButtonItemSpec,
) {
    val colors = TsuzukiTheme.colors
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val press by rememberPressFraction(
        interaction,
        pressIn = KasaneSprings.fastSpatial(reduced),
        release = KasaneSprings.fastSpatial(reduced),
    )
    val toggled = spec.selected == true
    val radii = connectedGroupRadii(index, count, height, toggled, press)
    val shape = RoundedCornerShape(radii[0], radii[1], radii[2], radii[3])
    val contentColor = buttonGroupContentColor(spec.selected, colors)
    val fill0 = if (toggled) colors.accent else colors.text.copy(alpha = if (colors.isDark) 0.10f else 0.06f)
    val itemModifier = if (fill) Modifier.weight(1f) else Modifier
    Box(
        itemModifier
            .height(height)
            .then(spec.modifier)
            .clip(shape)
            .background(fill0, shape)
            .then(
                when {
                    spec.selected != null -> Modifier.toggleable(
                        value = toggled,
                        enabled = spec.enabled,
                        role = Role.Checkbox,
                        onValueChange = { spec.onClick() },
                        interactionSource = interaction,
                        indication = null,
                    )
                    else -> Modifier.clickable(
                        interactionSource = interaction,
                        indication = null,
                        enabled = spec.enabled,
                        role = Role.Button,
                        onClick = spec.onClick,
                    )
                },
            )
            .then(if (spec.selected != null) Modifier.semantics { selected = toggled } else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        if (pressed) {
            Box(Modifier.matchParentSize().alpha(0.12f).background(contentColor))
        }
        CompositionLocalProvider(
            LocalTsuzukiContentColor provides contentColor,
        ) {
            Row(Modifier.padding(horizontal = if (fill) 8.dp else 0.dp), content = spec.content)
        }
    }
}

private class ButtonGroupScopeImpl : ButtonGroupScope {
    val items = mutableListOf<ButtonItemSpec>()

    override fun item(
        onClick: () -> Unit,
        modifier: Modifier,
        enabled: Boolean,
        selected: Boolean?,
        content: @Composable RowScope.() -> Unit,
    ) {
        items += ButtonItemSpec(onClick, modifier, enabled, selected, content)
    }
}
