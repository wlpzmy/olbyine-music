package com.olbyine.music.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableStateOf
import com.olbyine.music.ui.motion.SilkTuning
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.composed
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned

/**
 * S2：转场窗口（可观察 State，只供 graphicsLayer / draw / snapshotFlow 读取，不参与组合读）。
 * PAGE_TRANSITION_GATING_ENABLED=false 时所有 Provider 退化为恒 false（无降级）。
 */
internal const val PAGE_TRANSITION_GATING_ENABLED = true

private val TransitionInactive: State<Boolean> = mutableStateOf(false)
internal val LocalPageTransitionActive: ProvidableCompositionLocal<State<Boolean>> = compositionLocalOf { TransitionInactive }

private val ZeroOverdrag: State<Float> = mutableStateOf(0f)
internal val LocalSheetOverdrag: ProvidableCompositionLocal<State<Float>> = compositionLocalOf { ZeroOverdrag }

/** 读当前是否处于转场窗口（只在组合内使用；switch 关闭恒 false）。 */
@Composable
internal fun pageTransitionActive(): Boolean =
    if (PAGE_TRANSITION_GATING_ENABLED) LocalPageTransitionActive.current.value else false

/** S2：模糊降级桥（转场窗口内使用 fallback 纯色/无 renderEffect）。 */
@Composable
internal fun transitionEffectBypassed(): Boolean =
    if (!PAGE_TRANSITION_GATING_ENABLED) false
    else when {
        SilkTuning.BLUR_DURING_TRANSITION && SilkTuning.SHIMMER_DURING_TRANSITION -> false
        else -> LocalPageTransitionActive.current.value
    }

/** S/M 探针锚点（规划B C-32）：布局变化时把控件 root 矩形写入 MotionTelemetry.anchors（原 TransitionProbe.kt 并入，控制新增 main 文件数≤10）。 */
internal fun Modifier.layoutAnchor(key: String): Modifier = composed {
    onGloballyPositioned { coords ->
        val r = coords.boundsInRoot()
        com.olbyine.music.ui.motion.MotionTelemetry.anchor(key, r.left, r.top, r.right, r.bottom)
    }
}
