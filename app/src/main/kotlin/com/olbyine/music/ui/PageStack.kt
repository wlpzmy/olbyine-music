package com.olbyine.music.ui

import androidx.compose.ui.graphics.RectangleShape

import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.dp
import com.olbyine.music.ui.motion.CoverAnchorState
import com.olbyine.music.ui.motion.HERO_CLIP_EPS
import com.olbyine.music.ui.motion.LocalCoverAnchors
import com.olbyine.music.ui.motion.LocalHeroSourceKey
import com.olbyine.music.ui.motion.PlaylistHeroHost
import com.olbyine.music.ui.motion.PlaylistHeroSpec
import com.olbyine.music.ui.motion.PAGE_PARALLAX
import com.olbyine.music.ui.motion.SCRIM_ALPHA
import com.olbyine.music.ui.motion.MotionTelemetry
import com.olbyine.music.ui.motion.SilkTuning
import com.olbyine.music.ui.motion.LocalPageTransitioning
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal class TouchOrigin {
    var last: Offset = Offset.Unspecified
    var bounds: androidx.compose.ui.geometry.Rect? = null
    var boundsAt: Long = 0L

    fun press(rect: androidx.compose.ui.geometry.Rect) {
        bounds = rect
        boundsAt = android.os.SystemClock.uptimeMillis()
    }

    fun recentBounds(): androidx.compose.ui.geometry.Rect? =
        bounds?.takeIf { android.os.SystemClock.uptimeMillis() - boundsAt < 900 && it.width > 4f && it.height > 4f }
}

internal val AppTouchOrigin = TouchOrigin()

internal val LocalOverlayMiniInset = staticCompositionLocalOf { 0.dp }

internal fun Modifier.trackTouches(origin: TouchOrigin): Modifier = pointerInput(origin) {
    awaitPointerEventScope {
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            event.changes.forEach { change -> if (change.pressed && !change.previousPressed) origin.last = change.position }
        }
    }
}

private var nextPageId = 0L

// R0-2：PageStack 大面转场统一临界阻尼（零过冲）与 0.0002 收敛阈值。
internal const val PAGE_PUSH_RESPONSE = .28f      // k = (2π/.28)² = 503.55
internal const val PAGE_POP_RESPONSE = .35f       // k = 322.27
internal const val PAGE_GESTURE_RESPONSE = .31f   // k = 410.81
/** R3-FIX6：歌单 Hero 卡片展开/收回逻辑不变，只把弹簧放慢到可看清封面飞行。 */
internal const val PAGE_HERO_PUSH_RESPONSE = .46f
internal const val PAGE_HERO_POP_RESPONSE = .44f
internal const val PAGE_SPRING_DAMPING = 1f       // 临界阻尼：大面零过冲
internal const val PAGE_SPRING_VISIBILITY = 0.0002f

internal fun pagePushSpec(): SpringSpec<Float> =
    appleSpring(PAGE_PUSH_RESPONSE, PAGE_SPRING_DAMPING, PAGE_SPRING_VISIBILITY)
internal fun pagePopSpec(): SpringSpec<Float> =
    appleSpring(PAGE_POP_RESPONSE, PAGE_SPRING_DAMPING, PAGE_SPRING_VISIBILITY)
internal fun pageHeroPushSpec(): SpringSpec<Float> =
    appleSpring(PAGE_HERO_PUSH_RESPONSE, PAGE_SPRING_DAMPING, PAGE_SPRING_VISIBILITY)
internal fun pageHeroPopSpec(): SpringSpec<Float> =
    appleSpring(PAGE_HERO_POP_RESPONSE, PAGE_SPRING_DAMPING, PAGE_SPRING_VISIBILITY)
internal fun pageGestureCancelSpec(): SpringSpec<Float> =
    appleSpring(PAGE_GESTURE_RESPONSE, PAGE_SPRING_DAMPING, PAGE_SPRING_VISIBILITY)

internal class PageEntry<T>(
    val route: T,
    val origin: Offset?,
    val rect: androidx.compose.ui.geometry.Rect? = null,
    opened: Boolean = false,
    val coverUrl: String? = null,
    val heroSpec: PlaylistHeroSpec? = null,
) {
    val id = nextPageId++
    val progress = Animatable(if (opened) 1f else 0f)
    var leaving by mutableStateOf(false)
    var gesture by mutableFloatStateOf(0f)
    var edge by mutableIntStateOf(BackEventCompat.EDGE_LEFT)
}

@Stable
internal class PageStackState<T : Any> {
    internal val entries = mutableStateListOf<PageEntry<T>>()
    val top: T? get() = entries.lastOrNull { !it.leaving }?.route
    val isEmpty: Boolean get() = top == null
    val size: Int get() = entries.count { !it.leaving }

    fun push(route: T, origin: Offset? = null) {
        if (top == route) return
        entries += PageEntry(route, origin?.takeIf { it.isSpecified })
    }

