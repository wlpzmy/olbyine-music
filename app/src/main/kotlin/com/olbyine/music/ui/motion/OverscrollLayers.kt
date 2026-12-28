package com.olbyine.music.ui.motion

import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.OverscrollEffect
import androidx.compose.foundation.OverscrollFactory
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import kotlin.math.exp

/**
 * M2（规划B）/ M3（规划A）：元素级分层回弹。
 * OverscrollField 承接 IrisOverscrollEffect 的 (x,y) 位移；各层用 Modifier.overscrollLayer(weight) 按权重读取。
 * 权重：header 0.42 / 操作区 0.66 / 行 0.85+0.15·e^(−i/2.7) / 标题 0.52（保留）。
 */
internal const val OVERSCROLL_TIERED_ENABLED = true
internal const val OVERSCROLL_WEIGHT_TITLE = 0.52f
internal const val OVERSCROLL_WEIGHT_HEADER = 0.42f
internal const val OVERSCROLL_WEIGHT_ACTIONS = 0.66f
internal const val OVERSCROLL_ROW_WEIGHT_BASE = 0.85f
internal const val OVERSCROLL_ROW_WEIGHT_EXTRA = 0.15f
internal const val OVERSCROLL_ROW_DEPTH_LAMBDA = 2.7f

internal fun overscrollRowWeight(index: Int): Float =
    OVERSCROLL_ROW_WEIGHT_BASE + OVERSCROLL_ROW_WEIGHT_EXTRA * exp(-index.coerceAtLeast(0) / OVERSCROLL_ROW_DEPTH_LAMBDA)

@Stable
internal class OverscrollField {
    var offset by mutableStateOf(Offset.Zero)
        private set
    var layered: Boolean = true
    var owner: Any? = null
        private set

    fun update(owner: Any, x: Float, y: Float) {
        if (x == offset.x && y == offset.y) return
        this.owner = owner
        offset = Offset(x, y)
    }

    fun reset() {
        owner = null
        offset = Offset.Zero
    }
}

internal val LocalOverscrollField = compositionLocalOf<OverscrollField?> { null }

internal class LayeredOverscrollFactory(private val field: OverscrollField) : OverscrollFactory {
    override fun createOverscrollEffect(): OverscrollEffect = IrisOverscrollEffect(field)
    override fun hashCode(): Int = 29
    override fun equals(other: Any?): Boolean = other is LayeredOverscrollFactory && other.field === field
}

/**
 * 列表页作用域：为该子树提供局部 LayeredOverscrollFactory 与 OverscrollField；
 * 页面内容里的 Modifier.overscrollLayer(weight) 读取同一 field。
 */
@Composable
internal fun LayeredOverscroll(content: @Composable () -> Unit) {
    if (!OVERSCROLL_TIERED_ENABLED) {
        content()
        return
    }
    val field = remember { OverscrollField() }
    val factory = remember(field) { LayeredOverscrollFactory(field) }
    CompositionLocalProvider(
        LocalOverscrollFactory provides factory,
        LocalOverscrollField provides field,
    ) { content() }
}

internal fun Modifier.overscrollLayer(
    weight: Float,
    tag: String = "",
    enabled: Boolean = OVERSCROLL_TIERED_ENABLED,
): Modifier = composed {
    if (!enabled) return@composed this
    val field = LocalOverscrollField.current ?: return@composed this
    graphicsLayer {
        val dy = field.offset.y * weight
        translationX = field.offset.x * weight
        translationY = dy
        if (tag.isNotEmpty() && dy != 0f) MotionTelemetry.layer(tag, dy)
    }
}