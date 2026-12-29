/*
 * Modified for Olbyine (R3, 2026-12-29): four-layer playlist shared-element host.
 * Layer 0 tint, Layer 1 opaque rounded panel, Layer 2 final-layout page clipped to the panel,
 * Layer 3 the one continuous flying cover. All values read in graphicsLayer / lambda only.
 *
 * Fixed for Olbyine (R3-FIX, 2026-12-29):
 *   - Layer 2 never fades the whole page: the page is visible from the first frame inside the
 *     growing panel. Only header chrome / rows / the 112dp cover use staggered reveals.
 *   - Layer 3 reads the real measured 112dp header anchor instead of a card-relative fallback;
 *     the cover lands exactly on the real header cover, so handing off at p>=.9995 cannot jump.
 *   - progress is a lambda read inside graphicsLayer, so frame updates never recompose the page
 *     subtree and no layer can observe a stale progress value.
 */
package com.olbyine.music.ui.motion

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.olbyine.music.ui.UrlImage

private class HeroPanelShape : Shape {
    var rect: Rect = Rect.Zero
    var radius: Float = 0f
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        Outline.Rounded(RoundRect(rect, CornerRadius(radius.coerceAtLeast(0f))))
}

/** Hero progress for the page inside Layer 2; null outside a hero host (standalone pages). */
internal val LocalHeroProgress = staticCompositionLocalOf<(() -> Float)?> { null }

/** Header chrome (back / multi-select / title / action rows / search) reveal. */
@Composable
internal fun Modifier.heroChromeReveal(riseDp: Float = 6f): Modifier {
    val progress = LocalHeroProgress.current ?: return this
    val density = LocalDensity.current.density
    return this.graphicsLayer {
        val p = progress().coerceIn(0f, 1f)
        val a = heroChromeAlpha(p)
        alpha = a
        translationY = (1f - a) * riseDp * density
    }
}

/** First-screen song rows stagger; index >= 8 uses row 8's timing and no extra layer. */
@Composable
internal fun Modifier.heroRowReveal(index: Int): Modifier {
    if (index > 8) return this
    val progress = LocalHeroProgress.current ?: return this
    val density = LocalDensity.current.density
    return this.graphicsLayer {
        val p = progress().coerceIn(0f, 1f)
        alpha = heroRowAlpha(p, index)
        translationY = heroRowTranslationY(p, index, density)
    }
}

/** The real 112dp header cover fades in only during the final cover handoff (p .86..1). */
@Composable
internal fun Modifier.heroCoverReveal(): Modifier {
    val progress = LocalHeroProgress.current ?: return this
    return this.graphicsLayer {
        val p = progress().coerceIn(0f, 1f)
        alpha = heroHandoff(p)
    }
}

