package com.olbyine.music.ui.motion

/**
 * 首页/迷你播放器/主题背景空闲调度预算（R3-FIX13 + R3-FIX14）。
 *
 * 约束：主页常驻动画不得跟着 185Hz vsync 逐帧跑；暂停/静止/静态主题时归零。
 * 这些常量同时给静态考卷与 JVM 调度计数测试使用，避免以后又改回 withFrameNanos。
 */
internal object IdleCpuBudget {
    /** 迷你播放器跑马灯/均衡器/歌词时钟统一降到 30fps，且只在播放中推进。 */
    const val HOME_ANIM_FRAME_MS = 33L
    const val MINI_LYRIC_CLOCK_MS = 33L
    const val EQUALIZER_FRAME_MS = 33L

    /**
     * R3-FIX14：主界面主题设计背景（星夜/网格渐变等）同样降到 30fps 固定间隔。
     * 主题背景里有两路独立时钟：LockDesignCanvas 的层变换时钟 + AnimeBackdrop 的粒子/镜头时钟；
     * 静态主题（没有任何 anim/react/anime motion/intro 图层）完全不启动时钟。
     */
    const val AMBIENT_FRAME_MS = 33L
    const val AMBIENT_BACKGROUND_STREAMS = 2

    /** 歌手/作曲后台富化：每轮最多 8 首，轮间休眠 30s，避免启动后连续数分钟扫全库。 */
    const val COMPOSER_ENRICH_BATCH = 8
    const val COMPOSER_ENRICH_IDLE_DELAY_MS = 30_000L
    const val COMPOSER_ENRICH_TRACK_DELAY_MS = 180L

    /** 调度预算（纯函数，供测试直接计数）。 */
    fun vsyncTicksInWindow(windowMs: Long, refreshHz: Int): Int =
        (windowMs * refreshHz / 1_000L).toInt().coerceAtLeast(0)

    fun throttledTicksInWindow(windowMs: Long, intervalMs: Long): Int {
        if (intervalMs <= 0L) return 0
        return (windowMs / intervalMs).toInt().coerceAtLeast(0)
    }

    /** 暂停/不可见（active=false）时必须是 0 次唤醒。 */
    fun activeTicksInWindow(windowMs: Long, intervalMs: Long, active: Boolean): Int =
        if (!active) 0 else throttledTicksInWindow(windowMs, intervalMs)
}
