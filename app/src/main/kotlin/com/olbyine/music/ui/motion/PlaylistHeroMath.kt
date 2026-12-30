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
 * R3-FIX9：整页从第一帧起完全不透明，不能再让浅色页面从透明淡入盖在旧列表上形成白屏/白雾；
 * 展开时只有飞行封面运动，页内 chrome/行用带可见度下限的轻微浮现。
 */
internal fun heroPageAlpha(p: Float): Float = 1f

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

internal fun heroChromeAlpha(p: Float): Float {
    val reveal = smoothstep((p.coerceIn(0f, 1f) - HERO_CHROME_START) / HERO_CHROME_SPAN)
    return HERO_FIRST_FRAME_ALPHA + (1f - HERO_FIRST_FRAME_ALPHA) * reveal
}

/** First-screen rows: index >= 8 uses the same stagger as row 8. */
internal fun heroRowAlpha(p: Float, index: Int): Float {
    val t = index.coerceIn(0, 8)
    val start = HERO_ROW_START + t * HERO_ROW_STAGGER
    val reveal = smoothstep((p.coerceIn(0f, 1f) - start) / HERO_ROW_SPAN)
    return HERO_FIRST_FRAME_ALPHA + (1f - HERO_FIRST_FRAME_ALPHA) * reveal
}

internal fun heroRowTranslationY(p: Float, index: Int, density: Float): Float =
    (1f - heroRowAlpha(p, index)) * HERO_ROW_RISE_DP * density

internal fun heroHandoff(p: Float): Float =
    smoothstep((p.coerceIn(0f, 1f) - SHEET_HANDOFF_START) / SHEET_HANDOFF_SPAN)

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