@Composable
internal fun PlaylistHeroHost(
    spec: PlaylistHeroSpec,
    progress: () -> Float,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    val d = density.density
    val panelShapeBg = remember { HeroPanelShape() }
    val panelShapeContent = remember { HeroPanelShape() }
    val coverShape = remember { HeroPanelShape() }
    val sampledTint = rememberExposeColor("playlist-${spec.playlistId}", spec.coverUrl)
    val tint = if (IrisSwitches.EXPOSE_COLOR_ENABLED) spec.exposeColor ?: sampledTint
    else MaterialTheme.colorScheme.background
    val anchors = LocalCoverAnchors.current
    var hostOrigin by remember { mutableStateOf(Offset.Zero) }
    BoxWithConstraints(
        modifier.fillMaxSize().onGloballyPositioned { hostOrigin = it.positionInRoot() },
    ) {
        val host = Rect(0f, 0f, constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat())
        val ox = hostOrigin.x
        val oy = hostOrigin.y
        val card = spec.cardRect.translate(-ox, -oy)
        val coverOrigin = spec.coverRect.translate(-ox, -oy)
        val pageRoot = remember { HeroPageRootHolder() }
        // R3-FIX3：锚点优先取页面局部坐标（不含外层缩放/平移），飞行封面目标按当前面板缩放实时换算；
        // 没有局部锚点时回退到页面坐标里的 20dp/84dp 位置，首帧前亦不会漂移。
        val fallbackTarget = Rect(
            host.left + 20f * d,
            host.top + 84f * d,
            host.left + (20f + HERO_PAGE_COVER_DP) * d,
            host.top + (84f + HERO_PAGE_COVER_DP) * d,
        )
        val targetLocal = anchors?.heroHeader
            ?: spec.targetCoverRect?.translate(-ox, -oy)
            ?: fallbackTarget
        // Layer 1 (with Layer 0 tint painting the same rounded panel so no transparent corners leak).
        Box(
            Modifier.fillMaxSize().graphicsLayer {
                val p = progress().coerceIn(0f, 1f)
                if (p >= HERO_CLIP_EPS) {
                    alpha = 0f
                    shape = androidx.compose.ui.graphics.RectangleShape
                    clip = false
                } else {
                    alpha = 1f
                    val rect = heroPanelRect(p, card, host)
                    panelShapeBg.rect = rect
                    panelShapeBg.radius = heroPanelCornerPx(p, d)
                    shape = panelShapeBg
                    clip = true
                }
            }.background(tint),
        )
        // Layer 2: final layout scaled to the growing panel. Outer layer clips in host coords;
        // inner layer scales/translates the whole page so nothing is cropped at intermediate p.
        // No whole-page alpha: individual elements use LocalHeroProgress reveals.
        CompositionLocalProvider(LocalHeroProgress provides progress, LocalHeroPageRoot provides pageRoot) {
            Box(
                Modifier.fillMaxSize().graphicsLayer {
                    val p = progress().coerceIn(0f, 1f)
                    if (p >= HERO_CLIP_EPS) {
                        shape = androidx.compose.ui.graphics.RectangleShape
                        clip = false
                    } else {
                        val rect = heroPanelRect(p, card, host)
                        panelShapeContent.rect = rect
                        panelShapeContent.radius = heroPanelCornerPx(p, d)
                        shape = panelShapeContent
                        clip = true
                    }
                    alpha = 1f
                },
            ) {
                Box(
                    Modifier.fillMaxSize()
                        .onGloballyPositioned { pageRoot.attach(it) }
                        .graphicsLayer {
                            val p = progress().coerceIn(0f, 1f)
                            if (p < HERO_CLIP_EPS) {
                                val rect = heroPanelRect(p, card, host)
                                val s = heroContentScale(rect, host)
                                transformOrigin = TransformOrigin(0f, 0f)
                                scaleX = s
                                scaleY = s
                                translationX = rect.left
                                translationY = rect.top
                            }
                        },
                ) { content() }
            }
        }
        // Layer 3: one real cover from the list card rect to the measured 112dp header rect.
        if (spec.coverUrl != null && coverOrigin.width > 0f) {
            val baseW = coverOrigin.width
            val baseH = coverOrigin.height
            Box(
                Modifier
                    .size(with(density) { baseW.toDp() }, with(density) { baseH.toDp() })
                    .graphicsLayer {
                        val p = progress().coerceIn(0f, 1f)
                        if (heroCoverFullyHandedOff(p)) {
                            alpha = 0f
                            return@graphicsLayer
                        }
                        // R3-FIX3：p<.86 从原卡封面飞到“缩放后的页面封面位置”；p>=.86 精确锁在
                        // 缩放后的页头封面矩形上，与 heroCoverReveal 的页面封面同点渐变交接。
                        val panel = heroPanelRect(p, card, host)
                        val targetNow = heroScaledCoverRect(panel, targetLocal, host)
                        val travel = smoothstep((p / SHEET_HANDOFF_START).coerceIn(0f, 1f))
                        val rect = lerpRect(coverOrigin, targetNow, travel)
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