    fun pushFromTouch(route: T, coverUrl: String? = null) {
        if (top == route) return
        val rect = AppTouchOrigin.recentBounds()
        entries += PageEntry(route, AppTouchOrigin.last.takeIf { it.isSpecified }, rect, coverUrl = coverUrl)
    }

    fun pushFromHero(route: T, spec: PlaylistHeroSpec) {
        if (top == route) return
        entries += PageEntry(
            route = route,
            origin = spec.cardRect.center,
            rect = spec.cardRect,
            coverUrl = spec.coverUrl,
            heroSpec = spec,
        )
    }

    /** 页面重新进入组合时，把原本就开着的子页面直接放回去：已经是打开状态，不再从卡片放大播一遍打开动画。 */
    fun restore(route: T) {
        if (top == route) return
        entries += PageEntry(route, null, opened = true)
    }

    fun pop() {
        entries.lastOrNull { !it.leaving }?.leaving = true
    }

    fun clear() {
        val visible = entries.lastOrNull { !it.leaving }
        entries.removeAll { it !== visible && !it.leaving }
        visible?.leaving = true
    }

    internal fun remove(entry: PageEntry<T>) {
        entries.remove(entry)
    }
}

@Composable
internal fun <T : Any> rememberPageStack(): PageStackState<T> = remember { PageStackState() }

@Composable
internal fun <T : Any> PageStack(
    state: PageStackState<T>,
    backEnabled: Boolean,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    base: (@Composable () -> Unit)? = null,
    page: @Composable (T) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var position by remember { mutableStateOf(Offset.Zero) }
    val reduceMotion = LocalReduceMotion.current
    BoxWithConstraints(modifier.fillMaxSize().onGloballyPositioned { position = it.positionInRoot() }) {
        val w = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val h = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val entries = state.entries
        fun coverAbove(index: Int): Float {
            val above = entries.getOrNull(index + 1) ?: return 0f
            return (above.progress.value * (1f - above.gesture * .6f)).coerceIn(0f, 1f)
        }
        fun pivotAbove(index: Int, density: Float): Offset? =
            entries.getOrNull(index + 1)?.let { revealRect(it, density) }?.translate(-position.x, -position.y)?.center
        val baseTransition = remember { derivedStateOf { state.entries.any { it.leaving || it.progress.value < 0.999f } } }
        // R3-FIX15：Hero 转场期间把正在飞行的 playlistId 下发给源页面卡片，源卡片封面二值隐藏，避免双封面。
        // derivedStateOf 只在 key 变化（null↔id）时触发重组，不跟随每帧进度重组。
        val heroSourceKey by remember {
            derivedStateOf {
                state.entries.lastOrNull { entry ->
                    entry.heroSpec != null && (entry.leaving || entry.progress.value < HERO_CLIP_EPS)
                }?.heroSpec?.playlistId
            }
        }
        val baseLayerT = remember { LayerTransform() }
        val baseMaskT = remember { LayerTransform() }
        if (base != null) {
            CompositionLocalProvider(
                LocalPageTransitionActive provides baseTransition,
                LocalPageTransitioning provides baseTransition.value,
                LocalHeroSourceKey provides heroSourceKey,
            ) {
            Box(
                Modifier.fillMaxSize()
                    .graphicsLayer {
                        val t = baseLayerT.reset()
                        if (!reduceMotion) {
                            val cover = coverAbove(-1)
                            t.x += -PAGE_PARALLAX * w * cover
                            sinkBack(t, cover, pivotAbove(-1, density), w, h)
                        }
                        place(t)
                    },
            ) { base() }
            // 遮罩独立成同父兄弟 Box：复刻同一 LayerTransform，只在自身 layer 里画一条矩形，不触发内容层重录
            Box(
                Modifier.matchParentSize()
                    .graphicsLayer {
                        val t = baseMaskT.reset()
                        if (!reduceMotion) {
                            val cover = coverAbove(-1)
                            t.x += -PAGE_PARALLAX * w * cover
                            sinkBack(t, cover, pivotAbove(-1, density), w, h)
                        }
                        place(t)
                    }
                    .drawBehind {
                        val cover = coverAbove(-1)
                        if (cover > 0f) drawRect(Color.Black.copy(alpha = SCRIM_ALPHA * cover))
                    },
            )
            }
        } else {
            Box(
                Modifier.fillMaxSize().drawBehind {
                    val cover = coverAbove(-1)
                    if (cover > 0f) drawRect(Color.Black.copy(alpha = SCRIM_ALPHA * cover))
                },
            )
        }
        entries.forEachIndexed { index, entry ->
            key(entry.id) {
                val entryTransition = remember { derivedStateOf { entry.leaving || entry.progress.value < 0.999f } }
                val contentT = remember { LayerTransform() }
                val maskT = remember { LayerTransform() }
                val coverAnchors = remember { CoverAnchorState() }
                LaunchedEffect(entry.leaving) {
                    if (entry.leaving) {
                        val spec = if (entry.heroSpec != null) pageHeroPopSpec() else pagePopSpec()
                        entry.progress.animateTo(0f, if (reduceMotion) tween(150) else spec)
                        state.remove(entry)
                    } else {
                        withFrameNanos { }
                        val spec = if (entry.heroSpec != null) pageHeroPushSpec() else pagePushSpec()
                        entry.progress.animateTo(1f, if (reduceMotion) tween(150) else spec)
                    }
                }
                val buried = index < entries.size - 2 && !entry.leaving
                val pageSlot = remember(entry.id) { movableContentOf { page(entry.route) } }
                CompositionLocalProvider(
                    LocalPageTransitionActive provides entryTransition,
                    LocalCoverAnchors provides coverAnchors,
                    LocalHeroSourceKey provides heroSourceKey,
                ) {
                Box(
                    Modifier.fillMaxSize()
                        .graphicsLayer {
                            MotionTelemetry.page(entry.progress.value, w)
                            if (buried && coverAbove(index) >= .999f) {
                                alpha = 0f
                                return@graphicsLayer
                            }
                            if (entry.heroSpec != null) {
                                alpha = 1f
                                return@graphicsLayer
                            }
                            val t = pageTransform(entry, w, h, position, reduceMotion, contentT.reset())
                            if (!reduceMotion) sinkBack(t, coverAbove(index), pivotAbove(index, density), w, h)
                            place(t)
                        },
                ) {
                    if (entry.heroSpec != null && !reduceMotion) {
                        PlaylistHeroHost(entry.heroSpec, { entry.progress.value }) { pageSlot() }
                    } else {
                        pageSlot()
                    }
                }
                // 遮罩独立成同父兄弟 Box：buried 判定与内容层一致，避免多盖一层造成视觉偏差
                Box(
                    Modifier.matchParentSize()
                        .graphicsLayer {
                            if (buried && coverAbove(index) >= .999f) {
                                alpha = 0f
                                return@graphicsLayer
                            }
                            val t = pageTransform(entry, w, h, position, reduceMotion, maskT.reset())
                            if (!reduceMotion) sinkBack(t, coverAbove(index), pivotAbove(index, density), w, h)
                            place(t)
                        }
                        .drawBehind {
                            val cover = coverAbove(index)
                            if (cover > 0f) drawRect(Color.Black.copy(alpha = SCRIM_ALPHA * cover))
                        },
                )
                }
            }
        }
    }
    key(state.entries.lastOrNull { !it.leaving }?.id) { PredictiveBackHandler(enabled = backEnabled && !state.isEmpty) { events ->
        val entry = state.entries.lastOrNull { !it.leaving } ?: return@PredictiveBackHandler
        try {
            events.collect { event ->
                entry.edge = event.swipeEdge
                entry.gesture = event.progress
            }
            if (onBack != null) onBack() else state.pop()
        } catch (cancelled: CancellationException) {
            scope.launch {
                val back = Animatable(entry.gesture)
                back.animateTo(0f, pageGestureCancelSpec()) { entry.gesture = value }
            }
        }
    } }
}

