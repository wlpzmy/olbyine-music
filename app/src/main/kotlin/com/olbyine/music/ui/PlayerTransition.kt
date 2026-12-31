package com.olbyine.music.ui

import androidx.compose.ui.geometry.Rect
import com.olbyine.music.ui.motion.ARTWORK_BOUNCE_DAMPING
import com.olbyine.music.ui.motion.ARTWORK_BOUNCE_MAX
import com.olbyine.music.ui.motion.ARTWORK_BOUNCE_RESPONSE
import com.olbyine.music.ui.motion.IrisSwitches
import com.olbyine.music.ui.motion.PAGE_PARALLAX
import com.olbyine.music.ui.motion.SHEET_CONTENT_ALPHA_END
import com.olbyine.music.ui.motion.SHEET_CONTENT_ALPHA_START
import com.olbyine.music.ui.motion.SHEET_MINI_FADE_SPAN
import com.olbyine.music.ui.motion.SHEET_MINI_FADE_START
import com.olbyine.music.ui.motion.SHEET_OVERDRAG_COEFF
import com.olbyine.music.ui.motion.SHEET_OVERDRAG_LIMIT_DP
import com.olbyine.music.ui.motion.lerpRect
import com.olbyine.music.ui.motion.smoothstep
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin

/**
 * R3-FIX6：飞行封面与播放卡片（playerPanelRect）共用同一进度 p 与同一组四边线性插值。
 * 旧版 size=p^2 / center=p^3 / bottom=p^2.75 让封面明显滞后于卡片边缘，视觉上像两个独立图层；
 * 改为四边同 p 线性后，封面边缘与卡片边缘始终同一比例推进，末段与页头/页面封面同矩形交接。
 */
internal fun playerArtworkRect(progress: Float, mini: Rect, full: Rect): Rect =
    lerpRect(mini, full, progress.coerceIn(0f, 1f))

/**
 * R3-FIX16：收起终末/展开起始的玻璃交接窗口从 .46 收紧到 .08。
 * .46 时整张卡片会以大尺寸半透明玻璃停留 2-3 帧，源网格透过玻璃形成明显“透视重影/透明卡片”，
 * 随后又突然换成不透明深色背景（录屏 427→429）。收紧到 .08 后只在卡片仍接近迷你条大小时交接，
 * 首帧（30fps p≈.07）底色已 nearly opaque，既保持 p=0 与静态迷你条逐像素一致，也不再出现大玻璃块。
 */
internal const val PLAYER_GLASS_HANDOFF_SPAN = .08f

/** R3-FIX11/R3-FIX16：整页底色在收起终末段 smoothstep 淡出/展开段快速淡入；p≥.08 恒为 1。 */
internal fun playerBackdropAlpha(progress: Float): Float =
    smoothstep(progress.coerceIn(0f, 1f) / PLAYER_GLASS_HANDOFF_SPAN)

/**
 * R3-FIX11/R3-FIX16：迷你玻璃表面在 p<.08 待命（几何跟随卡片矩形），由上层底色 alpha 连续显露；
 * p≥.08 时底色已不透明完全盖住它，关掉绘制以免空耗玻璃采样。
 */
internal fun playerMiniSurfaceAlpha(progress: Float): Float =
    if (progress.coerceIn(0f, 1f) < PLAYER_GLASS_HANDOFF_SPAN) 1f else 0f


/** R3-FIX11：收起/展开时迷你玻璃表面始终铺满当前卡片矩形；p=0 精确等于迷你条矩形，杜绝固定尺寸露边。 */
internal fun playerMiniSurfaceRect(progress: Float, mini: Rect, hostW: Float, hostH: Float): Rect =
    playerPanelRect(progress, mini, hostW, hostH)

internal const val SHEET_CLOSE_THRESHOLD = 0.5f
internal fun sheetReleaseClose(value: Float): Boolean = value < SHEET_CLOSE_THRESHOLD

internal const val SHEET_FLING_CLOSE_DP_S = 700f
internal const val SHEET_FLING_OPEN_DP_S = 700f
internal const val SHEET_FLING_CLOSE_MIN_DRAG_FRAC = 0.06f
internal const val SHEET_FLING_OPEN_MIN_DRAG_FRAC = 0.05f
internal const val SHEET_VELOCITY_CLAMP_DP_S = 20_000f
internal const val SHEET_SWIPE_DECISION_ENABLED = true
internal const val SHEET_SETTLE_VELOCITY_CLAMP = 4f

