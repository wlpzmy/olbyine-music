package com.olbyine.music.ui

import androidx.compose.ui.geometry.Rect
import com.olbyine.music.ui.motion.PlayerOverdragLayers
import com.olbyine.music.ui.motion.SilkTuning
import com.olbyine.music.ui.motion.silkVisualProgress
import kotlin.math.pow

internal fun playerArtworkRect(progress: Float, mini: Rect, full: Rect): Rect {
    val p = progress.coerceIn(0f, 1f)
    if (p == 0f) return mini
    if (p == 1f) return full
    val remaining = 1f - p
    val sizeProgress = 1f - remaining * remaining
    val centerProgress = 1f - remaining * remaining * remaining
    val bottomProgress = p.pow(2.75f)
    val width = mini.width + (full.width - mini.width) * sizeProgress
    val height = mini.height + (full.height - mini.height) * sizeProgress
    val centerX = mini.center.x + (full.center.x - mini.center.x) * centerProgress
    val bottom = mini.bottom + (full.bottom - mini.bottom) * bottomProgress
    return Rect(centerX - width / 2f, bottom - height, centerX + width / 2f, bottom)
}

/** R0：PlayerSheet 松手判关只看位置（ColorOS）：<50% 关。 */
internal const val SHEET_CLOSE_THRESHOLD = 0.5f
internal fun sheetReleaseClose(value: Float): Boolean = value < SHEET_CLOSE_THRESHOLD

// ---------------- S1（规划B）：松手混合判定（位置 + 速度 + 已拖比例） ----------------
internal const val SHEET_FLING_CLOSE_DP_S = 700f
internal const val SHEET_FLING_OPEN_DP_S = 700f
internal const val SHEET_FLING_CLOSE_MIN_DRAG_FRAC = 0.06f
internal const val SHEET_FLING_OPEN_MIN_DRAG_FRAC = 0.05f
internal const val SHEET_VELOCITY_CLAMP_DP_S = 20_000f
internal const val SHEET_SWIPE_DECISION_ENABLED = true
internal const val SHEET_SETTLE_VELOCITY_CLAMP = 4f

/**
 * 规划B S1：value∈[0,1+] 为当前 sheet 进度；velocityY px/s（向下为正）；density=px/dp。
 * value>1（过拖）永不判关；向下甩≥700dp/s 且已拖≥6% 判关；向上甩≥700dp/s 且已拉回≥5% 判留；
 * 其余回落 R0 位置判定。
 */
internal fun sheetReleaseCloseMixed(value: Float, velocityY: Float, density: Float): Boolean {
    if (value > 1f) return false
    val d = density.coerceAtLeast(0.1f)
    val v = (velocityY / d).coerceIn(-SHEET_VELOCITY_CLAMP_DP_S, SHEET_VELOCITY_CLAMP_DP_S)
    val draggedFrac = (1f - value).coerceIn(0f, 1f)
    if (v >= SHEET_FLING_CLOSE_DP_S && draggedFrac >= SHEET_FLING_CLOSE_MIN_DRAG_FRAC) return true
    if (v <= -SHEET_FLING_OPEN_DP_S && draggedFrac >= SHEET_FLING_OPEN_MIN_DRAG_FRAC) return false
    return sheetReleaseClose(value)
}

// ---------------- S1（规划A）：sheetDismissDecision 三元纯函数（U-20） ----------------
internal const val SHEET_FLICK_DRAG_FLOOR_PX = 36f
internal const val SHEET_FLICK_CLOSE_VELOCITY = 0.45f
internal const val SHEET_FLICK_OPEN_VELOCITY = -0.45f
internal const val SHEET_FLICK_OVERDRAG_GUARD = 1f
internal const val SHEET_FLICK_POSITION_FALLBACK = 0.5f
internal const val SHEET_FLICK_POLICY_MIXED = "MIXED"
internal const val SHEET_VELOCITY_CLAMP = 4f

/**
 * 规划A S1：value 进度；v 进度/秒（向关为正）；draggedPx 本次手势已拖 px。
 * draggedPx 不足时只看位置；速度 ≥.45 判关、≤-.45 判开；其余回落位置（<.5 关）。
 */
