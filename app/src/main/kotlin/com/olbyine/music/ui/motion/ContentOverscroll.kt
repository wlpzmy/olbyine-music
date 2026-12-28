package com.olbyine.music.ui.motion

import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.OverscrollEffect
import androidx.compose.foundation.OverscrollFactory
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import kotlin.math.exp
import kotlin.math.pow

/**
 * M3（规划A）：列表元素级分层回弹的数学口径与页作用域。
 * 与 OcrollLayers（规划B）共用同一套分层内核：ContentOverscrollScope 提供 LocalOverscrollFactory 的局部工厂。
 */
internal const val HEAD_K = 210f
internal const val HEAD_C = 31f
internal const val ROW_K = 300f
internal const val ROW_C = 37f
internal const val PULL_CAP_DP = 72f
internal const val HEAD_CAP_DP = 36f
internal const val ROW0_PULL_CAP_DP = 48f
internal const val ROW0_THROW_CAP_DP = 44f
internal const val BOTTOM_CAP_DP = 48f
internal const val REST_POS_PX = 0.5f
internal const val REST_SPEED_PX_S = 12f
internal const val SETTLE_MAX_MS = 650
internal const val THROW_GAIN = 0.047f
internal const val THROW_PEAK_PER_SPEED = 0.0214f

/** 行位移权重：w(i)=0.55·e^(−i/4.5)。 */
internal fun rowWeight(index: Int): Float = 0.55f * exp(-index.coerceAtLeast(0) / 4.5f)

/** 头部权重随下拉距离 0→.35、48dp→.45 线性递增。 */
internal fun headWeight(dragPx: Float, density: Float): Float {
    val full = 48f * density.coerceAtLeast(0.1f)
    return 0.35f + 0.10f * (dragPx.coerceAtLeast(0f) / full).coerceIn(0f, 1f)
}

internal fun contentPullCapPx(density: Float): Float = PULL_CAP_DP * density
internal fun contentHeadCapPx(density: Float): Float = HEAD_CAP_DP * density
internal fun contentRow0PullCapPx(density: Float): Float = ROW0_PULL_CAP_DP * density

internal val LocalContentOverscrollKey = compositionLocalOf<String> { "" }

@Stable
internal class ContentBounceState {
    var containerPx by mutableFloatStateOf(0f)
        private set
    var headerPx by mutableFloatStateOf(0f)
        private set
    var row0Px by mutableFloatStateOf(0f)
        private set
    var imagePx by mutableFloatStateOf(0f)
        private set

    fun drag(overscrollPx: Float, density: Float) {
        val raw = overscrollPx.coerceAtLeast(0f)
        val pulled = minOf(raw, contentPullCapPx(density))
        containerPx = 0f
        headerPx = minOf(pulled * headWeight(pulled, density), contentHeadCapPx(density))
        row0Px = minOf(pulled * rowWeight(0), contentRow0PullCapPx(density))
        imagePx = pulled * rowWeight(1)
    }

    fun release() {
        headerPx = 0f
        row0Px = 0f
        imagePx = 0f
        containerPx = 0f
    }
}

/** M3 页级效果：转发到 IrisOverscrollEffect(field)（与规划B同一内核，避免双份弹簧）。 */
internal class ContentOverscrollEffect(private val field: OverscrollField) {
    fun effect(): OverscrollEffect = IrisOverscrollEffect(field)
}

internal class ContentOverscrollFactory(private val field: OverscrollField) : OverscrollFactory {
    override fun createOverscrollEffect(): OverscrollEffect = ContentOverscrollEffect(field).effect()
    override fun hashCode(): Int = 31
    override fun equals(other: Any?): Boolean = other is ContentOverscrollFactory && other.field === field
}

internal class ContentOverscrollNode(val field: OverscrollField)

private fun Modifier.contentBounceMaybe(on: Boolean): Modifier = if (on) this else this

internal fun Modifier.contentBounceHeader(): Modifier = contentBounceMaybe(false).overscrollLayer(0.42f, "header")
internal fun Modifier.contentBounceHero(): Modifier = contentBounceMaybe(false).overscrollLayer(0.52f, "hero")
internal fun Modifier.contentBounceCover(): Modifier = contentBounceMaybe(false).overscrollLayer(0.42f, "cover")
internal fun Modifier.contentBounceRow(index: Int): Modifier = contentBounceMaybe(false).overscrollLayer(rowWeight(index), "row$index")
internal fun Modifier.contentBounceContainer(): Modifier = contentBounceMaybe(false).overscrollLayer(0f, "container")

/**
 * 列表页作用域入口：开启 CONTENT_OVERSCROLL_ENABLED 时提供局部 LayeredOverscroll；
 * 关闭时直接渲染（回落 R1 Iris legacy）。
 */
@Composable
internal fun ContentOverscrollScope(key: String, content: @Composable () -> Unit) {
    if (!SilkTuning.CONTENT_OVERSCROLL_ENABLED) {
        content()
        return
    }
    val field = remember(key) { OverscrollField() }
    val factory = remember(field) { LayeredOverscrollFactory(field) }
    CompositionLocalProvider(
        LocalOverscrollFactory provides factory,
        LocalOverscrollField provides field,
        LocalContentOverscrollKey provides key,
    ) { content() }
}

@Suppress("unused")
private fun springCheck(): Float = 1f.pow(0f)

/** 白名单（规划A U-31）：只有 3 个页面允许 Iris Overscroll，歌词页显式关闭。 */
internal val contentOverscrollPageKeys: Set<String> = setOf("netease-playlist", "netease-collection", "library-tracks")
internal const val LYRICS_OVERSCROLL_ENABLED: Boolean = false

internal fun overscrollDecisionFor(pageKey: String): String = when {
    pageKey in contentOverscrollPageKeys -> "IRIS"
    pageKey == "lyrics" && !LYRICS_OVERSCROLL_ENABLED -> "OFF"
    else -> "IRIS"
}
