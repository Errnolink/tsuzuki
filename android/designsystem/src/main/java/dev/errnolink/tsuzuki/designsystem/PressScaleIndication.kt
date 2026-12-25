package dev.errnolink.tsuzuki.designsystem

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.tween
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.HoverInteraction
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.invalidateDraw
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

internal data class PressScaleIndication(
    val motion: TsuzukiMotion,
    val cover: Boolean = false,
    /** The tint under the mouse. */
    val hover: Color? = null,
) : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode = PressNode(interactionSource, motion, cover, hover)
}

@Composable
fun Modifier.pressScale(interactionSource: InteractionSource): Modifier {
    val motion = LocalTsuzukiMotion.current
    val hover = hoverColor()
    return indication(interactionSource, remember(motion, hover) { PressScaleIndication(motion, hover = hover) })
}

@Composable
internal fun hoverColor(): Color = LocalTsuzukiColors.current.text

internal const val PressInMs = 70L

@Composable
internal fun rememberPressFraction(
    interactionSource: InteractionSource,
    pressIn: FiniteAnimationSpec<Float>,
    release: FiniteAnimationSpec<Float>,
): State<Float> {
    val fraction = remember { Animatable(0f) }
    var pressed by remember { mutableStateOf(false) }
    LaunchedEffect(interactionSource) {
        interactionSource.interactions.collect { interaction ->
            when (interaction) {
                is PressInteraction.Press -> pressed = true
                is PressInteraction.Release, is PressInteraction.Cancel -> pressed = false
            }
        }
    }
    LaunchedEffect(pressed) {
        if (pressed) fraction.animateTo(1f, pressIn) else fraction.animateTo(0f, release)
    }
    return remember { derivedStateOf { fraction.value } }
}

private class PressNode(
    private val source: InteractionSource,
    private val motion: TsuzukiMotion,
    private val cover: Boolean,
    private val hover: Color?,
) : Modifier.Node(), DrawModifierNode {
    private val scale = Animatable(1f)
    private var pressed = false
    private var hovers = 0

    override fun onAttach() {
        hovers = 0
        if (hover != null) {
            coroutineScope.launch {
                source.interactions.collect {
                    when (it) {
                        is HoverInteraction.Enter -> hovers++
                        is HoverInteraction.Exit -> hovers--
                        else -> return@collect
                    }
                    invalidateDraw()
                }
            }
        }
        coroutineScope.launch {
            val presses = mutableSetOf<PressInteraction.Press>()
            source.interactions.map { interaction ->
                when (interaction) {
                    is PressInteraction.Press -> presses.add(interaction)
                    is PressInteraction.Release -> presses.remove(interaction.press)
                    is PressInteraction.Cancel -> presses.remove(interaction.press)
                }
                presses.isNotEmpty()
            }.distinctUntilChanged().collectLatest { isPressed ->
                pressed = isPressed
                invalidateDraw()
                if (motion.reduced) {
                    scale.snapTo(1f)
                } else if (isPressed) {
                    scale.animateTo(
                        if (cover) motion.coverPressScale else motion.pressScale,
                        tween(if (cover) motion.coverPressMillis else motion.pressMillis),
                    )
                } else if (cover) {
                    scale.animateTo(1f, tween(motion.coverReleaseMillis))
                } else {
                    scale.animateTo(1f, KasaneSprings.press<Float>())
                }
            }
        }
    }

    override fun ContentDrawScope.draw() {
        if (pressed && motion.reduced) {
            // The tint lands only on pixels the control drew (SrcAtop in its own layer), so it
            // keeps the control's shape instead of a grey rectangle over rounded corners.
            drawContext.canvas.saveLayer(Rect(Offset.Zero, size), Paint())
            drawContent()
            drawRect(Color.Gray.copy(alpha = 0.16f), blendMode = BlendMode.SrcAtop)
            drawContext.canvas.restore()
            return
        }
        scale(scale.value.coerceAtMost(1f)) {
            this@draw.drawContent()
            if (hover != null && hovers > 0) this@draw.drawHover(hover)
        }
    }
}