/**
 * The single close decision (mixed: position + velocity + dragged fraction).
 * value>1 never closes; down >=700dp/s and dragged >=6% closes; up <=-700dp/s and pulled >=5% stays;
 * otherwise position < .5 closes.
 */
internal fun sheetReleaseCloseMixed(value: Float, velocityY: Float, density: Float): Boolean {
    if (value > 1f) return false
    val d = density.coerceAtLeast(0.1f)
    val v = (velocityY / d).coerceIn(-SHEET_VELOCITY_CLAMP_DP_S, SHEET_VELOCITY_CLAMP_DP_S)
    val draggedFrac = (1f - value).coerceIn(0f, 1f)
    if (v >= SHEET_FLING_CLOSE_DP_S && draggedFrac >= SHEET_FLING_CLOSE_MIN_DRAG_FRAC) return true
    if (v <= -SHEET_FLING_OPEN_DP_S && draggedFrac >= SHEET_FLING_OPEN_MIN_DRAG_FRAC) return false
    return sheetReleaseClose(value)
}

internal const val SHEET_OVERDRAG_COEFFICIENT = SHEET_OVERDRAG_COEFF

/** Drag 1:1 below 1; above 1 the extra is rubber-banded (72dp, 0.55). */
internal fun playerSheetDragProgress(
    start: Float,
    distance: Float,
    touchSlop: Float,
    travel: Float,
    overLimitPx: Float = 0f,
): Float {
    val t = travel.coerceAtLeast(1f)
    val raw = start - (distance - touchSlop) / t
    if (raw <= 0f) return 0f
    if (raw <= 1f) return raw
    val limit = if (overLimitPx > 0f) overLimitPx else SHEET_OVERDRAG_LIMIT_DP * t / 3f
    if (limit <= 0f) return 1f
    return 1f + rubberband((raw - 1f) * t, limit, SHEET_OVERDRAG_COEFF) / t
}

internal fun sheetOverdragPx(raw: Float, travelPx: Float): Float =
    ((raw - 1f).coerceAtLeast(0f) * travelPx.coerceAtLeast(1f))

/** Panel rectangle for the player: four independent edges from the mini card to the host. */
internal fun playerPanelRect(progress: Float, mini: Rect, hostW: Float, hostH: Float): Rect {
    val p = progress.coerceIn(0f, 1f)
    return Rect(
        left = mini.left + (0f - mini.left) * p,
        top = mini.top + (0f - mini.top) * p,
        right = mini.right + (hostW.coerceAtLeast(1f) - mini.right) * p,
        bottom = mini.bottom + (hostH.coerceAtLeast(1f) - mini.bottom) * p,
    )
}

/** Content (title/progress/controls) fades in smoothly between p=.12 and p=.46. */
internal fun playerContentAlpha(progress: Float): Float =
    smoothstep((progress.coerceIn(0f, 1f) - SHEET_CONTENT_ALPHA_START) / (SHEET_CONTENT_ALPHA_END - SHEET_CONTENT_ALPHA_START))

/**
 * R3-FIX3：迷你条 chrome 的透明度。p=0 为 1；p=.02→.16 内淡出到 0，
 * 早于 playerContentAlpha 的 .12→.46 淡入，展开/收回时迷你条标题与播放页标题不会同屏叠加。
 */
internal fun playerMiniChromeAlpha(progress: Float): Float =
    1f - smoothstep((progress.coerceIn(0f, 1f) - SHEET_MINI_FADE_START) / SHEET_MINI_FADE_SPAN)

/**
 * 播放卡片展开/收回时，页面内容整体跟随卡片顶边平移（p=0 在迷你条位置，p=1 回到 0）。
 * 这样顶部折叠栏、页头、标题、封面与控件始终按最终版式咬合在卡片内，避免内容固定屏幕上被卡片
 * 裁出半截（控件残片、双标题错位）。
 */
internal fun playerContentOffsetY(progress: Float, miniTop: Float): Float =
    miniTop * (1f - progress.coerceIn(0f, 1f))

