/*
 * Modified for Olbyine (R3, 2026-12-29): Iris-style flat press highlight, dark 20% white / light 12% black,
 * 300ms in / 210ms out, no scale and no haptics. Ported from the TouchMotion/Indication behaviour described in
 * ColorOS-17-Jetpack-Compose @ 6eecaf8 (Apache-2.0).
 */
package com.olbyine.music.ui.motion

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.semantics.Role
import kotlinx.coroutines.launch

internal const val IRIS_ROW_PRESS_OVERLAY_ALPHA_DARK = 0.20f
internal const val IRIS_ROW_PRESS_OVERLAY_ALPHA_LIGHT = 0.12f
internal const val IRIS_HIGHLIGHT_IN_MS = 300
internal const val IRIS_HIGHLIGHT_OUT_MS = 210

internal class IrisIndication(private val overlay: Color) : androidx.compose.foundation.IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode =
        IrisIndicationNode(interactionSource, overlay)

    override fun equals(other: Any?): Boolean = other is IrisIndication && other.overlay == overlay
    override fun hashCode(): Int = overlay.hashCode() * 31 + 73
}

private class IrisIndicationNode(
    private val source: InteractionSource,
    private val overlay: Color,
) : Modifier.Node(), DrawModifierNode {
    private val progress = Animatable(0f)

    override fun onAttach() {
        coroutineScope.launch {
            source.interactions.collect { interaction ->
                when (interaction) {
                    is PressInteraction.Press -> progress.animateTo(1f, tween(IRIS_HIGHLIGHT_IN_MS))
                    is PressInteraction.Release, is PressInteraction.Cancel ->
                        progress.animateTo(0f, tween(IRIS_HIGHLIGHT_OUT_MS))
                }
            }
        }
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        val p = progress.value
        if (p > 0.001f) drawRect(overlay.copy(alpha = overlay.alpha * p.coerceIn(0f, 1f)))
    }
}

@Composable
internal fun Modifier.irisClickable(
    enabled: Boolean = true,
    onClickLabel: String? = null,
    role: Role? = Role.Button,
    onClick: () -> Unit,
): Modifier = composed {
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val overlay = if (dark) Color.White.copy(alpha = IRIS_ROW_PRESS_OVERLAY_ALPHA_DARK)
    else Color.Black.copy(alpha = IRIS_ROW_PRESS_OVERLAY_ALPHA_LIGHT)
    val indication = remember(overlay) { IrisIndication(overlay) }
    this.clickable(
        interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
        indication = if (IrisSwitches.TOUCH_MOTION_ENABLED) indication else LocalIndication.current,
        enabled = enabled,
        onClickLabel = onClickLabel,
        role = role,
        onClick = onClick,
    )
}