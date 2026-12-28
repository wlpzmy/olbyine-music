package com.olbyine.music.ui.motion

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput

/**
 * M2：按下预热预取的策略（去重 / 15s 过期 / 最多 2 条 LRU）。
 * 只做策略判定，不持有业务数据；prefetch 槽在 MainViewModel。
 */
internal class PrefetchPolicy(
    val ttlMs: Long = 15_000L,
    val maxEntries: Int = 2,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private val entries = LinkedHashMap<String, Long>(4, 0.75f, true)

    fun prune(now: Long = clock()) {
        val it = entries.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            if (now - e.value > ttlMs) it.remove()
        }
    }

    fun shouldStart(key: String, enabled: Boolean = SilkTuning.PREFETCH_ON_PRESS): Boolean {
        if (!enabled) return false
        if (key.isEmpty()) return false
        val now = clock()
        prune(now)
        return !entries.containsKey(key)
    }

    fun mark(key: String, now: Long = clock()) {
        entries[key] = now
        if (entries.size > maxEntries) {
            val it = entries.entries.iterator()
            while (entries.size > maxEntries && it.hasNext()) {
                it.next()
                it.remove()
            }
        }
    }

    fun size(): Int = entries.size

    fun contains(key: String): Boolean = entries.containsKey(key)

    fun clear() = entries.clear()
}

/** 按下即回调（不消费事件，交给子控件 / combinedClickable）。 */
internal fun Modifier.silkPress(onPress: () -> Unit): Modifier = composed {
    val cb = rememberUpdatedState(onPress)
    pointerInput(Unit) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            cb.value()
        }
    }
}