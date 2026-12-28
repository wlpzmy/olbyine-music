package com.olbyine.music.ui.motion

/**
 * S/M 档全轮唯一开关表（规划A §4.1 / 规划B 附录A 合成）。
 * 每个开关都是 const val：置回旧值（false / "LEGACY" / "POSITION_ONLY"）即回 R1 行为。
 */
internal object SilkTuning {
    /** S1：松手判定策略。MIXED=位置+速度+已拖比例三元；POSITION_ONLY=回 R0 只看位置。 */
    const val SHEET_DISMISS_POLICY = "MIXED"
    /** S1：混合判定最小已拖距离（px），低于此值不认甩速。 */
    const val SHEET_DISMISS_MIN_FLICK_DRAG_PX = 36f

    /** S2：转场窗口内的四处特效降级（false=降级，true=常驻）。 */
    const val BLUR_DURING_TRANSITION = false
    const val GLASS_DURING_TRANSITION = false
    const val OFFSCREEN_FADE_DURING_TRANSITION = false
    const val SHIMMER_DURING_TRANSITION = false
    const val BOOST_REFRESH_DURING_TRANSITION = true

    /** S3：头部固定元素不跳位。 */
    const val STABLE_HEADER_GEOMETRY = true

    /** S4：本地库 drilled 轻量淡入 + BounceCards 终态直出。 */
    const val LIBRARY_DRILL_FADE_ONLY = true
    const val BOUNCE_CARDS_OPEN_MODE = "FINAL_STATE"

    /** M1：PageStack 窗口一体转场 / 本地库 drill 窗口。 */
    const val PAGE_TRANSITION_MODE = "WINDOW"
    const val LIBRARY_DRILL_WINDOW = true

    /** M2：按下预热预取。 */
    const val PREFETCH_ON_PRESS = true

    /** M3：列表元素级分层回弹。 */
    const val CONTENT_OVERSCROLL_ENABLED = true
    const val ROW_MODEL = "WEIGHTED"

    /** M4：播放页过拖分层。 */
    const val PLAYER_OVERDRAG_LAYERED = true

    /** M5：视觉包络（消长尾）。 */
    const val VISUAL_ENVELOPE = true
}