package com.olbyine.music.ui.motion

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import kotlin.math.hypot

/** M1：共享封面起止矩形的选取（4 例：偏好页头/无页头/无卡片/回退卡片）。 */
internal object CoverOrigins {
    fun pick(preferHeader: Boolean, card: Rect?, header: Rect?): Rect? =
        if (preferHeader) header ?: card else card ?: header
}

internal fun lerpRect(a: Rect, b: Rect, t: Float): Rect {
    val p = t.coerceIn(0f, 1f)
    return Rect(
        a.left + (b.left - a.left) * p,
        a.top + (b.top - a.top) * p,
        a.right + (b.right - a.right) * p,
        a.bottom + (b.bottom - a.bottom) * p,
    )
}

/** 两矩形的"距离"（四边 L1），用于 U-22 单调不增断言。 */
internal fun rectDistance(a: Rect, b: Rect): Float =
    kotlin.math.abs(a.left - b.left) + kotlin.math.abs(a.top - b.top) +
        kotlin.math.abs(a.right - b.right) + kotlin.math.abs(a.bottom - b.bottom)

@Suppress("unused")
private fun hypotKeep(a: Offset, b: Offset): Float = hypot(a.x - b.x, a.y - b.y)

internal class CoverAnchorState {
    var card by mutableStateOf<Rect?>(null)
    var header by mutableStateOf<Rect?>(null)
    var page by mutableStateOf<Rect?>(null)
    /** R3-FIX3：页头封面在“页面局部坐标”里的矩形，不含 Hero 缩放层的变换，飞行封面按面板缩放实时对齐。 */
    var heroHeader by mutableStateOf<Rect?>(null)
    var heroPage by mutableStateOf<Rect?>(null)

    fun record(role: String, r: Rect) {
        when (role) {
            "header" -> header = r
            "page" -> page = r
            "card" -> card = r
            // Unknown anchor names are ignored: no implicit default slot.
        }
    }

    fun recordHeroLocal(role: String, r: Rect) {
        when (role) {
            "header" -> heroHeader = r
            "page" -> heroPage = r
        }
    }

    fun resolve(preferHeader: Boolean): Rect? = CoverOrigins.pick(preferHeader, card, header)
}

/**
 * R3-FIX3：Hero Layer2 把整页缩放到放大面板内后，页面内部锚点必须相对于页面根坐标测量，
 * 否则 boundsInRoot 会带外层 scale/translation，飞行封面目标会随缩放漂移。
 * 子节点可能先于根节点收到 onGloballyPositioned，未就绪时挂起，根 attach 后补算。
 */
internal class HeroPageRootHolder {
    var coordinates: LayoutCoordinates? = null
    private val pending = mutableListOf<Pair<LayoutCoordinates, (Rect?) -> Unit>>()

    fun attach(root: LayoutCoordinates) {
        coordinates = root
        if (!root.isAttached) return
        val queued = pending.toList()
        pending.clear()
        queued.forEach { (anchor, cb) ->
            if (anchor.isAttached) cb(localRect(root, anchor))
        }
    }

    fun resolve(anchor: LayoutCoordinates, cb: (Rect?) -> Unit) {
        val root = coordinates
        val local = if (root != null && root.isAttached && anchor.isAttached) localRect(root, anchor) else null
        if (local != null) cb(local) else pending += anchor to cb
    }

    private fun localRect(root: LayoutCoordinates, anchor: LayoutCoordinates): Rect? = runCatching {
        val pos = root.localPositionOf(anchor, Offset.Zero)
        val size: Size = Size(anchor.size.width.toFloat(), anchor.size.height.toFloat())
        Rect(pos.x, pos.y, pos.x + size.width, pos.y + size.height)
    }.getOrNull()
}

internal val LocalHeroPageRoot = staticCompositionLocalOf<HeroPageRootHolder?> { null }

internal val LocalCoverAnchors = staticCompositionLocalOf<CoverAnchorState?> { null }

/** 记录封面矩形（root 坐标）到当前 CoverAnchorState。 */
internal fun Modifier.coverOrigin(role: String = "card"): Modifier = composed {
    val state = LocalCoverAnchors.current
    if (state == null) this else onGloballyPositioned { state.record(role, it.boundsInRoot()) }
}

internal fun Modifier.silkAnchor(role: String = "card"): Modifier = coverOrigin(role)

internal fun Modifier.pageCoverAnchor(role: String = "page"): Modifier = composed {
    val state = LocalCoverAnchors.current
    if (state == null) return@composed this
    val pageRoot = LocalHeroPageRoot.current
    onGloballyPositioned { coords ->
        if (pageRoot == null) {
            state.record(role, coords.boundsInRoot())
        } else {
            pageRoot.resolve(coords) { local ->
                if (local != null) state.recordHeroLocal(role, local)
                else state.record(role, coords.boundsInRoot())
            }
        }
    }
}

/**
 * M1：共享封面 overlay。按 enve 包络把封面从 cardRect 插值到 headerRect（或反向），
 * p≤0 或 p≥1 时不绘制。
 */
@Composable
internal fun SharedCoverOverlay(
    state: CoverAnchorState,
    progress: Float,
    preferHeader: Boolean,
    cornerPx: Float,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val from = CoverOrigins.pick(!preferHeader, state.card, state.header)
    val to = CoverOrigins.pick(preferHeader, state.card, state.header)
    if (from == null || to == null || progress <= 0f || progress >= 1f) return
    val p = progress.coerceIn(0f, 1f)
    val r = lerpRect(from, to, p)
    Box(modifier.fillMaxSize().graphicsLayer {
        translationX = r.left
        translationY = r.top
        val sx = if (from.width > 0f) r.width / from.width else 1f
        val sy = if (from.height > 0f) r.height / from.height else 1f
        scaleX = sx
        scaleY = sy
        alpha = 1f
    }) { content() }
}