/**
 * R3-FIX7：封面单实例硬交接（不再交叉淡入）。
 * 转场/拖拽帧：封面只归 PlayerSheet 的飞行 overlay 绘制，页面自己的封面整块不绘制；
 * 落定（p 达到精确的 1，或越界回弹 p>1）且手指已松：只画页面封面，飞行 overlay alpha=0。
 * 两个 alpha 严格互补且只有 0/1，任何一帧最多存在一个可见封面，杜绝双封面叠加。
 *
 * R3-FIX8：落定阈值从 .999 收紧到 1f。弹簧结束时 SpringValue 会精确写入 1f，
 * 此时飞行矩形 playerArtworkRect(1f)=目标矩形，尺寸/位置/圆角/羽化与页面封面零残差，
 * 消除 .999→1 仍有的亚像素/1px 末帧跳变。
 */
internal const val PLAYER_ARTWORK_SETTLE_P = 1f

/** R3-FIX9：全屏封面暂停时叠的 18% 黑遮罩；飞行封面与页面封面必须按同一进度 p 使用同一份压暗。 */
internal const val FULL_COVER_PAUSE_DIM = .18f

internal fun fullCoverRestingDim(playing: Boolean): Float =
    if (playing) 0f else FULL_COVER_PAUSE_DIM

/**
 * R3-FIX9：封面压暗从迷你封面 0 随展开进度 p 线性到静止值，飞行封面与页面封面在 p=1 完全相等。
 * 旧版只在页面封面绘制时突然叠上 .18 黑遮罩，落定换手那一帧整张封面突暗 18%（录屏 82% 亮度单帧跳变）。
 */
internal fun playerArtworkDimAlpha(progress: Float, restingDim: Float): Float =
    restingDim.coerceIn(0f, 1f) * progress.coerceIn(0f, 1f)

internal fun playerArtworkOnPage(progress: Float, dragging: Boolean): Boolean =
    !dragging && progress >= PLAYER_ARTWORK_SETTLE_P

/**
 * R3-FIX8：播放页布局安全区稳定值的纯函数部分。
 * 全屏隐藏系统栏时 WindowInsets.statusBars 会先随动画降到 0，随后 keepClearOfCutout 再把挖孔高度补回
 * （本机录屏里落定帧顶栏与封面因此整体下跳 61px）。布局不能消费会跳变的可见性 insets：
 * 顶部固定取「忽略显隐的状态栏高度」与「物理挖孔高度」的较大值，底部固定取忽略显隐的导航栏高度。
 */
internal fun stablePlayerTopInsetPx(statusBarPx: Int, cutoutPx: Int): Int =
    maxOf(statusBarPx, cutoutPx).coerceAtLeast(0)

internal fun stablePlayerBottomInsetPx(navBarPx: Int): Int =
    navBarPx.coerceAtLeast(0)

internal fun playerFlightArtworkAlpha(progress: Float, dragging: Boolean): Float =
    if (playerArtworkOnPage(progress, dragging)) 0f else 1f

internal fun playerPageArtworkAlpha(progress: Float, dragging: Boolean): Float =
    if (playerArtworkOnPage(progress, dragging)) 1f else 0f

/** Page stack non-hero slides in from the right over a 30% parallax base. */
internal fun pageSlideInX(p: Float, width: Float): Float = (1f - p.coerceIn(0f, 1f)) * width
internal fun pageBaseParallaxX(p: Float, width: Float): Float = -PAGE_PARALLAX * width * p.coerceIn(0f, 1f)

/** Small cover-layer settle bounce (<=1.5%), only after the page has landed. */
internal fun artworkMicroBounceScale(
    tSeconds: Float,
    enabled: Boolean = IrisSwitches.SHEET_OPEN_ARTWORK_BOUNCE,
    reduceMotion: Boolean = false,
): Float {
    if (!enabled || reduceMotion || tSeconds <= 0f || tSeconds >= 0.60f) return 1f
    val omega = (2.0 * Math.PI / ARTWORK_BOUNCE_RESPONSE).toFloat()
    val zeta = ARTWORK_BOUNCE_DAMPING
    val wd = omega * kotlin.math.sqrt(1f - zeta * zeta)
    fun raw(t: Float): Float = exp(-zeta * omega * t) * sin(wd * t)
    val peakAt = kotlin.math.atan2(wd, zeta * omega) / wd
    val peak = abs(raw(peakAt)).coerceAtLeast(1e-4f)
    return 1f + ARTWORK_BOUNCE_MAX * (raw(tSeconds) / peak)
}