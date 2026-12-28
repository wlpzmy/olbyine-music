package com.olbyine.music.ui.motion

/**
 * 仅调试探针启用的运动采样钩子（R0；S/M 扩展）。
 * enabled=false（默认，release 恒为 false）时：每次调用仅一次 volatile 读，无分配、无回调。
 * 采样时间戳为调用时刻 System.nanoTime()（绘制帧内读取），判卷按样本顺序计算步长，不依赖绝对时刻。
 */
object MotionTelemetry {
    interface Sink {
        fun onSheet(value: Float, travelPx: Float, tNs: Long)
        fun onPage(progress: Float, travelPx: Float, tNs: Long)
        fun onOverscroll(x: Float, y: Float, touching: Boolean, density: Float, tNs: Long)
        fun onSettle(to: Float, velocity: Float, stiffness: Float, dampingRatio: Float)

        // ---- S/M 扩展流（默认空实现，旧实现无需改动；DebugFrameProbe 落盘） ----
        fun onSheetVisual(pVis: Float, alpha: Float, tNs: Long) {}
        fun onAnchor(key: String, l: Float, t: Float, r: Float, b: Float, tNs: Long) {}
        fun onFrameAnchor(key: String, l: Float, t: Float, r: Float, b: Float, tNs: Long) {}
        fun onEvent(name: String, tNs: Long) {}
        fun onCoverOverlay(alpha: Float, tNs: Long) {}
        fun onCoverPage(alpha: Float, tNs: Long) {}
        fun onLayer(tag: String, translationY: Float, tNs: Long) {}
        fun onBackdrop(tag: String, records: Int) {}
        fun onContentBounce(headerPx: Float, row0Px: Float, containerPx: Float, tNs: Long) {}
        fun onOverdrag(contentPx: Float, artworkPx: Float, bgPx: Float, tNs: Long) {}
        fun onDismiss(close: Boolean, value: Float, velocity: Float, draggedPx: Float, tNs: Long) {}
        fun onPress(key: String, tNs: Long) {}
    }

    @Volatile var enabled: Boolean = false
    @Volatile var sink: Sink? = null
    @Volatile var startNs: Long = 0L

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

    fun sheetVisual(pVis: Float, alpha: Float) {
        if (enabled) sink?.onSheetVisual(pVis, alpha, System.nanoTime())
    }
    fun anchor(key: String, l: Float, t: Float, r: Float, b: Float) {
        if (enabled) sink?.onAnchor(key, l, t, r, b, System.nanoTime())
    }
    fun frameAnchor(key: String, l: Float, t: Float, r: Float, b: Float) {
        if (enabled) sink?.onFrameAnchor(key, l, t, r, b, System.nanoTime())
    }
    fun event(name: String) {
        if (enabled) sink?.onEvent(name, System.nanoTime())
    }
    fun coverOverlay(alpha: Float) {
        if (enabled) sink?.onCoverOverlay(alpha, System.nanoTime())
    }
    fun coverPage(alpha: Float) {
        if (enabled) sink?.onCoverPage(alpha, System.nanoTime())
    }
    fun layer(tag: String, translationY: Float) {
        if (enabled) sink?.onLayer(tag, translationY, System.nanoTime())
    }
    fun backdrop(tag: String, records: Int) {
        if (enabled) sink?.onBackdrop(tag, records)
    }
    fun contentBounce(headerPx: Float, row0Px: Float, containerPx: Float) {
        if (enabled) sink?.onContentBounce(headerPx, row0Px, containerPx, System.nanoTime())
    }
    fun overdrag(contentPx: Float, artworkPx: Float, bgPx: Float) {
        if (enabled) sink?.onOverdrag(contentPx, artworkPx, bgPx, System.nanoTime())
    }
    fun dismiss(close: Boolean, value: Float, velocity: Float, draggedPx: Float) {
        if (enabled) sink?.onDismiss(close, value, velocity, draggedPx, System.nanoTime())
    }
    fun press(key: String) {
        if (enabled) sink?.onPress(key, System.nanoTime())
    }
}