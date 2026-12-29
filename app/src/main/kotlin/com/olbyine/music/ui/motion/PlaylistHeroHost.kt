/*
 * Modified for Olbyine (R3, 2026-12-29): four-layer playlist shared-element host.
 * Layer 0 tint, Layer 1 opaque rounded panel, Layer 2 final-layout page clipped to the panel,
 * Layer 3 the one continuous flying cover. All values read in graphicsLayer / lambda only.
 */
package com.olbyine.music.ui.motion

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.olbyine.music.ui.UrlImage
import kotlin.math.roundToInt

private class HeroPanelShape : Shape {
    var rect: Rect = Rect.Zero
    var radius: Float = 0f
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        Outline.Rounded(RoundRect(rect, CornerRadius(radius.coerceAtLeast(0f))))
}

/**
 * Four layers, driven by one progress p (0 = card in list, 1 = final page). No layout is animated:
 * the page is always laid out at its final size and only clipped / faded through graphicsLayer.
 */
@Composable
internal fun PlaylistHeroHost(
    spec: PlaylistHeroSpec,
    progress: Float,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    val d = density.density
    val panelShape = remember { HeroPanelShape() }
    val coverShape = remember { HeroPanelShape() }
    val tint = if (IrisSwitches.EXPOSE_COLOR_ENABLED) spec.exposeColor ?: MaterialTheme.colorScheme.background
    else MaterialTheme.colorScheme.background
    BoxWithConstraints(modifier.fillMaxSize()) {
        val host = Rect(0f, 0f, constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat())
        // Layer 1 (with Layer 0 tint painting the same rounded panel so no transparent corners leak).
        Box(
            Modifier.fillMaxSize().graphicsLayer {
                val p = progress.coerceIn(0f, 1f)
                if (p >= HERO_CLIP_EPS) {
                    shape = androidx.compose.ui.graphics.RectangleShape
                    clip = false
                } else {
                    val rect = heroPanelRect(p, spec.cardRect, host)
                    panelShape.rect = rect
                    panelShape.radius = heroPanelCornerPx(p, d)
                    shape = panelShape
                    clip = true
                }
            }.background(tint),
        )
        // Layer 2: final layout, clipped to the same panel; fades in softly instead of showing a top-left crop.
        Box(
            Modifier.fillMaxSize().graphicsLayer {
                val p = progress.coerceIn(0f, 1f)
                if (p >= HERO_CLIP_EPS) {
                    shape = androidx.compose.ui.graphics.RectangleShape
                    clip = false
                } else {
                    val rect = heroPanelRect(p, spec.cardRect, host)
                    panelShape.rect = rect
                    panelShape.radius = heroPanelCornerPx(p, d)
                    shape = panelShape
                    clip = true
                }
                alpha = if (IrisSwitches.PAGE_REVEAL_STAGGER_ENABLED) heroChromeAlpha(p) else if (p > 0f) 1f else 0f
            },
        ) { content() }
        // Layer 3: one real cover from the list card rect to the 112dp header rect.
        if (spec.coverUrl != null && spec.coverRect.width > 0f) {
            val baseW = spec.coverRect.width
            val baseH = spec.coverRect.height
            val target = spec.targetCoverRect ?: Rect(
                spec.cardRect.left + 24f * d,
                spec.cardRect.top + 64f * d,
                spec.cardRect.left + 24f * d + HERO_PAGE_COVER_DP * d,
                spec.cardRect.top + 64f * d + HERO_PAGE_COVER_DP * d,
            )
            Box(
                Modifier
                    .size(with(density) { baseW.toDp() }, with(density) { baseH.toDp() })
                    .graphicsLayer {
                        val p = progress.coerceIn(0f, 1f)
                        if (heroCoverFullyHandedOff(p)) {
                            alpha = 0f
                            return@graphicsLayer
                        }
                        val rect = lerpRect(spec.coverRect, target, p)
                        translationX = rect.left
                        translationY = rect.top
                        scaleX = rect.width / baseW
                        scaleY = rect.height / baseH
                        val r = heroCoverCornerPx(p, d) / (rect.width / baseW).coerceAtLeast(0.01f)
                        coverShape.rect = Rect(0f, 0f, baseW, baseH)
                        coverShape.radius = r
                        shape = coverShape
                        clip = true
                        alpha = heroCoverAlpha(p)
                    },
            ) {
                UrlImage(spec.coverUrl, Modifier.fillMaxSize())
            }
        }
    }
}