internal fun sheetDismissDecision(
    value: Float,
    v: Float,
    draggedPx: Float,
    minFlickDragPx: Float = SHEET_FLICK_DRAG_FLOOR_PX,
): Boolean {
    if (SilkTuning.SHEET_DISMISS_POLICY == "POSITION_ONLY") return sheetReleaseClose(value)
    if (value > SHEET_FLICK_OVERDRAG_GUARD) return false
    if (draggedPx < minFlickDragPx) return sheetReleaseClose(value)
    if (v >= SHEET_FLICK_CLOSE_VELOCITY) return true
    if (v <= SHEET_FLICK_OPEN_VELOCITY) return false
    return value < SHEET_FLICK_POSITION_FALLBACK
}

internal fun sheetDismissVelocity(v: Float): Float = v.coerceIn(-SHEET_VELOCITY_CLAMP, SHEET_VELOCITY_CLAMP)

/** R0：拖过头软限幅上限（dp）与系数（ColorOS rubberBand(offset, limit=72dp, 0.55)）。 */
internal const val SHEET_OVERDRAG_LIMIT_DP = 72f
internal const val SHEET_OVERDRAG_COEFFICIENT = 0.55f

/**
 * 向下/未过 1：原样 coerceIn(0,1)（行为与旧版一致）；
 * 向上拖过 1：超出部分按 rubberband(overPx, overLimitPx, 0.55) 软限幅（渐近 ≤72dp），换算回进度单位。
 * overLimitPx <= 0 时退化为旧版 clamp 1f（回滚开关）。
 */
internal fun playerSheetDragProgress(
    start: Float,
    distance: Float,
    touchSlop: Float,
    travel: Float,
    overLimitPx: Float = 0f,
): Float {
    val t = travel.coerceAtLeast(1f)
    val raw = start - (distance - touchSlop) / t
    if (raw <= 0f) return 0f
    if (raw <= 1f) return raw
    if (overLimitPx <= 0f) return 1f
    return 1f + rubberband((raw - 1f) * t, overLimitPx, SHEET_OVERDRAG_COEFFICIENT) / t
}

internal fun playerMiniAlpha(progress: Float): Float = (1f - progress / .32f).coerceIn(0f, 1f)

// ---------------- M1（规划B）：容器转场 + 内容 alpha 新斜坡 ----------------
internal const val SHEET_CONTAINER_TRANSFORM_ENABLED = true
internal const val SHEET_CONTENT_ALPHA_RAMP = 0.06f
internal const val SHEET_MINI_ALPHA_END = 0.12f
internal const val PAGE_REVEAL_ALPHA_RAMP = 0.08f

internal data class SheetContainer(val scale: Float, val dx: Float, val dy: Float)

/** 整页容器变换：p=0 与 mini 卡同宽同位置，p=1 为全屏（scale 关于左上角，dx/dy 为左上角平移）。 */
internal fun sheetContainerTransform(p: Float, mini: Rect, hostW: Float, hostH: Float): SheetContainer {
    val q = p.coerceIn(0f, 1f)
    val w = hostW.coerceAtLeast(1f)
    val targetW = mini.width + (w - mini.width) * q
    val targetH = mini.height + (hostH.coerceAtLeast(1f) - mini.height) * q
    val scale = (targetW / w).coerceAtLeast(1e-3f)
    val dy = mini.top * (1f - q)
    val dx = mini.left * (1f - q)
    val _h = targetH
    return SheetContainer(scale = scale, dx = dx, dy = dy)
}

internal fun playerContentAlpha(progress: Float): Float = (progress / SHEET_CONTENT_ALPHA_RAMP).coerceIn(0f, 1f)
internal fun playerContentAlphaLegacy(progress: Float): Float = ((progress - 0.45f) / 0.45f).coerceIn(0f, 1f)
internal fun pageRevealAlpha(p: Float): Float = (p / PAGE_REVEAL_ALPHA_RAMP).coerceIn(0f, 1f)

