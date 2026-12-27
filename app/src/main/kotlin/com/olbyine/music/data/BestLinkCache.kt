package com.olbyine.music.data

import java.util.concurrent.ConcurrentHashMap

/**
 * 直链查找缓存（T25）：
 * - 成功结果带有效期（默认 10 分钟），同一首歌同一音源同平台同档位直接复用，避免重复取流；
 * - 失败短时缓存（默认 45 秒），本次扫描里短时间重试不再反复打同一个坏音源；
 * - 纯内存、无磁盘、不保存直链到日志；只保存解析结果给查找流程。
 */
object BestLinkCache {
    data class SuccessKey(val scriptId: String, val platform: String, val level: String, val trackKey: String)
    data class CachedSuccess(val resolved: LinkResolved, val expiresAt: Long)

    private val success = ConcurrentHashMap<SuccessKey, CachedSuccess>()
    private val failure = ConcurrentHashMap<SuccessKey, Long>()

    @JvmField var successTtlMs: Long = 10 * 60 * 1000L
    @JvmField var failureTtlMs: Long = 45 * 1000L

    fun getSuccess(key: SuccessKey, now: Long = System.currentTimeMillis()): LinkResolved? {
        val hit = success[key] ?: return null
        if (hit.expiresAt <= now) { success.remove(key, hit); return null }
        return hit.resolved
    }

    fun putSuccess(key: SuccessKey, resolved: LinkResolved, now: Long = System.currentTimeMillis()) {
        success[key] = CachedSuccess(resolved, now + successTtlMs)
        failure.remove(key)
    }

    fun isFailure(key: SuccessKey, now: Long = System.currentTimeMillis()): Boolean {
        val expires = failure[key] ?: return false
        if (expires <= now) { failure.remove(key, expires); return false }
        return true
    }

    fun putFailure(key: SuccessKey, now: Long = System.currentTimeMillis()) {
        failure[key] = now + failureTtlMs
    }

    fun clear() { success.clear(); failure.clear() }
}