private class LayerTransform(var scale: Float = 1f, var x: Float = 0f, var y: Float = 0f) {
    fun scaleAbout(k: Float, px: Float, py: Float) {
        x = px + (x - px) * k
        y = py + (y - py) * k
        scale *= k
    }

    /** M4：对象复用，每帧归位。 */
    fun reset(): LayerTransform {
        scale = 1f
        x = 0f
        y = 0f
        return this
    }
}

private fun GraphicsLayerScope.place(t: LayerTransform) {
    transformOrigin = TransformOrigin(0f, 0f)
    scaleX = t.scale
    scaleY = t.scale
    translationX = t.x
    translationY = t.y
}

private fun revealRect(entry: PageEntry<*>, density: Float): androidx.compose.ui.geometry.Rect? =
    entry.rect ?: entry.origin?.let { androidx.compose.ui.geometry.Rect(it, 32f * density) }

private fun <T> GraphicsLayerScope.pageTransform(
    entry: PageEntry<T>,
    w: Float,
    h: Float,
    position: Offset,
    reduceMotion: Boolean,
    t: LayerTransform,
): LayerTransform {
    val p = entry.progress.value.coerceIn(0f, 1f)
    t.reset()
    if (reduceMotion) {
        alpha = p
        return t
    }
    // Non-card routes: Iris horizontal page stack. Entering page slides from the right; base shifts left 30%.
    val towardEdge = if (entry.edge == BackEventCompat.EDGE_LEFT) 1f else -1f
    val g = entry.gesture
    var x = (1f - p) * w
    if (g > 0f) {
        x += towardEdge * w * .05f * g
    }
    translationX = x
    alpha = 1f
    clip = false
    shape = RectangleShape
    return t
}

private fun sinkBack(t: LayerTransform, cover: Float, pivot: Offset?, w: Float, h: Float) {
    if (cover <= 0f) return
    if (pivot != null) {
        t.scaleAbout(1f - .06f * cover, pivot.x, pivot.y)
    } else {
        t.scaleAbout(1f - .05f * cover, w / 2f, h / 2f)
        t.x -= w * .03f * cover
    }
}
