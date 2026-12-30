package com.olbyine.music.ui

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.offset

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.State
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import com.olbyine.music.ui.motion.SHEET_OVERDRAG_LIMIT_DP
import com.olbyine.music.ui.motion.MotionTelemetry
import kotlin.math.sqrt
import kotlin.math.roundToInt

// R0：播放页弹簧口径（单一来源，临界阻尼零过冲）。pager 仍用 damping=1f 不动。
internal const val SHEET_OPEN_DAMPING = 1.0f
internal const val SHEET_OPEN_STIFFNESS = 196f
internal const val SHEET_CLOSE_DAMPING = 1.0f
internal const val SHEET_CLOSE_STIFFNESS = 272f
/** R0：拖过头回位（过阻尼 1.2/169，无过冲）。 */
internal const val SHEET_RETURN_DAMPING = 1.2f
internal const val SHEET_RETURN_STIFFNESS = 169f
/** R0：临界阻尼收敛阈值（原 0.0005 → 0.0002，尾帧 snap ≤0.0002×行程）。 */
internal const val SHEET_SPRING_VISIBILITY = 0.0002f
internal val SHEET_RETURN_SPEC = SheetSpringSpec(SHEET_RETURN_DAMPING, SHEET_RETURN_STIFFNESS)
/** R1：歌词页 overscroll 关闭（A-8：整个 lyricsPage() 子树 provide null）；true 可恢复回滚。 */
internal const val LYRICS_OVERSCROLL_ENABLED = false

internal data class SheetSpringSpec(val dampingRatio: Float, val stiffness: Float)

/** 按目标方向选弹簧：to > 0.5 走打开参数，否则走关闭参数。 */
internal fun sheetSettleSpec(to: Float): SheetSpringSpec =
    if (to > 0.5f) SheetSpringSpec(SHEET_OPEN_DAMPING, SHEET_OPEN_STIFFNESS)
    else SheetSpringSpec(SHEET_CLOSE_DAMPING, SHEET_CLOSE_STIFFNESS)

@Stable
internal class SpringValue(initial: Float, private val scope: CoroutineScope) {
    var value by mutableFloatStateOf(initial)
        private set
    var target by mutableFloatStateOf(initial)
        private set
    var dragging by mutableStateOf(false)
        private set
    private var job: Job? = null

    fun drag(to: Float) {
        job?.cancel()
        job = null
        dragging = true
        value = to
        target = to
    }

    fun settle(to: Float, velocity: Float = 0f, stiffness: Float = 380f, onEnd: () -> Unit = {}, dampingRatio: Float = 1f) {
        job?.cancel()
        dragging = false
        target = to
        val start = value
        job = scope.launch {
            animate(
                initialValue = start,
                targetValue = to,
                initialVelocity = velocity,
                animationSpec = spring(dampingRatio = dampingRatio, stiffness = stiffness, visibilityThreshold = SHEET_SPRING_VISIBILITY),
            ) { current, _ -> value = current }
            value = to
            onEnd()
        }
    }

    /** R0：播放页用——按开/合方向选弹簧参数；拖过头回位可传 spec 覆盖（SHEET_RETURN_SPEC）。 */
    fun settleSheet(to: Float, velocity: Float = 0f, onEnd: () -> Unit = {}, spec: SheetSpringSpec? = null) {
        val s = spec ?: sheetSettleSpec(to)
        MotionTelemetry.settle(to, velocity, s.stiffness, s.dampingRatio)
        settle(to, velocity, s.stiffness, onEnd, s.dampingRatio)
    }

    fun prepare(to: Float) {
        job?.cancel()
        job = null
        dragging = false
        target = to
    }

    fun snap(to: Float) {
        job?.cancel()
        job = null
        dragging = false
        value = to
        target = to
    }
}

@Composable
internal fun rememberSpringValue(initial: Float): SpringValue {
    val scope = rememberCoroutineScope()
    return remember { SpringValue(initial, scope) }
}

