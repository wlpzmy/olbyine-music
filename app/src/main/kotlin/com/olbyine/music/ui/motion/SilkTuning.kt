package com.olbyine.music.ui.motion

/**
 * R3 compatibility facade. The old S/M switches (VISUAL-ENVELOPE / CONTENT_OVERSCROLL_ENABLED /
 * PLAYER_OVERDRAG_LAYERED) were removed together with their features; this object only forwards
 * the approved R3 rollback switches.
 */
internal object SilkTuning {
    const val BLUR_DURING_TRANSITION = false
    const val GLASS_DURING_TRANSITION = false
    const val OFFSCREEN_FADE_DURING_TRANSITION = true  // R3-FIX5：头图边缘羽化在转场全程生效，不再落定才出现
    const val SHIMMER_DURING_TRANSITION = false
    const val BOOST_REFRESH_DURING_TRANSITION = true
    const val STABLE_HEADER_GEOMETRY = true
    const val LIBRARY_DRILL_FADE_ONLY = true
    const val BOUNCE_CARDS_OPEN_MODE = "FINAL_STATE"
    const val PREFETCH_ON_PRESS = true

    const val OVERSCROLL_TIERED_ENABLED = IrisSwitches.OVERSCROLL_TIERED_ENABLED
    const val IRIS_FLING_ENABLED = IrisSwitches.IRIS_FLING_ENABLED
    const val IRIS_EDGE_HAPTIC = IrisSwitches.IRIS_EDGE_HAPTIC
    const val PAGE_TINT_ENABLED = IrisSwitches.PAGE_TINT_ENABLED
    const val PAGE_TINT_WALLPAPER_ENABLED = IrisSwitches.PAGE_TINT_WALLPAPER_ENABLED
    const val PAGE_TRANSITION_MODE = IrisSwitches.PAGE_TRANSITION_MODE
    const val PAGE_REVEAL_STAGGER_ENABLED = IrisSwitches.PAGE_REVEAL_STAGGER_ENABLED
    const val SHEET_MORPH_ENABLED = IrisSwitches.SHEET_MORPH_ENABLED
    const val SHEET_DRAG_RAW_PROGRESS = IrisSwitches.SHEET_DRAG_RAW_PROGRESS
    const val SHEET_OPEN_ARTWORK_BOUNCE = IrisSwitches.SHEET_OPEN_ARTWORK_BOUNCE
    const val TOUCH_MOTION_ENABLED = IrisSwitches.TOUCH_MOTION_ENABLED
    const val BOTTOM_NAV_PILL_MOTION = IrisSwitches.BOTTOM_NAV_PILL_MOTION
    const val TOUCH_GLOW_ENABLED = IrisSwitches.TOUCH_GLOW_ENABLED
    const val EXPOSE_COLOR_ENABLED = IrisSwitches.EXPOSE_COLOR_ENABLED
}