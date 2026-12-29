package com.olbyine.music.ui.motion

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import kotlin.math.min

/**
 * R3 唯一过拖模型：只在 dragging && raw>1 时生效；背景 .25×/12dp、内容 .55×/18dp、封面 1.0×/32dp。
 * The outer container stays fixed at p=1; only these three layers move.
 */
internal const val PLAYER_OVERDRAG_STATE_MAX_MS = 380
internal const val PLAYER_OVERDRAG_BG_GAIN = 0.25f
internal const val PLAYER_OVERDRAG_CONTENT_GAIN = 0.55f
internal const val PLAYER_OVERDRAG_ARTWORK_GAIN = 1.0f
internal const val PLAYER_OVERDRAG_BG_CAP_DP = 12f
internal const val PLAYER_OVERDRAG_CONTENT_CAP_DP = 18f
internal const val PLAYER_OVERDRAG_ARTWORK_CAP_DP = 32f
internal const val PLAYER_OVERDRAG_BG_K = 180f
internal const val PLAYER_OVERDRAG_BG_C = 27f
internal const val PLAYER_OVERDRAG_CONTENT_K = 260f
internal const val PLAYER_OVERDRAG_CONTENT_C = 34f
internal const val PLAYER_OVERDRAG_ARTWORK_K = 300f
internal const val PLAYER_OVERDRAG_ARTWORK_C = 38f
internal const val PLAYER_OVERDRAG_BG_DELAY_MS = 0
internal const val PLAYER_OVERDRAG_CONTENT_DELAY_MS = 3
internal const val PLAYER_OVERDRAG_ARTWORK_DELAY_MS = 6
internal const val PLAYER_OVERDRAG_ARTWORK_SCALE_PER_PX = 0.0004f

internal data class PlayerOverdragLayers(
    val backgroundPx: Float,
    val contentPx: Float,
    val artworkPx: Float,
)

internal fun playerOverdragLayers(
    overPx: Float,
    density: Float,
    dragging: Boolean = true,
    raw: Float = 1f,
): PlayerOverdragLayers {
    if (!dragging || raw <= 1f) return PlayerOverdragLayers(0f, 0f, 0f)
    val o = overPx.coerceAtLeast(0f)
    val d = density.coerceAtLeast(0.1f)
    return PlayerOverdragLayers(
        backgroundPx = min(o * PLAYER_OVERDRAG_BG_GAIN, PLAYER_OVERDRAG_BG_CAP_DP * d),
        contentPx = min(o * PLAYER_OVERDRAG_CONTENT_GAIN, PLAYER_OVERDRAG_CONTENT_CAP_DP * d),
        artworkPx = min(o * PLAYER_OVERDRAG_ARTWORK_GAIN, PLAYER_OVERDRAG_ARTWORK_CAP_DP * d),
    )
}

internal fun artworkScaleForPx(artworkPx: Float): Float =
    1f + artworkPx.coerceAtLeast(0f) * PLAYER_OVERDRAG_ARTWORK_SCALE_PER_PX

internal fun playerOverdragSettleMs(x0: Float, k: Float, c: Float): Int =
    ClosedFormSpring.settleTimeMs(x0, 0f, k, c, PLAYER_OVERDRAG_STATE_MAX_MS)

internal fun playerOverdragSettlePosition(x0: Float, k: Float, c: Float, tMs: Int): Float =
    ClosedFormSpring.position(x0, 0f, k, c, tMs / 1000f)

/** M4 过拖层状态（探针/单测用；UI 直接由 LocalSheetOverdrag 驱动）。 */
@Stable
internal class PlayerOverdragState {
    var overPx by mutableFloatStateOf(0f)
        private set
    var layers by androidx.compose.runtime.mutableStateOf(PlayerOverdragLayers(0f, 0f, 0f))
        private set
    var active by androidx.compose.runtime.mutableStateOf(false)
        private set

    fun begin(overPx: Float, density: Float) {
        this.overPx = overPx.coerceAtLeast(0f)
        layers = playerOverdragLayers(this.overPx, density)
        active = this.overPx > 0f
    }

    fun current(density: Float): PlayerOverdragLayers = playerOverdragLayers(overPx, density)

    fun tick(remainingPx: Float, density: Float) {
        overPx = remainingPx.coerceAtLeast(0f)
        layers = playerOverdragLayers(overPx, density)
        active = overPx > 0.5f
    }

    fun cancel() {
        overPx = 0f
        layers = PlayerOverdragLayers(0f, 0f, 0f)
        active = false
    }
}