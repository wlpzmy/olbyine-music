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
    /**
     * R3-FIX10：仅洛雪/Kuwo Hero 需要整页首帧不透明（保留 R3-FIX9 白屏修复）；
     * 网易云歌单保持整页随 p 平滑浮现，避免首帧整页硬切盖掉源列表。
     */
    val opaqueFirstFrame: Boolean = false,
    /**
     * R3-FIX12：洛雪单封面一体转场。true 时不绘制独立飞行封面 overlay，页头真实封面从第一帧就在
     * 最终锚点并随整页一起显隐：展开不再有封面跨标题区，收起不再有封面残影。
     */
    val integratedCover: Boolean = false,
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
 * R3-FIX10/R3-FIX12：Hero 按宿主区分整页显现曲线，禁止一刀切：
 * - opaqueFirstFrame=true, leaving=false（洛雪展开）：沿用 R3-FIX9 首帧整页不透明，浅色页不再透出白雾/空白；
 * - opaqueFirstFrame=true, leaving=true（洛雪收起）：整页连同页头单封面按 spring 进度 p 连续淡出，
 *   不再整页冻结到条目移除时硬切，也不再有独立封面 overlay 残留在页面上；
 * - opaqueFirstFrame=false（网易云歌单）：整页随 p 平滑浮现/淡出，源列表与目标页自然交接。
 */
internal fun heroPageAlpha(p: Float, opaqueFirstFrame: Boolean = false, leaving: Boolean = false): Float {
    val q = p.coerceIn(0f, 1f)
    return when {
        opaqueFirstFrame && !leaving -> 1f
        opaqueFirstFrame && leaving -> smoothstep(q)
        else -> smoothstep(q / HERO_PAGE_ALPHA_SPAN)
    }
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
 * R3-FIX12：页头真实封面 alpha。一体模式（洛雪）从第一帧就显示页头唯一封面并随整页整体 alpha 显隐；
 * 飞行模式（网易云）仍在 p .86..1 与飞行封面同点交接。
 */
internal fun heroHeaderCoverAlpha(p: Float, integratedCover: Boolean = false): Float =
    if (integratedCover) 1f else heroHandoff(p)

/** R3-FIX12：独立飞行封面 overlay alpha。一体模式恒为 0（不组合第二份封面），飞行模式沿用原曲线。 */
internal fun heroFlyingCoverAlpha(p: Float, integratedCover: Boolean = false): Float =
    if (integratedCover) 0f else heroCoverAlpha(p)

internal fun heroChromeAlpha(p: Float, opaqueFirstFrame: Boolean = false): Float {
    val reveal = smoothstep((p.coerceIn(0f, 1f) - HERO_CHROME_START) / HERO_CHROME_SPAN)
    return if (opaqueFirstFrame) HERO_FIRST_FRAME_ALPHA + (1f - HERO_FIRST_FRAME_ALPHA) * reveal else reveal
}

/** First-screen rows: index >= 8 uses the same stagger as row 8. */
internal fun heroRowAlpha(p: Float, index: Int, opaqueFirstFrame: Boolean = false): Float {
    val t = index.coerceIn(0, 8)
    val start = HERO_ROW_START + t * HERO_ROW_STAGGER
    val reveal = smoothstep((p.coerceIn(0f, 1f) - start) / HERO_ROW_SPAN)
    return if (opaqueFirstFrame) HERO_FIRST_FRAME_ALPHA + (1f - HERO_FIRST_FRAME_ALPHA) * reveal else reveal
}

internal fun heroRowTranslationY(p: Float, index: Int, density: Float, opaqueFirstFrame: Boolean = false): Float =
    (1f - heroRowAlpha(p, index, opaqueFirstFrame)) * HERO_ROW_RISE_DP * density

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