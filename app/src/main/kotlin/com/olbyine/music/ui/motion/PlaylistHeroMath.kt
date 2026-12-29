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

internal fun heroPanelRect(p: Float, card: Rect, host: Rect): Rect {
    val q = p.coerceIn(0f, 1f)
    return Rect(
        left = card.left + (host.left - card.left) * q,
        top = card.top + (host.top - card.top) * q,
        right = card.right + (host.right - card.right) * q,
        bottom = card.bottom + (host.bottom - card.bottom) * q,
    )
}

internal fun heroPanelCornerPx(p: Float, density: Float): Float =
    (HERO_CORNER_START_DP * density) * (1f - p.coerceIn(0f, 1f))

/**
 * R3-FIX3：Layer2 不再用“整页原尺寸裁剪进面板”（会把右/下内容直接切掉、看起来重叠跳位），
 * 而是按面板宽度 / 页面宽度整体等比缩放，并在面板左上角对齐，页面内容与背景一起从卡片放大到全屏。
 */
internal fun heroContentScale(panel: Rect, host: Rect): Float =
    (panel.width / host.width.coerceAtLeast(1f)).coerceAtLeast(.0001f)

/** R3-FIX3：页面局部坐标里的页头封面，按当前面板缩放后的屏幕矩形；飞行封面在 .86→1 与页面封面同点交接。 */
internal fun heroScaledCoverRect(panel: Rect, targetLocal: Rect, host: Rect): Rect {
    val s = heroContentScale(panel, host)
    return Rect(
        left = panel.left + targetLocal.left * s,
        top = panel.top + targetLocal.top * s,
        right = panel.left + targetLocal.right * s,
        bottom = panel.top + targetLocal.bottom * s,
    )
}

internal fun heroCoverCornerPx(p: Float, density: Float): Float {
    val q = p.coerceIn(0f, 1f)
    return (HERO_CORNER_START_DP + (HERO_COVER_CORNER_END_DP - HERO_CORNER_START_DP) * q) * density
}

internal fun heroCoverAlpha(p: Float): Float = 1f - heroHandoff(p)

internal fun heroChromeAlpha(p: Float): Float = smoothstep((p.coerceIn(0f, 1f) - HERO_CHROME_START) / HERO_CHROME_SPAN)

/** First-screen rows: index >= 8 uses the same stagger as row 8. */
internal fun heroRowAlpha(p: Float, index: Int): Float {
    val t = index.coerceIn(0, 8)
    val start = HERO_ROW_START + t * HERO_ROW_STAGGER
    return smoothstep((p.coerceIn(0f, 1f) - start) / HERO_ROW_SPAN)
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