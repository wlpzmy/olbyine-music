/*
 * Modified for Olbyine (R3, 2026-12-29): playlist shared-element host.
 *
 * R3-FIX14, 2026-12-30: 网易云与洛雪共用这一条 Hero 时间线；移除了 opaqueFirstFrame / integratedCover
 * 两个宿主私有开关，整页 alpha、飞行封面、页头封面交接、chrome/行 stagger 全端完全一致。
 *
 * Fixed for Olbyine (R3-FIX4, 2026-12-29):
 *   - Removed the outer page-frame transition completely: no Layer 0 tint, no Layer 1 opaque
 *     rounded panel and no Layer 2 clipped/scaled full-page panel. The recording showed that
 *     growing/shrinking the entire page frame wobbles and overlaps on device.
 *   - The final page is always full-screen and only fades in via heroPageAlpha; its elements
 *     keep the staggered chrome/row reveals.
 *   - Layer 3 is the one continuous flying cover from the list card rect to the measured 112dp
 *     header cover, handing off at p .86..1 on the exact same rect.
 *   - progress is a lambda read inside graphicsLayer, so frame updates never recompose the page
 *     subtree and no layer can observe a stale progress value.
 */
package com.olbyine.music.ui.motion

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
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
import com.olbyine.music.ui.heroPageBackdropSurface

private class HeroCoverShape : Shape {
    var rect: Rect = Rect.Zero
    var radius: Float = 0f
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        Outline.Rounded(RoundRect(rect, CornerRadius(radius.coerceAtLeast(0f))))
}

/** Hero progress for the full-screen page; null outside a hero host (standalone pages). */
internal val LocalHeroProgress = staticCompositionLocalOf<(() -> Float)?> { null }

/**
 * R3-FIX15：当前 Hero 转场正在飞行的 playlistId（由 PageStack 根据活动 entry 派生，只在进出转场时变化一次）。
 * 源列表里匹配这个 id 的卡片封面在转场期间不绘制，避免“源卡原封面 + 飞行封面”同帧双封面。
 */
internal val LocalHeroSourceKey = staticCompositionLocalOf<String?> { null }

/** 源卡片封面二值隐藏：只在整个 Hero 转场期间（p<0.9995 或收起未落定）隐藏匹配 id 的那一张封面。 */
@Composable
internal fun Modifier.heroSourceCover(key: String): Modifier {
    if (key.isEmpty() || LocalHeroSourceKey.current != key) return this
    return this.graphicsLayer { alpha = 0f }
}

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
        alpha = heroHeaderCoverAlpha(p)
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
    val coverShape = remember { HeroCoverShape() }
    val anchors = LocalCoverAnchors.current
    var hostOrigin by remember { mutableStateOf(Offset.Zero) }
    BoxWithConstraints(
        modifier.fillMaxSize().onGloballyPositioned { hostOrigin = it.positionInRoot() },
    ) {
        val ox = hostOrigin.x
        val oy = hostOrigin.y
        val coverOrigin = spec.coverRect.translate(-ox, -oy)
        val pageRoot = remember { HeroPageRootHolder() }
        // R3-FIX4：整页不裁剪、不缩放；锚点取页面局部坐标。没有局部锚点时回退到 20dp/84dp。
        val fallbackTarget = Rect(
            20f * d,
            84f * d,
            (20f + HERO_PAGE_COVER_DP) * d,
            (84f + HERO_PAGE_COVER_DP) * d,
        )
        val targetLocal = anchors?.heroHeader
            ?: spec.targetCoverRect?.translate(-ox, -oy)
            ?: fallbackTarget
        // R3-FIX16：无论网易云还是洛雪，整页/封面/行标题都走同一套 PlaylistHeroHost 时间线；
        // 页底玻璃背景拆成独立层（在提供 LocalHeroProgress 之前创建，保证不被 pageSurface 抑制），
        // 背景按 heroPageBackdropAlpha 在 .08 内铺满；内容层再按 heroPageAlpha(.55) 平滑淡入。
        // 这样首帧源网格就被同源玻璃底压住，不会出现“整页半透明把网格文字叠进来”的重影；
        // 页底又保持真实玻璃壁纸（不回退 R3-FIX9 白屏修复）。
        val heroBackdrop = Modifier.fillMaxSize().heroPageBackdropSurface()
        CompositionLocalProvider(
            LocalHeroProgress provides progress,
            LocalHeroPageRoot provides pageRoot,
        ) {
            Box(
                heroBackdrop.graphicsLayer {
                    val p = progress().coerceIn(0f, 1f)
                    alpha = heroPageBackdropAlpha(p)
                },
            )
            Box(
                Modifier.fillMaxSize()
                    .onGloballyPositioned { pageRoot.attach(it) }
                    .graphicsLayer {
                        val p = progress().coerceIn(0f, 1f)
                        alpha = heroPageAlpha(p)
                    },
            ) { content() }
        }
        // 只保留“封面图标运动”：一个真实封面从列表卡片矩形飞到实测的 112dp 页头封面矩形。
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
                        // R3-FIX14：p<.86 从原卡封面飞到页头封面最终位置；p>=.86 锁在同一矩形上，
                        // 与 heroCoverReveal 的页头真实封面同点渐变交接（网易云/洛雪同一套）。
                        val travel = smoothstep((p / SHEET_HANDOFF_START).coerceIn(0f, 1f))
                        val rect = lerpRect(coverOrigin, targetLocal, travel)
                        // R3-FIX5：缩放必须绕左上角；默认 transformOrigin 是中心，封面缩放时会整体
                        // 向下右漂移 (baseW-rect.w)/2（实拍约 35px），到 .86 停住后交接才跳回页头封面。
                        transformOrigin = TransformOrigin(0f, 0f)
                        translationX = rect.left
                        translationY = rect.top
                        scaleX = rect.width / baseW
                        scaleY = rect.height / baseH
                        val r = heroCoverCornerPx(p, d) / (rect.width / baseW).coerceAtLeast(0.01f)
                        coverShape.rect = Rect(0f, 0f, baseW, baseH)
                        coverShape.radius = r
                        shape = coverShape
                        clip = true
                        alpha = heroFlyingCoverAlpha(p)
                    },
            ) {
                UrlImage(spec.coverUrl, Modifier.fillMaxSize())
            }
        }
    }
}