internal class GestureExclusions {
    private val items = mutableSetOf<LayoutCoordinates>()
    fun add(coordinates: LayoutCoordinates) { items += coordinates }
    fun remove(coordinates: LayoutCoordinates) { items -= coordinates }
    fun contains(rootPoint: Offset): Boolean =
        items.any { it.isAttached && it.boundsInRoot().contains(rootPoint) }
}

internal val LocalGestureExclusions = staticCompositionLocalOf<GestureExclusions?> { null }

internal fun Modifier.excludeFromSheetGestures(): Modifier = composed {
    val registry = LocalGestureExclusions.current ?: return@composed this
    val holder = remember { arrayOfNulls<LayoutCoordinates>(1) }
    DisposableEffect(registry) {
        onDispose { holder[0]?.let(registry::remove); holder[0] = null }
    }
    onGloballyPositioned { coordinates ->
        if (holder[0] !== coordinates) {
            holder[0]?.let(registry::remove)
            holder[0] = coordinates
            registry.add(coordinates)
        }
    }
}

@Stable
internal class SharedArtworkState {
    internal var pageCoordinates: LayoutCoordinates? = null
    var ready by mutableStateOf(false)
    var bounds by mutableStateOf<Rect?>(null)
    var scale: State<Float> = mutableFloatStateOf(1f)
    var transitioning: () -> Boolean = { false }
    /** 展开后封面的圆角（像素）；为 null 时使用默认的封面圆角。全屏封面时为 0。 */
    var fullCornerPx by mutableStateOf<Float?>(null)
    /** 播放页展开进度（0 收起，1 完全展开），供全屏封面在动画末段与过渡封面交叉淡入。 */
    var progress: () -> Float = { 1f }
    /** R3-FIX7：true=页面封面是唯一实例（飞行 overlay alpha=0）；false=只画飞行 overlay，页面封面不绘制。 */
    var artworkOnPage: () -> Boolean = { true }
    /** R3-FIX6：全屏封面上下缘羽化的归一化位置，由 FullBleedArtwork 写入，飞行封面第一帧即复用。 */
    var featherTop by mutableFloatStateOf(0f)
    var featherBottomStart by mutableFloatStateOf(1f)
    /** R3-FIX9：全屏封面静止态压暗（暂停 .18 / 播放 0），由 FullBleedArtwork 写入；飞行封面按同一进度乘算。 */
    var restingDim by mutableFloatStateOf(0f)
    /** R3-FIX11：贴顶动态封面的顶栏暗角强度（否则 0），由 FullBleedArtwork 写入，飞行封面在羽化后复绘同一暗角。 */
    var fullCoverTopScrim by mutableFloatStateOf(0f)
    /** R3-FIX10：全屏播放页顶栏下载胶囊处于全屏封面分支（由 FullCoverPlayerBody 写入）。 */
    var fullCoverTopPill by mutableStateOf(false)
    /** R3-FIX10：页面内下载胶囊占位在播放页本地坐标中的边界（不含页面平移），供上层悬浮胶囊同步复绘。 */
    var topPillLocalRect by mutableStateOf<Rect?>(null)
    /** R3-FIX10：页面内下载胶囊的布局坐标，父级 pageCoordinates 尚未回调时用于实时换算本地占位。 */
    var topPillCoordinates: LayoutCoordinates? = null
}

private enum class DragAxis { UNDECIDED, SHEET, PAGER, REJECTED }

