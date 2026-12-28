package com.olbyine.music.ui.motion

import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * S2（规划A）：转场预算计数。页面 push/pop 或本地库 drilled 转场期间登记 key；
 * 剩余 active>0 时，转场窗口特效降级读取该计数（通过 LocalPageTransitioning 传到子树）。
 */
internal object TransitionBudget {
    private val keys = LinkedHashSet<Any>()

    @Synchronized
    fun report(key: Any, active: Boolean) {
        if (active) keys.add(key) else keys.remove(key)
    }

    @Synchronized
    fun active(): Int = keys.size

    @Synchronized
    fun clear() { keys.clear() }
}

/** 子树当前是否处于转场（单页转场窗口提供 true）。 */
internal val LocalPageTransitioning = compositionLocalOf { false }

/** 页头 → 卡片共享封面的交接句柄（S0 inert：只在窗口/overlay 读取）。 */
internal class PageTransitionHandle {
    var nearEnd by mutableStateOf(false)
    var originRect by mutableStateOf<androidx.compose.ui.geometry.Rect?>(null)
}

internal val LocalPageHandoff = compositionLocalOf<PageTransitionHandle?> { null }