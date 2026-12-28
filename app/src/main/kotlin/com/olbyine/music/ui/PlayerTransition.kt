package com.olbyine.music.ui

import androidx.compose.ui.geometry.Rect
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

internal fun playerContentAlpha(progress: Float): Float = ((progress - .45f) / .45f).coerceIn(0f, 1f)
