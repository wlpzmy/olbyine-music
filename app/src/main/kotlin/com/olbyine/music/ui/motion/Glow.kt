/*
 * Copyright 2026 Markus-Q (ColorOS-17-Jetpack-Compose)
 * Upstream: https://github.com/Markus-Q/ColorOS-17-Jetpack-Compose
 *           iris-effects/src/main/kotlin/dev/irisui/effects/Glow.kt
 *           @ commit 6eecaf8bdd7280ece47381d2567bba535feff734
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 *
 * Modified for Olbyine (R3, 2026-12-29):
 *   - package renamed to com.olbyine.music.ui.motion; only touchGlow is ported;
 *   - persistent-glow/soft shadow are intentionally not ported (0 always-on glow);
 *   - TOUCH_GLOW_ENABLED / LocalReduceMotion gate.
 */
package com.olbyine.music.ui.motion

import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/**
 * Soft light that follows the finger inside the element and fades out after release.
 * Apply `clip(shape)` before this modifier; it only observes touches and never consumes them.
 */
@Composable
internal fun Modifier.touchGlow(
    strength: Float = TOUCH_GLOW_STRENGTH,
    radius: Dp = TOUCH_GLOW_RADIUS_DP.dp,
    enabled: Boolean = IrisSwitches.TOUCH_GLOW_ENABLED,
): Modifier {
    val alpha = remember { Animatable(0f) }
    var position by remember { mutableStateOf(Offset.Unspecified) }
    val scope = rememberCoroutineScope()
    if (!enabled) return this
    return this
        .pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull() ?: continue
                    if (change.pressed) {
                        position = change.position
                        if (alpha.targetValue != 1f) scope.launch { alpha.animateTo(1f, tween(110)) }
                    } else if (alpha.targetValue != 0f) {
                        scope.launch { alpha.animateTo(0f, tween(480)) }
                    }
                }
            }
        }
        .drawWithContent {
            drawContent()
            val a = alpha.value
            if (a > 0f && position != Offset.Unspecified) {
                val r = radius.toPx()
                fun light(peak: Float, mode: BlendMode) = drawCircle(
                    brush = Brush.radialGradient(
                        0f to Color.White.copy(alpha = peak),
                        0.25f to Color.White.copy(alpha = peak * 0.815f),
                        0.5f to Color.White.copy(alpha = peak * 0.45f),
                        0.7f to Color.White.copy(alpha = peak * 0.21f),
                        1f to Color.Transparent,
                        center = position,
                        radius = r,
                    ),
                    radius = r,
                    center = position,
                    blendMode = mode,
                )
                if (Build.VERSION.SDK_INT >= 29) {
                    light((strength * 2.4f * a).coerceAtMost(1f), BlendMode.Overlay)
                    light(strength * 0.5f * a, BlendMode.SrcOver)
                } else {
                    light(strength * a, BlendMode.SrcOver)
                }
            }
        }
}