package com.olbyine.music.ui.motion

import kotlin.math.pow

/**
 * M5（规划A）：视觉包络。p ∈ [0, start] 线性；[start, end] Hermite 过渡到 1；p ≥ end 恒 1。
 * 只用于视觉几何，弹簧/探针仍读原始 progress。
 */
internal fun visualEnvelope(p: Float, start: Float = 0.80f, end: Float = 0.95f): Float {
    if (p <= 0f) return 0f
    if (p <= start) return p
    if (p >= end) return 1f
    val u = (p - start) / (end - start)
    val h00 = 2f * u * u * u - 3f * u * u + 1f
    val h10 = u * u * u - 2f * u * u + u
    val h01 = -2f * u * u * u + 3f * u * u
    val m0 = end - start
    return h00 * start + h10 * m0 + h01
}

/** A-图 M5 单点开关版：VISUAL_ENVELOPE=false 时恒等。 */
internal fun silkVisualProgress(p: Float, start: Float = 0.80f, end: Float = 0.95f): Float =
    if (SilkTuning.VISUAL_ENVELOPE) visualEnvelope(p, start, end) else p.coerceIn(0f, 1f)

@Suppress("unused")
private fun hermiteCheck(): Float = 0f.pow(0f)