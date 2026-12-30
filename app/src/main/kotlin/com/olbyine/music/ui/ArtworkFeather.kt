package com.olbyine.music.ui

import androidx.compose.ui.graphics.Color

/**
 * R3-FIX6：全屏封面的上下缘羽化曲线由页面与飞行封面共用。
 * 飞行封面从第一帧起就套用同一组归一化 stops，避免“先硬边棱角、交接才出现羽化”的抽动。
 */
internal val FULL_COVER_SMOOTH_CURVE = (0..10).map { i ->
    val t = i / 10f
    t to t * t * t * (t * (t * 6f - 15f) + 10f)
}

/** 封面底部渐变（以及渐进模糊）开始的位置，占封面高度的比例。 */
internal fun fullCoverFadeStart(fadePx: Float?, height: Float): Float =
    fadePx?.let { (1f - it / height).coerceIn(.4f, .97f) } ?: .45f

/** 顶部羽化带占封面高度的比例（0 表示贴顶不羽化）。 */
internal fun fullCoverTopFeatherFraction(topPx: Float, heightPx: Float): Float =
    if (topPx > 0f && heightPx > 0f) (topPx / heightPx).coerceAtMost(.35f) else 0f

/** 渐进模糊的曲线，约为 t^1.6，比颜色稍早一点糊起来，让颜色盖上去时边缘已经是软的。 */
internal val FULL_COVER_BLUR_CURVE = listOf(0f to 0f, .2f to .08f, .4f to .23f, .6f to .44f, .8f to .7f, 1f to 1f)

/** R3-FIX11：贴顶动态封面的顶栏暗角强度；页面与飞行封面共用，避免 p=1 换手时顶部突然压暗。 */
internal const val FULL_COVER_TOP_SCRIM_ALPHA = .22f

/** 与 FullBleedArtwork 同源的 DstIn 渐隐梯度；bottomStart>=1 表示该页面无羽化。 */
internal fun fullCoverFeatherStops(topEdge: Float, bottomStart: Float): Array<Pair<Float, Color>> {
    if (bottomStart >= .9999f) return arrayOf(0f to Color.Black)
    val stops = mutableListOf<Pair<Float, Color>>()
    if (topEdge > 0f) {
        FULL_COVER_SMOOTH_CURVE.forEach { (t, a) -> stops += (topEdge * t) to Color.Black.copy(alpha = a) }
    } else {
        stops += 0f to Color.Black
    }
    val fadeStart = bottomStart.coerceIn(0f, 1f)
    val span = 1f - fadeStart
    FULL_COVER_SMOOTH_CURVE.forEach { (t, a) -> stops += (fadeStart + span * t) to Color.Black.copy(alpha = 1f - a) }
    return stops.toTypedArray()
}


/**
 * R3-FIX11：底部渐进模糊层的 DstIn 遮罩（与 FullBleedArtwork 完全同源）。
 * 旧版只有页面封面画这层模糊，飞行封面不画；展开末段换手到页面封面那一帧，封面下缘突然变糊，形成割裂。
 */
internal fun fullCoverBlurStops(bottomStart: Float): Array<Pair<Float, Color>> {
    val start = bottomStart.coerceIn(0f, 1f)
    return arrayOf<Pair<Float, Color>>(0f to Color.Transparent) +
        FULL_COVER_BLUR_CURVE.map { (t, a) ->
            (start + (1f - start) * t) to Color.Black.copy(alpha = a)
        }.toTypedArray()
}