@Composable
internal fun PlayerSheetHost(
    sheet: SpringValue,
    pager: SpringValue,
    collapsedBounds: () -> Rect,
    collapsedArtworkBounds: () -> Rect?,
    collapsedCorner: androidx.compose.ui.unit.Dp = MiniCorner,
    lyricsAvailable: Boolean,
    shared: SharedArtworkState,
    onSheetReleased: (open: Boolean, velocity: Float) -> Unit,
    onPagerReleased: (page: Int, velocity: Float) -> Unit,
    background: @Composable () -> Unit,
    miniSurface: @Composable () -> Unit,
    miniRow: @Composable () -> Unit,
    artwork: (@Composable () -> Unit)?,
    playerPage: @Composable () -> Unit,
    /** R3-FIX10：全屏播放页顶栏下载胶囊的“上层复绘”槽位；飞行封面层之后绘制，保证胶囊不被封面羽化压住。 */
    topPillOverlay: (@Composable () -> Unit)? = null,
    lyricsPage: (@Composable () -> Unit)?,
    infoPage: (@Composable () -> Unit)? = null,
    overlay: @Composable (BackdropSource) -> Unit = {},
    gesturesEnabled: () -> Boolean = { true },
    split: Boolean = false,
    overlayActive: () -> Boolean = { true },
) {
    val exclusions = remember { GestureExclusions() }
    val contentSource = rememberBackdropSource()
    val hostCoordinates = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val currentRootBounds by rememberUpdatedState(collapsedBounds)
    val currentLyricsAvailable by rememberUpdatedState(lyricsAvailable)
    val currentInfoAvailable by rememberUpdatedState(infoPage != null)
    val currentSheetReleased by rememberUpdatedState(onSheetReleased)
    val currentPagerReleased by rememberUpdatedState(onPagerReleased)
    val currentGesturesEnabled by rememberUpdatedState(gesturesEnabled)
    val currentSplit by rememberUpdatedState(split)
    val density = LocalDensity.current
    val currentArtworkBounds by rememberUpdatedState(collapsedArtworkBounds)
    val currentBounds: () -> Rect = {
        val bounds = currentRootBounds()
        val origin = hostCoordinates[0]?.takeIf { it.isAttached }?.localToRoot(Offset.Zero) ?: Offset.Zero
        bounds.translate(-origin)
    }
    val miniCorner = with(density) { collapsedCorner.toPx() }
    val miniArtInset = with(density) { MiniArtInset.toPx() }
    val miniArtSize = with(density) { MiniArtSize.toPx() }
    val miniArtCorner = with(density) { OlbyineTokens.Corner.thumb.toPx() }
    val fullArtCorner = with(density) { OlbyineTokens.Corner.artwork.toPx() }
    shared.transitioning = { sheet.value < 0.999f || sheet.dragging }
    shared.progress = { sheet.value.coerceIn(0f, 1f) }
    shared.artworkOnPage = { playerArtworkOnPage(sheet.value, sheet.dragging) }
    val transitionActive = remember { derivedStateOf { sheet.value < 0.999f || sheet.dragging } }
    val overdragState = remember { derivedStateOf {
        if (sheet.dragging && sheet.value > 1f) sheetOverdragPx(sheet.value, currentBounds().top.coerceAtLeast(1f)) else 0f
    } }
    if (MotionTelemetry.enabled) {
        val ov = com.olbyine.music.ui.motion.playerOverdragLayers(
            overdragState.value, density.density, sheet.dragging, sheet.value,
        )
        MotionTelemetry.overdrag(ov.contentPx, ov.artworkPx, ov.backgroundPx)
    }
    var hostSize by remember { mutableStateOf(Size.Zero) }
    val edgePull = remember { mutableFloatStateOf(0f) }
    val edgeScope = rememberCoroutineScope()
    val edgeJob = remember { arrayOfNulls<Job>(1) }
    DisposableEffect(shared) {
        onDispose { shared.ready = false }
    }

    Box(
        Modifier
            .fillMaxSize()
            .onGloballyPositioned {
                hostCoordinates[0] = it
                hostSize = Size(it.size.width.toFloat(), it.size.height.toFloat())
                shared.ready = it.size.width > 0 && it.size.height > 0
            }
            .pointerInput(Unit) {
                val topRegion = 120.dp.toPx()
                val flingVelocity = 700.dp.toPx()
                val overLimitPx = SHEET_OVERDRAG_LIMIT_DP.dp.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    val rootPoint = hostCoordinates[0]?.takeIf { it.isAttached }?.localToRoot(down.position) ?: down.position
                    val downInExcluded = exclusions.contains(rootPoint)
                    if (downInExcluded && !SHEET_SWIPE_DECISION_ENABLED) return@awaitEachGesture
                    if (!currentGesturesEnabled()) return@awaitEachGesture
                    val page = kotlin.math.round(pager.value).toInt().coerceIn(-1, 1)
                    val offPlayer = page != 0 || (currentSplit && down.position.x > size.width / 2f)
                    val fromTop = down.position.y < topRegion
                    val tracker = VelocityTracker().apply { addPosition(down.uptimeMillis, down.position) }
                    var axis = DragAxis.UNDECIDED
                    var total = Offset.Zero
                    var claimedAt = Offset.Zero
                    var startValue = 0f
                    var towardMissing = false
                    var edgeDx = 0f
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.firstOrNull { it.id == down.id }
                        if (change == null || !change.pressed || event.changes.count { it.pressed } > 1) break
                        tracker.addPosition(change.uptimeMillis, change.position)
                        total += change.position - change.previousPosition
                        when (axis) {
                            DragAxis.UNDECIDED -> if (total.getDistance() > viewConfiguration.touchSlop) {
                                val horizontal = abs(total.x) > abs(total.y) * 1.15f
                                val vertical = abs(total.y) > abs(total.x) * 1.15f
                                axis = when {
                                    downInExcluded -> if (vertical && total.y > 0f) DragAxis.SHEET else DragAxis.REJECTED
                                    horizontal && page == 0 && total.x < 0f && currentLyricsAvailable -> DragAxis.PAGER
                                    horizontal && page == 0 && total.x > 0f && currentInfoAvailable -> DragAxis.PAGER
                                    horizontal && page == 1 && total.x > 0f -> DragAxis.PAGER
                                    horizontal && page == -1 && total.x < 0f -> DragAxis.PAGER
                                    vertical && total.y > 0f && (!offPlayer || fromTop) -> DragAxis.SHEET
                                    horizontal && page == 0 && !currentSplit -> {
                                        towardMissing = true
                                        edgeJob[0]?.cancel()
                                        DragAxis.PAGER
                                    }
                                    else -> DragAxis.REJECTED
                                }
                                if (axis == DragAxis.REJECTED) break
                                claimedAt = total
                                startValue = if (axis == DragAxis.SHEET) sheet.value else pager.value
                                if (axis == DragAxis.SHEET) {
                                    sheet.drag(playerSheetDragProgress(startValue, total.y, viewConfiguration.touchSlop, currentBounds().top, overLimitPx))
                                }
                                change.consume()
                            }
                            DragAxis.SHEET -> {
                                sheet.drag(playerSheetDragProgress(startValue, total.y, viewConfiguration.touchSlop, currentBounds().top, overLimitPx))
                                change.consume()
                            }
                            DragAxis.PAGER -> {
                                val dx = total.x - claimedAt.x
                                val low = if (page == 0 && currentInfoAvailable) -1f else page.coerceAtLeast(0).toFloat()
                                val high = if (page == 0 && currentLyricsAvailable) 1f else page.coerceAtMost(0).toFloat()
                                if (towardMissing) {
                                    edgeDx = dx
                                    edgePull.floatValue = rubberband(dx, size.width * .3f)
                                } else {
                                    val range = if (page == 0) low..high else minOf(page, 0).toFloat()..maxOf(page, 0).toFloat()
                                    pager.drag((startValue - dx / size.width.coerceAtLeast(1)).coerceIn(range))
                                }
                                change.consume()
                            }
                            DragAxis.REJECTED -> Unit
                        }
                    }
                    val velocity = tracker.calculateVelocity()
                    when (axis) {
                        DragAxis.SHEET -> {
                            val travel = currentBounds().top.coerceAtLeast(1f)
                            val v = (-velocity.y / travel).coerceIn(-SHEET_SETTLE_VELOCITY_CLAMP, SHEET_SETTLE_VELOCITY_CLAMP)
                            if (sheet.value > 1f) {
                                // 拖过头：不回写导航状态，只用 1.2/169 + 手指初速回位到 1
                                sheet.settleSheet(1f, v, spec = SHEET_RETURN_SPEC)
                            } else {
                                val draggedPx = total.y
                                val close = if (SHEET_SWIPE_DECISION_ENABLED) sheetReleaseCloseMixed(sheet.value, velocity.y, density.density) else sheetReleaseClose(sheet.value)
                                if (MotionTelemetry.enabled) MotionTelemetry.dismiss(close, sheet.value, velocity.y, draggedPx)
                                currentSheetReleased(!close, v)
                            }
                        }
                        DragAxis.PAGER -> if (towardMissing) {
                            val start = edgePull.floatValue
                            val handoff = velocity.x * rubberbandSlope(edgeDx, size.width * .3f)
                            edgeJob[0] = edgeScope.launch {
                                animate(start, 0f, initialVelocity = handoff, animationSpec = appleSpring(response = .35f)) { value, _ ->
                                    edgePull.floatValue = value
                                }
                            }
                        } else {
                            val perSecond = -velocity.x / size.width.coerceAtLeast(1)
                            val moved = pager.value - page
                            val direction = if (moved >= 0f) 1 else -1
                            val flung = if (direction > 0) velocity.x < -flingVelocity else velocity.x > flingVelocity
                            val flungBack = if (direction > 0) velocity.x > flingVelocity / 3f else velocity.x < -flingVelocity / 3f
                            val target = if (flung || (abs(moved) > 0.35f && !flungBack)) page + direction else page
                            currentPagerReleased(target.coerceIn(-1, 1), perSecond)
                        }
                        else -> Unit
                    }
                }
            },
    ) {
        CompositionLocalProvider(
            LocalPageTransitionActive provides transitionActive,
            LocalSheetOverdrag provides overdragState,
        ) {
        // P0-9：形状对象复用，graphicsLayer 每帧只改字段不新建
        val cardShape = remember { CardShape() }
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    MotionTelemetry.sheet(sheet.value, currentBounds().top.coerceAtLeast(1f))
                    val p = sheet.value.coerceIn(0f, 1f)
                    val rect = cardRect(p, currentBounds(), size)
                    cardShape.rect = rect
                    cardShape.radius = lerpFloat(miniCorner, 0f, p)
                    shape = cardShape
                    clip = p < 0.9995f
                },
        ) {
            // R3-FIX11：迷你玻璃表面的布局矩形跟随卡片四边同进度变化（不再固定迷你条尺寸），
            // 收起终末 p 0→.46 由上层整页底色连续淡出、逐步露出玻璃表面；p=0 与最终定格同矩形同圆角，
            // 既保留 R3-FIX6 杜绝固定尺寸白底露边的修复，又消除终末单帧换面割裂。
            Box(
                Modifier.layout { measurable, constraints ->
                    val pv = sheet.value.coerceIn(0f, 1f)
                    val host = Size(
                        hostSize.width.takeIf { it > 0f } ?: constraints.maxWidth.toFloat(),
                        hostSize.height.takeIf { it > 0f } ?: constraints.maxHeight.toFloat(),
                    )
                    val rect = playerMiniSurfaceRect(pv, currentBounds(), host.width, host.height)
                    val w = rect.width.roundToInt().coerceAtLeast(1)
                    val h = rect.height.roundToInt().coerceAtLeast(1)
                    val placeable = measurable.measure(Constraints.fixed(w, h))
                    layout(constraints.maxWidth, constraints.maxHeight) {
                        placeable.place(rect.left.roundToInt(), rect.top.roundToInt())
                    }
                },
            ) {
                Box(Modifier.fillMaxSize().graphicsLayer {
                    alpha = playerMiniSurfaceAlpha(sheet.value.coerceIn(0f, 1f))
                }) { miniSurface() }
            }
            androidx.compose.runtime.CompositionLocalProvider(LocalGestureExclusions provides exclusions) {
                val pagesLayer = Modifier.fillMaxSize().graphicsLayer {
                    val raw = sheet.value
                    val pv = raw.coerceIn(0f, 1f)
                    val od = if (sheet.dragging && raw > 1f) sheetOverdragPx(raw, currentBounds().top.coerceAtLeast(1f)) else 0f
                    val ov = com.olbyine.music.ui.motion.playerOverdragLayers(od, density.density, sheet.dragging, raw)
                    transformOrigin = TransformOrigin(0f, 0f)
                    scaleX = 1f
                    scaleY = 1f
                    translationX = 0f
                    translationY = -ov.contentPx
                    val alpha = playerContentAlpha(pv)
                    this.alpha = alpha
                    MotionTelemetry.sheetVisual(pv, alpha)
                    if (MotionTelemetry.enabled) MotionTelemetry.layer("sheet.content", translationY)
                }
                Box(Modifier.fillMaxSize().backdropSource(contentSource, enabled = overlayActive).graphicsLayer {
                    // R3-FIX11：底色按进度平滑淡入/淡出并与随卡片铺满的玻璃表面连续交接；不再在终末单帧换面。
                    alpha = playerBackdropAlpha(sheet.value)
                }) {
                Box(Modifier.fillMaxSize().graphicsLayer {
                    val raw = sheet.value
                    val od = if (sheet.dragging && raw > 1f) sheetOverdragPx(raw, currentBounds().top.coerceAtLeast(1f)) else 0f
                    val ov = com.olbyine.music.ui.motion.playerOverdragLayers(od, density.density, sheet.dragging, raw)
                    transformOrigin = TransformOrigin(0f, 0f)
                    scaleX = 1f
                    scaleY = 1f
                    translationX = 0f
                    translationY = -ov.backgroundPx
                    if (MotionTelemetry.enabled) MotionTelemetry.layer("sheet.bg", translationY)
                }) { background() }
                Box(pagesLayer) {
                Box(
                    (if (split) Modifier.fillMaxHeight().fillMaxWidth(.5f).clipToBounds() else Modifier.fillMaxSize())
                        .graphicsLayer {
                            // 内容随卡片顶边平移，顶部折叠栏/页头/控件与最终版式全程咬合（不再固定屏幕被卡片裁出残片）
                            translationY = playerContentOffsetY(sheet.value, currentBounds().top)
                        },
                ) {
                    if (infoPage != null) {
                        Box(
                            Modifier.fillMaxSize().graphicsLayer {
                                val q = (-pager.value).coerceIn(0f, 1f)
                                translationX = -(1f - q) * size.width * 0.3f
                                val scale = 0.94f + 0.06f * q
                                scaleX = scale
                                scaleY = scale
                                alpha = q
                            },
                        ) { infoPage() }
                    }
                    Box(
                        Modifier.fillMaxSize().graphicsLayer {
                            val q = pager.value.coerceIn(-1f, 1f)
                            translationX = -q * size.width + edgePull.floatValue
                            alpha = if (abs(q) >= .999f && !pager.dragging) 0f else 1f - abs(q) * 0.75f
                        },
                    ) { playerPage() }
                }
                }
                }
                if (lyricsPage != null) {
                    Box(pagesLayer) {
                        Box(
                            (if (split) Modifier.fillMaxHeight().fillMaxWidth(.5f).align(Alignment.CenterEnd)
                            else Modifier.fillMaxSize())
                                .graphicsLayer {
                                    translationY = playerContentOffsetY(sheet.value, currentBounds().top)
                                    if (!split) {
                                        val q = pager.value.coerceIn(0f, 1f)
                                        translationX = (1f - q) * size.width
                                        alpha = if (q <= .001f && !pager.dragging) 0f else 0.25f + 0.75f * q
                                    }
                                },
                        ) {
                            if (LYRICS_OVERSCROLL_ENABLED) lyricsPage()
                            else androidx.compose.runtime.CompositionLocalProvider(LocalOverscrollFactory provides null) { lyricsPage() }
                        }
                    }
                }
                overlay(contentSource)
            }
            val bounds = currentBounds()
            Box(
                Modifier
                    .size(with(density) { bounds.width.toDp() }, with(density) { bounds.height.toDp() })
                    .graphicsLayer {
                        val p = sheet.value.coerceIn(0f, 1f)
                        val rect = cardRect(p, currentBounds(), hostSize)
                        translationX = rect.left
                        translationY = rect.top
                        alpha = playerMiniChromeAlpha(p)
                    },
            ) { miniRow() }
            val full = shared.bounds
            val artworkShape = remember { RoundedCornerShapePx() }
            if (artwork != null && full != null && full.width > 0f) {
                Box(
                    Modifier
                        .size(with(density) { full.width.toDp() }, with(density) { full.height.toDp() })
                        .graphicsLayer {
                            val raw = sheet.value
                            val p = raw.coerceIn(0f, 1f)
                            val pagerOff = abs(pager.value) >= 0.5f
                            if (pagerOff) {
                                alpha = 0f
                                return@graphicsLayer
                            }
                            val mini = currentBounds()
                            val origin = hostCoordinates[0]?.takeIf { it.isAttached }?.localToRoot(Offset.Zero) ?: Offset.Zero
                            val miniArt = currentArtworkBounds()?.translate(-origin) ?: Rect(
                                mini.left + miniArtInset,
                                mini.center.y - miniArtSize / 2f,
                                mini.left + miniArtInset + miniArtSize,
                                mini.center.y + miniArtSize / 2f,
                            )
                            val coverScale = shared.scale.value
                            val targetWidth = full.width * coverScale
                            val targetHeight = full.height * coverScale
                            val target = Rect(
                                full.center.x - targetWidth / 2f,
                                full.center.y - targetHeight / 2f,
                                full.center.x + targetWidth / 2f,
                                full.center.y + targetHeight / 2f,
                            )
                            val rect = playerArtworkRect(p, miniArt, target)
                            val scaleValue = rect.width / full.width
                            // R3-FIX8：飞行封面到 p=1 精确交接前不做额外微回弹缩放，避免与页面封面 1.0x 之间出现末帧缩放差。
                            val micro = 1f
                            transformOrigin = TransformOrigin(0f, 0f)
                            scaleX = scaleValue * micro
                            scaleY = (rect.height / full.height) * micro
                            val odPx = if (sheet.dragging && raw > 1f) sheetOverdragPx(raw, currentBounds().top.coerceAtLeast(1f)) else 0f
                            val ov = com.olbyine.music.ui.motion.playerOverdragLayers(odPx, density.density, sheet.dragging, raw)
                            translationX = rect.left - pager.value * hostSize.width + edgePull.floatValue + (full.width * scaleValue * (1f - micro)) / 2f
                            translationY = rect.top - ov.artworkPx + (full.height * (rect.height / full.height) * (1f - micro)) / 2f
                            if (MotionTelemetry.enabled) MotionTelemetry.layer("sheet.artwork", translationY)
                            val corner = lerpFloat(miniArtCorner, shared.fullCornerPx ?: fullArtCorner, p) / (scaleValue * micro).coerceAtLeast(0.01f)
                            artworkShape.radiusPx = corner
                            shape = artworkShape
                            clip = true
                            compositingStrategy = CompositingStrategy.Offscreen
                            alpha = (playerFlightArtworkAlpha(raw, sheet.dragging) * (1f - abs(pager.value) * 2f)).coerceIn(0f, 1f)
                        }
                        .drawWithContent {
                            drawContent()
                            // R3-FIX9：与页面封面同一份压暗随同一进度 p 渐变；落定换手时两边 alpha 精确相等，
                            // 不再出现飞行封面亮、页面封面突然暗 18% 的单帧跳变。
                            val coverDim = playerArtworkDimAlpha(shared.progress(), shared.restingDim)
                            if (coverDim > 0f) drawRect(Color.Black.copy(alpha = coverDim))
                            // R3-FIX6：羽化从第一帧就有；与 FullBleedArtwork 用同一组归一化 stops，
                            // 末段交接时飞行封面与页面封面边缘形状完全一致。
                            drawRect(
                                Brush.verticalGradient(*fullCoverFeatherStops(shared.featherTop, shared.featherBottomStart)),
                                blendMode = BlendMode.DstIn,
                            )
                            // R3-FIX11：贴顶动态封面在羽化后复绘与 FullBleedArtwork 相同的顶栏暗角，换手无亮度差。
                            val topScrim = shared.fullCoverTopScrim
                            if (topScrim > 0f) {
                                drawRect(
                                    Brush.verticalGradient(
                                        0f to Color.Black.copy(alpha = topScrim),
                                        .12f to Color.Transparent,
                                    ),
                                )
                            }
                        },
                ) {
                    Box(Modifier.fillMaxSize()) {
                        artwork()
                        // R3-FIX11：与 FullBleedArtwork 同源的底部渐进模糊层。旧版飞行封面只画清晰图，
                        // p=1 换手到页面封面时下缘突然多出模糊带；现在两边同一层、同一遮罩，末段连续无跳变。
                        Box(
                            Modifier
                                .fillMaxSize()
                                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                                .drawWithContent {
                                    drawContent()
                                    drawRect(
                                        Brush.verticalGradient(*fullCoverBlurStops(shared.featherBottomStart)),
                                        blendMode = BlendMode.DstIn,
                                    )
                                },
                        ) {
                            Box(
                                Modifier
                                    .fillMaxSize()
                                    .blur(FULL_COVER_BLUR, BlurredEdgeTreatment.Rectangle),
                            ) { artwork() }
                        }
                    }
                }
            }
            // R3-FIX10：全屏播放页展开/拖拽期，顶栏下载胶囊在飞行封面之上按页面同一位置复绘。
            // 页面内原胶囊在转场期 alpha=0（保留布局占位），落定 p=1 后原位显示，全程只有一颗可见胶囊。
            if (topPillOverlay != null && shared.fullCoverTopPill) {
                PlayerTopPillOverlay(
                    shared = shared,
                    sheet = sheet,
                    densityPx = density.density,
                    miniTop = { currentBounds().top },
                    edgePull = { edgePull.floatValue },
                    content = topPillOverlay,
                )
            }
        }
        }
    }
}

