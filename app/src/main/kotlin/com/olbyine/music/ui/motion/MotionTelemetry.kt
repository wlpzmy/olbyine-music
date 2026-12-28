package com.olbyine.music.ui.motion

/**
 * 仅调试探针启用的运动采样钩子（R0）。
 * enabled=false（默认，release 恒为 false）时：每次调用仅一次 volatile 读，无分配、无回调。
 * 采样时间戳为调用时刻 System.nanoTime()（绘制帧内读取），判卷按样本顺序计算步长，不依赖绝对时刻。
 */
object MotionTelemetry {
    interface Sink {
        fun onSheet(value: Float, travelPx: Float, tNs: Long)
        fun onPage(progress: Float, travelPx: Float, tNs: Long)
        fun onOverscroll(x: Float, y: Float, touching: Boolean, density: Float, tNs: Long)
        fun onSettle(to: Float, velocity: Float, stiffness: Float, dampingRatio: Float)
    }
    @Volatile var enabled: Boolean = false
    @Volatile var sink: Sink? = null

    fun sheet(value: Float, travelPx: Float) {
        if (enabled) sink?.onSheet(value, travelPx, System.nanoTime())
    }
    fun page(progress: Float, travelPx: Float) {
        if (enabled) sink?.onPage(progress, travelPx, System.nanoTime())
    }
    fun overscroll(x: Float, y: Float, touching: Boolean, density: Float) {
        if (enabled) sink?.onOverscroll(x, y, touching, density, System.nanoTime())
    }
    fun settle(to: Float, velocity: Float, stiffness: Float, dampingRatio: Float) {
        if (enabled) sink?.onSettle(to, velocity, stiffness, dampingRatio)
    }
}