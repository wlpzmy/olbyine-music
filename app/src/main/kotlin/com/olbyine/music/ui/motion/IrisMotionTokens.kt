/*
 * Copyright 2026 Markus-Q (ColorOS-17-Jetpack-Compose)
 * Upstream: https://github.com/Markus-Q/ColorOS-17-Jetpack-Compose
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 *
 * Modified for Olbyine (R3, 2026-12-29):
 *   - single source of Iris motion constants/switches for the R3 upgrade;
 *   - page/sheet/hero/touch numbers copied from the upstream @ 6eecaf8 and the approved plans.
 */
package com.olbyine.music.ui.motion

import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.spring

/** Iris spring expressed by response (s), damping ratio and visibility threshold. */
data class IrisSpring(
    val response: Float,
    val dampingRatio: Float,
    val visibilityThreshold: Float = 0.0002f,
) {
    val omega: Float get() = (2.0 * Math.PI / response).toFloat()
    val stiffness: Float get() = omega * omega
    fun spec(): SpringSpec<Float> = spring(stiffness = stiffness, dampingRatio = dampingRatio, visibilityThreshold = visibilityThreshold)
}

internal fun irisSpring(
    response: Float,
    damping: Float,
    visibilityThreshold: Float = 0.0002f,
): IrisSpring = IrisSpring(response, damping, visibilityThreshold)

// ---- page stack ----
internal const val PAGE_PUSH_RESPONSE = 0.28f
internal const val PAGE_POP_RESPONSE = 0.35f
internal const val PAGE_GESTURE_RESPONSE = 0.31f
internal const val PAGE_DAMPING = 1.0f
internal const val PAGE_VISIBILITY = 0.0002f
internal const val PAGE_PARALLAX = 0.30f
internal const val SCRIM_ALPHA = 0.5f
internal const val SCRIM_DURATION_MS = 185
internal const val SCRIM_DELAY_MS = 30

// ---- bottom sheet ----
internal const val SHEET_OPEN_STIFFNESS = 196f
internal const val SHEET_CLOSE_STIFFNESS = 272f
internal const val SHEET_RETURN_STIFFNESS = 169f
internal const val SHEET_RETURN_DAMPING = 1.2f
internal const val SHEET_OVERDRAG_LIMIT_DP = 72f
internal const val SHEET_OVERDRAG_COEFF = 0.55f
internal const val SHEET_CONTENT_ALPHA_START = 0.12f
internal const val SHEET_CONTENT_ALPHA_END = 0.46f
internal const val SHEET_HANDOFF_START = 0.86f
internal const val SHEET_HANDOFF_SPAN = 0.14f
/** 播放页飞行封面与页面封面交接：页面内容随卡片平移，仅在卡片几乎落位（.985→1）时换手。 */
internal const val PLAYER_ARTWORK_HANDOFF_START = 0.985f
internal const val PLAYER_ARTWORK_HANDOFF_SPAN = 0.015f
/** R3-FIX3：迷你条 chrome 在展开起始段先淡出，页面内容 .12 后才淡入，两套文字不再同屏叠影。 */
internal const val SHEET_MINI_FADE_START = 0.02f
internal const val SHEET_MINI_FADE_SPAN = 0.14f
/** R3-FIX3：展开/收回时播放页底色在 p=.06 前就完全不透明，收回末段也不透出底页。 */
internal const val SHEET_BG_ALPHA_GATE = 0.06f
internal const val ARTWORK_BOUNCE_MAX = 0.015f
internal const val ARTWORK_BOUNCE_RESPONSE = 0.30f
internal const val ARTWORK_BOUNCE_DAMPING = 0.88f

// ---- hero / playlist ----
internal const val HERO_CORNER_START_DP = 16f
internal const val HERO_COVER_CORNER_END_DP = 20f
internal const val HERO_CHROME_START = 0.06f
internal const val HERO_CHROME_SPAN = 0.30f
internal const val HERO_ROW_START = 0.14f
internal const val HERO_ROW_STAGGER = 0.015f
internal const val HERO_ROW_SPAN = 0.32f
internal const val HERO_ROW_RISE_DP = 12f
/**
 * R3-FIX16：Hero 背景层与内容层分层显现——
 * - 页底玻璃背景在 .08 内铺满（首帧即几乎不透明，杜绝源网格/文字透过半透页）；
 * - 页内内容按 .55 平滑淡入，因为底下已是不透明同源玻璃底，不会再出现“文字叠文字”重影。
 */
internal const val HERO_PAGE_BACKDROP_ALPHA_SPAN = 0.08f
internal const val HERO_PAGE_ALPHA_SPAN = 0.55f
/** R3-FIX9：Hero 展开第一帧的页内元素可见度下限，首帧就有标题/按钮/行内容，不出现白屏空白页。 */
internal const val HERO_FIRST_FRAME_ALPHA = 0.88f
internal const val HERO_CLIP_EPS = 0.9995f
internal const val HERO_PAGE_COVER_DP = 112f
internal const val OVERSCROLL_MAX_BOUNCE_DP = 106.7f

// ---- touch / glow / haptics ----
internal const val TOUCH_GLOW_STRENGTH = 0.135f
internal const val TOUCH_GLOW_RADIUS_DP = 140f
internal const val IRIS_EDGE_TICK_SPEED = 1500f
internal const val IRIS_EDGE_TICK_DP = 4f
internal const val PULL_GAIN_SCALE = 1.0f

internal fun irisPagePush(): IrisSpring = irisSpring(PAGE_PUSH_RESPONSE, PAGE_DAMPING, PAGE_VISIBILITY)
internal fun irisPagePop(): IrisSpring = irisSpring(PAGE_POP_RESPONSE, PAGE_DAMPING, PAGE_VISIBILITY)
internal fun irisPageGesture(): IrisSpring = irisSpring(PAGE_GESTURE_RESPONSE, PAGE_DAMPING, PAGE_VISIBILITY)
internal fun irisSheetOpen(): IrisSpring = irisSpring((2.0 * Math.PI / Math.sqrt(SHEET_OPEN_STIFFNESS.toDouble())).toFloat(), 1f)
internal fun irisSheetClose(): IrisSpring = irisSpring((2.0 * Math.PI / Math.sqrt(SHEET_CLOSE_STIFFNESS.toDouble())).toFloat(), 1f)
internal fun irisSheetReturn(): IrisSpring = irisSpring((2.0 * Math.PI / Math.sqrt(SHEET_RETURN_STIFFNESS.toDouble())).toFloat(), SHEET_RETURN_DAMPING)

/** R3 rollback switches: every stage can return to the smooth baseline without reverting unrelated stages. */
internal object IrisSwitches {
    const val OVERSCROLL_TIERED_ENABLED = false
    const val IRIS_FLING_ENABLED = true
    const val IRIS_EDGE_HAPTIC = true
    const val PAGE_TINT_ENABLED = true
    const val PAGE_TINT_WALLPAPER_ENABLED = true
    const val PAGE_TRANSITION_MODE = "IRIS"
    const val PAGE_REVEAL_STAGGER_ENABLED = true
    const val SHEET_MORPH_ENABLED = true
    const val SHEET_DRAG_RAW_PROGRESS = true
    const val SHEET_OPEN_ARTWORK_BOUNCE = true
    const val TOUCH_MOTION_ENABLED = true
    const val BOTTOM_NAV_PILL_MOTION = true
    const val TOUCH_GLOW_ENABLED = true
    const val EXPOSE_COLOR_ENABLED = true
}