// ---------------- M3（规划B）：视觉包络（消长尾） ----------------
internal const val MOTION_VISUAL_ENVELOPE_ENABLED = true
internal const val SHEET_VISIBLE_PROGRESS_REMAP = true
internal const val VISUAL_ENVELOPE_KNEE = 0.95f

/** 视觉包络起坡点：0..START 线性，START..KNEE 用 C1 Hermite 减速到 0 斜率并落到 1。 */
internal const val VISUAL_ENVELOPE_START = 0.80f

/**
 * p_vis：Smooth C1 视觉包络（修复旧线性 p/0.95 在 KNEE 处斜率突降为 0 导致的末段急停抽动）。
 * p≥0.95 视觉落位 1，但进入 1 时速度为 0（柔和渐进、无突跳）；开关关闭时恒等夹紧。
 */
internal fun motionVisualProgress(p: Float): Float {
    if (!MOTION_VISUAL_ENVELOPE_ENABLED) return p.coerceIn(0f, 1f)
    val c = p.coerceIn(0f, 1f)
    return silkVisualProgress(c, start = VISUAL_ENVELOPE_START, end = VISUAL_ENVELOPE_KNEE)
}

/** 封面交接渐变：raw∈[KNEE, END] 用 smoothstep 把飞行封面交接到页面封面，消除 0.999 硬切突跳。 */
internal const val SHEET_ARTWORK_HANDOFF_ENABLED = true
internal const val SHEET_ARTWORK_HANDOFF_END = 0.997f
internal fun sheetArtworkHandoff(raw: Float): Float {
    if (!SHEET_ARTWORK_HANDOFF_ENABLED) return if (raw < 0.999f) 0f else 1f
    val t = ((raw.coerceIn(0f, 1f) - VISUAL_ENVELOPE_KNEE) / (SHEET_ARTWORK_HANDOFF_END - VISUAL_ENVELOPE_KNEE)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

/** raw=sheet.value（可 >1 过拖）；视觉进度：先夹紧到 0..1 再走包络。 */
internal fun sheetVisualProgress(raw: Float): Float {
    val c = raw.coerceIn(0f, 1f)
    if (!SHEET_VISIBLE_PROGRESS_REMAP) return c
    return motionVisualProgress(c)
}

// ---------------- M4（规划B）：过拖分层权重与距离 ----------------
internal const val SHEET_OVERDRAG_TIERED_ENABLED = true
internal const val SHEET_OVERDRAG_BG_WEIGHT = 0.25f
internal const val SHEET_OVERDRAG_CONTENT_WEIGHT = 0.55f
internal const val SHEET_OVERDRAG_ARTWORK_WEIGHT = 1f
internal const val OVERDRAG_BG_GAIN = 0.25f
internal const val OVERDRAG_CONTENT_GAIN = 0.55f
internal const val OVERDRAG_ARTWORK_GAIN = 1f
internal const val OVERDRAG_SETTLE_GAIN = 0.30f
internal const val OVERDRAG_BG_CAP_DP = 12f
internal const val OVERDRAG_CONTENT_CAP_DP = 18f
internal const val OVERDRAG_ARTWORK_CAP_DP = 32f

/** raw 超 1 部分对应的实际过拖 px（travelPx=当前卡片高度）。 */
internal fun sheetOverdragPx(raw: Float, travelPx: Float): Float =
    ((raw - 1f).coerceAtLeast(0f) * travelPx.coerceAtLeast(1f))

/** 规划A M4：过拖三层位移（背景 .25 / 内容 .55 / 封面 1.0，各带上限）。 */
internal fun playerOverdragLayers(overPx: Float, density: Float): PlayerOverdragLayers {
    val o = overPx.coerceAtLeast(0f)
    val d = density.coerceAtLeast(0.1f)
    return PlayerOverdragLayers(
        backgroundPx = minOf(o * OVERDRAG_BG_GAIN, OVERDRAG_BG_CAP_DP * d),
        contentPx = minOf(o * OVERDRAG_CONTENT_GAIN, OVERDRAG_CONTENT_CAP_DP * d),
        artworkPx = minOf(o * OVERDRAG_ARTWORK_GAIN, OVERDRAG_ARTWORK_CAP_DP * d),
    )
}