/** R3-FIX10：把全屏播放页下载胶囊按页面内占位位置复绘在飞行封面之上；落定 p=1 后交给页面内原胶囊。 */
@Composable
private fun PlayerTopPillOverlay(
    shared: SharedArtworkState,
    sheet: SpringValue,
    densityPx: Float,
    miniTop: () -> Float,
    edgePull: () -> Float,
    content: @Composable () -> Unit,
) {
    val active by remember(shared) {
        derivedStateOf {
            playerContentAlpha(shared.progress()) > 0f && !shared.artworkOnPage()
        }
    }
    if (!active) return
    Box(
        Modifier
            .offset {
                val page = shared.pageCoordinates
                val pill = shared.topPillCoordinates
                val b = if (page != null && pill != null && page.isAttached && pill.isAttached) {
                    page.localBoundingBoxOf(pill, clipBounds = false)
                } else {
                    shared.topPillLocalRect ?: return@offset IntOffset.Zero
                }
                val raw = sheet.value
                val od = if (sheet.dragging && raw > 1f) sheetOverdragPx(raw, miniTop().coerceAtLeast(1f)) else 0f
                val ov = com.olbyine.music.ui.motion.playerOverdragLayers(od, densityPx, sheet.dragging, raw)
                // 与页面内胶囊所在层级同一条平移链：页内容贴卡片顶边 + 过拖位移 + 横向越界拉出。
                val dy = playerContentOffsetY(raw, miniTop()) - ov.contentPx
                IntOffset((b.left + edgePull()).roundToInt(), (b.top + dy).roundToInt())
            }
            .graphicsLayer { alpha = playerContentAlpha(shared.progress()) },
    ) { content() }
}

private fun lerpFloat(start: Float, end: Float, fraction: Float) = start + (end - start) * fraction

private fun cardRect(p: Float, mini: Rect, full: Size): Rect =
    playerPanelRect(p, mini, full.width, full.height)

private class CardShape : Shape {
    var rect: Rect = Rect.Zero
    var radius: Float = 0f
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val corner = CornerRadius(radius.coerceAtMost(rect.height / 2f).coerceAtLeast(0f))
        return Outline.Rounded(RoundRect(rect, corner))
    }
}

/** P0-9：按 px 圆角的可复用小形状，替代每帧新建的 RoundedCornerShape。 */
private class RoundedCornerShapePx : Shape {
    var radiusPx: Float = 0f
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        Outline.Rounded(RoundRect(0f, 0f, size.width, size.height, CornerRadius(radiusPx)))
}
