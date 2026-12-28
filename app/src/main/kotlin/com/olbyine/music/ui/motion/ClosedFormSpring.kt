package com.olbyine.music.ui.motion

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sqrt

/**
 * M3（规划A）：单位质量弹簧闭式解（欠/临界/过阻尼统一）。
 * x'' + c·x' + k·x = 0；仅用于纯函数单测与收尾判断，不参与 UI 帧循环。
 */
internal object ClosedFormSpring {
    const val REST_POS_PX = 0.5f
    const val REST_SPEED_PX_S = 12f
    const val SETTLE_MAX_MS = 650

    fun zeta(c: Float, k: Float): Float = c / (2f * sqrt(k.coerceAtLeast(1e-6f)))

    fun position(x0: Float, v0: Float, k: Float, c: Float, t: Float): Float {
        if (t <= 0f) return x0
        val kk = k.coerceAtLeast(1e-6f)
        val w0 = sqrt(kk)
        val z = zeta(c, kk)
        return when {
            z < 1f - 1e-3f -> {
                val wd = w0 * sqrt(1f - z * z)
                val a = x0
                val b = (v0 + z * w0 * x0) / wd
                exp(-z * w0 * t) * (a * kotlin.math.cos(wd * t) + b * kotlin.math.sin(wd * t))
            }
            z <= 1f + 1e-3f -> {
                val a = x0
                val b = v0 + w0 * x0
                (a + b * t) * exp(-w0 * t)
            }
            else -> {
                val s = sqrt(z * z - 1f)
                val r1 = -w0 * (z - s)
                val r2 = -w0 * (z + s)
                val a = (v0 - r2 * x0) / (r1 - r2)
                val b = (r1 * x0 - v0) / (r1 - r2)
                a * exp(r1 * t) + b * exp(r2 * t)
            }
        }
    }

    fun speed(x0: Float, v0: Float, k: Float, c: Float, t: Float): Float {
        val dt = 0.0005f
        if (t <= 0f) return v0
        val a = position(x0, v0, k, c, t - dt)
        val b = position(x0, v0, k, c, t + dt)
        return (b - a) / (2f * dt)
    }

    /** 收敛时间（ms）：|x|≤0.5px 且 |v|≤12px/s 并持续 16ms，上限 650ms。 */
    fun settleTimeMs(x0: Float, v0: Float, k: Float, c: Float, maxMs: Int = SETTLE_MAX_MS): Int {
        if (abs(x0) <= REST_POS_PX && abs(v0) <= REST_SPEED_PX_S) return 0
        var stable = 0
        var tMs = 0
        while (tMs < maxMs) {
            tMs += 1
            val t = tMs / 1000f
            val x = position(x0, v0, k, c, t)
            val v = speed(x0, v0, k, c, t)
            if (abs(x) <= REST_POS_PX && abs(v) <= REST_SPEED_PX_S) {
                stable += 1
                if (stable >= 16) return tMs - 16
            } else {
                stable = 0
            }
        }
        return maxMs
    }
}