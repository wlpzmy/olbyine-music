/*
 * Modified for Olbyine (R3, 2026-12-29): playlist card shared-element hero math and origin snapshot cache.
 * Pure functions only, so the hero timeline is JVM-testable and never allocates inside draw lambdas.
 */
package com.olbyine.music.ui.motion

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color

internal data class PlaylistHeroSpec(
    val playlistId: String,
    val cardRect: Rect,
    val coverRect: Rect,
    val coverUrl: String? = null,
    val exposeColor: Color? = null,
    /** Final 112dp header cover in root coordinates (recorded by the target page when available). */
    val targetCoverRect: Rect? = null,
)

/**
 * R3-FIX14：网易云与洛雪共用同一份 Hero 规格构造与同一条时间线。
 * 两端只提供各自卡片的 origin 与封面 URL，不再允许任何宿主追加私有开关或另走一套淡入/单封面分支。
 */
internal fun sharedPlaylistHeroSpec(
    playlistId: String,
    origin: PlaylistOrigin,
    coverUrl: String?,
): PlaylistHeroSpec = PlaylistHeroSpec(
    playlistId = playlistId,
    cardRect = origin.cardRect,
    coverRect = origin.coverRect,
    coverUrl = coverUrl,
    targetCoverRect = null,
)

internal data class PlaylistOrigin(
    val playlistId: String,
    val cardRect: Rect,
    val coverRect: Rect,
    val coverUrl: String? = null,
    val recordedAt: Long,
)

/** Bounded origin snapshots, recorded on card press; the key is the playlist id. */
internal object PlaylistOriginCache {
    private val map = object : LinkedHashMap<String, PlaylistOrigin>(17, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, PlaylistOrigin>?) = size > 16
    }

    fun record(
        playlistId: String,
        cardRect: Rect,
        coverRect: Rect,
        coverUrl: String? = null,
        now: Long = android.os.SystemClock.uptimeMillis(),
    ) {
        if (playlistId.isEmpty()) return
        map[playlistId] = PlaylistOrigin(playlistId, cardRect, coverRect, coverUrl, now)
    }

    fun get(playlistId: String): PlaylistOrigin? = map[playlistId]
    fun clear() = map.clear()
    fun size(): Int = map.size
}

internal fun smoothstep(x: Float): Float {
    val t = x.coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

internal fun smoothstep(x: Float, edge0: Float, edge1: Float): Float =
    smoothstep((x - edge0) / (edge1 - edge0))

/**
 * R3-FIX16：Hero 时间线全端统一（网易云/洛雪完全相同，禁止按宿主分叉），背景与内容分层：
 * - 页底玻璃背景由 PlaylistHeroHost 独立绘制，在 [HERO_PAGE_BACKDROP_ALPHA_SPAN] 内铺满，
 *   首帧即几乎不透明，源网格/文字不会再透过半透明整页形成重影；
 * - 页内内容层使用本函数按 [HERO_PAGE_ALPHA_SPAN] 平滑淡入；底下已是不透明同源玻璃底，
 *   内容只是“在干净页面上渐显”，不会出现双份文字叠影；
 * - 独立飞行封面按 p/0.86 从源卡矩形飞到页头最终矩形，p>=0.9995 二值交接给页头真实封面。
 */
internal fun heroPageAlpha(p: Float): Float {
    val q = p.coerceIn(0f, 1f)
    return smoothstep(q / HERO_PAGE_ALPHA_SPAN)
}

/** R3-FIX16：Hero 页底玻璃背景的快速显现曲线（在 .08 内铺满，首帧即压住源网格）。 */
internal fun heroPageBackdropAlpha(p: Float): Float {
    val q = p.coerceIn(0f, 1f)
    return smoothstep(q / HERO_PAGE_BACKDROP_ALPHA_SPAN)
}

/**
 * R3-FIX9：Hero 转场期间目标页底必须继续使用真实玻璃壁纸底（与落定后一致），
 * 不能走转场 bypass 的纯色主题底（浅色主题下是一整屏近白，落定后又突然换成壁纸底）。
 * 非 Hero 页面仍按原降级策略跳过玻璃合成。
 */
internal fun heroPageSurfaceBypass(transitioning: Boolean, inHeroHost: Boolean): Boolean =
    transitioning && !inHeroHost

internal fun heroCoverCornerPx(p: Float, density: Float): Float {
    val q = p.coerceIn(0f, 1f)
    return (HERO_CORNER_START_DP + (HERO_COVER_CORNER_END_DP - HERO_CORNER_START_DP) * q) * density
}

internal fun heroCoverAlpha(p: Float): Float = 1f - heroHandoff(p)

/**
 * R3-FIX15：页头真实封面与飞行封面必须二值单实例交接（与播放卡片 artworkOnPage 同一思路）：
 * 飞行封面一路画到 p=0.9995，随后整块消失并由页头真实封面接管，禁止 .86..1 互补 alpha 交叉淡入导致同帧两张封面叠加。
 */
internal fun heroHeaderCoverAlpha(p: Float): Float = heroHandoff(p)

/** 独立飞行封面 overlay alpha：与页头真实封面严格互补的 0/1 二值交接，绝不同帧可见。 */
internal fun heroFlyingCoverAlpha(p: Float): Float = heroCoverAlpha(p)

internal fun heroChromeAlpha(p: Float): Float =
    smoothstep((p.coerceIn(0f, 1f) - HERO_CHROME_START) / HERO_CHROME_SPAN)

/** First-screen rows: index >= 8 uses the same stagger as row 8. */
internal fun heroRowAlpha(p: Float, index: Int): Float {
    val t = index.coerceIn(0, 8)
    val start = HERO_ROW_START + t * HERO_ROW_STAGGER
    return smoothstep((p.coerceIn(0f, 1f) - start) / HERO_ROW_SPAN)
}

internal fun heroRowTranslationY(p: Float, index: Int, density: Float): Float =
    (1f - heroRowAlpha(p, index)) * HERO_ROW_RISE_DP * density

internal fun heroHandoff(p: Float): Float =
    if (p.coerceIn(0f, 1f) >= HERO_CLIP_EPS) 1f else 0f

internal fun heroNeedsClip(p: Float): Boolean = p < HERO_CLIP_EPS

internal fun heroCoverFullyHandedOff(p: Float): Boolean = p >= HERO_CLIP_EPS

/** Clamp a stored origin into the host bounds so a scrolled-away source card still lands on screen. */
internal fun clampHeroOrigin(spec: PlaylistHeroSpec, host: Rect): PlaylistHeroSpec {
    fun clampRect(r: Rect): Rect {
        val w = r.width.coerceAtMost(host.width)
        val h = r.height.coerceAtMost(host.height)
        val l = r.left.coerceIn(host.left, (host.right - w).coerceAtLeast(host.left))
        val t = r.top.coerceIn(host.top, (host.bottom - h).coerceAtLeast(host.top))
        return Rect(l, t, l + w, t + h)
    }
    return spec.copy(cardRect = clampRect(spec.cardRect), coverRect = clampRect(spec.coverRect))
}