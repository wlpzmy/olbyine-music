/*
 * Modified for Olbyine (R3, 2026-12-29): ColorOS-style exposed cover tint.
 * 64x64 ARGB sample -> filter luma [0.08, 0.92] -> 24 hue buckets weighted by saturation*frequency ->
 * clamp S<=0.62 and L to the theme band -> return background when CIE76 deltaE < 3.
 * Pure function + 32-entry LRU cache; no decoding inside draw/graphicsLayer lambdas.
 */
package com.olbyine.music.ui.motion

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

import androidx.compose.ui.graphics.Color
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal const val EXPOSE_LUMA_MIN = 0.08f
internal const val EXPOSE_LUMA_MAX = 0.92f
internal const val EXPOSE_DARK_L_MIN = 0.10f
internal const val EXPOSE_DARK_L_MAX = 0.22f
internal const val EXPOSE_LIGHT_L_MIN = 0.82f
internal const val EXPOSE_LIGHT_L_MAX = 0.92f
internal const val EXPOSE_MAX_SATURATION = 0.62f
internal const val EXPOSE_CACHE_LIMIT = 32

internal class ExposeColorCache(limit: Int = EXPOSE_CACHE_LIMIT) {
    private val map = object : LinkedHashMap<String, Color>(limit + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Color>?) = size > limit
    }
    fun get(key: String): Color? = map[key]
    fun put(key: String, value: Color) { map[key] = value }
    fun clear() = map.clear()
    fun size(): Int = map.size
}

internal val exposeColorCache = ExposeColorCache()

private fun channelToLinear(c: Float): Float =
    if (c <= 0.04045f) c / 12.92f else Math.pow(((c + 0.055f) / 1.055f).toDouble(), 2.4).toFloat()

private fun rgbToLab(r: Float, g: Float, b: Float): Triple<Float, Float, Float> {
    val rl = channelToLinear(r)
    val gl = channelToLinear(g)
    val bl = channelToLinear(b)
    val x = (0.4124f * rl + 0.3576f * gl + 0.1805f * bl) / 0.95047f
    val y = (0.2126f * rl + 0.7152f * gl + 0.0722f * bl)
    val z = (0.0193f * rl + 0.1192f * gl + 0.9505f * bl) / 1.08883f
    fun f(t: Float): Float = if (t > 0.008856f) Math.cbrt(t.toDouble()).toFloat() else (7.787f * t + 16f / 116f)
    val fx = f(x); val fy = f(y); val fz = f(z)
    return Triple(116f * fy - 16f, 500f * (fx - fy), 200f * (fy - fz))
}

internal fun deltaE76(a: Color, b: Color): Float {
    val la = rgbToLab(a.red, a.green, a.blue)
    val lb = rgbToLab(b.red, b.green, b.blue)
    val dl = la.first - lb.first
    val da = la.second - lb.second
    val db = la.third - lb.third
    return sqrt(dl * dl + da * da + db * db)
}

private fun rgbToHsl(r: Float, g: Float, b: Float): FloatArray {
    val maxC = max(r, max(g, b))
    val minC = kotlin.math.min(r, kotlin.math.min(g, b))
    val l = (maxC + minC) / 2f
    val d = maxC - minC
    if (d == 0f) return floatArrayOf(0f, 0f, l)
    val s = if (l > 0.5f) d / (2f - maxC - minC) else d / (maxC + minC)
    var h = when (maxC) {
        r -> ((g - b) / d) % 6f
        g -> (b - r) / d + 2f
        else -> (r - g) / d + 4f
    }
    h *= 60f
    if (h < 0f) h += 360f
    return floatArrayOf(h, s, l)
}

private fun hslToRgb(h: Float, s: Float, l: Float): Triple<Float, Float, Float> {
    val c = (1f - abs(2f * l - 1f)) * s
    val hp = ((h % 360f) + 360f) % 360f / 60f
    val x = c * (1f - abs(hp % 2f - 1f))
    val (r1, g1, b1) = when {
        hp < 1f -> Triple(c, x, 0f)
        hp < 2f -> Triple(x, c, 0f)
        hp < 3f -> Triple(0f, c, x)
        hp < 4f -> Triple(0f, x, c)
        hp < 5f -> Triple(x, 0f, c)
        else -> Triple(c, 0f, x)
    }
    val m = l - c / 2f
    return Triple((r1 + m).coerceIn(0f, 1f), (g1 + m).coerceIn(0f, 1f), (b1 + m).coerceIn(0f, 1f))
}

/**
 * Pick one tint from ARGB pixels. Returns null when no valid pixel remains (caller falls back to background).
 * @param pixels packed ARGB (alpha in top byte).
 */
internal fun exposeColorFrom(pixels: IntArray, darkTheme: Boolean, background: Color): Color? {
    if (pixels.isEmpty()) return null
    val counts = IntArray(24)
    val sumS = FloatArray(24)
    val sumL = FloatArray(24)
    val hues = FloatArray(24) { Float.NaN }
    var valid = 0
    for (px in pixels) {
        val a = (px ushr 24) and 0xFF
        if (a < 128) continue
        val r = ((px ushr 16) and 0xFF) / 255f
        val g = ((px ushr 8) and 0xFF) / 255f
        val b = (px and 0xFF) / 255f
        val luma = 0.2126f * r + 0.7152f * g + 0.0722f * b
        if (luma < EXPOSE_LUMA_MIN || luma > EXPOSE_LUMA_MAX) continue
        val hsl = rgbToHsl(r, g, b)
        val bucket = floor(hsl[0] / 360f * 24f).toInt().coerceIn(0, 23)
        counts[bucket]++
        sumS[bucket] += hsl[1]
        sumL[bucket] += hsl[2]
        hues[bucket] = if (hues[bucket].isNaN()) hsl[0] else hues[bucket]
        valid++
    }
    if (valid == 0) return null
    val maxCount = counts.maxOrNull()!!.coerceAtLeast(1)
    var best = -1
    var bestWeight = -1f
    for (i in 0 until 24) {
        if (counts[i] == 0) continue
        val avgS = sumS[i] / counts[i]
        val weight = avgS * (counts[i].toFloat() / maxCount)
        if (weight > bestWeight) {
            bestWeight = weight
            best = i
        }
    }
    if (best < 0) return null
    val h = if (hues[best].isNaN()) 0f else hues[best]
    var s = (sumS[best] / counts[best]).coerceIn(0f, EXPOSE_MAX_SATURATION)
    var l = sumL[best] / counts[best]
    l = if (darkTheme) l.coerceIn(EXPOSE_DARK_L_MIN, EXPOSE_DARK_L_MAX)
    else l.coerceIn(EXPOSE_LIGHT_L_MIN, EXPOSE_LIGHT_L_MAX)
    s = s.coerceIn(0f, EXPOSE_MAX_SATURATION)
    val (r, g, b) = hslToRgb(h, s, l)
    val color = Color(r, g, b, 1f)
    return if (deltaE76(color, background) < 3f) background else color
}

/** Composable-side helper: uses the in-memory cache and never decodes pixels. */
internal fun exposeColorCached(
    key: String,
    provider: () -> IntArray?,
    darkTheme: Boolean,
    background: Color,
): Color {
    if (!IrisSwitches.EXPOSE_COLOR_ENABLED) return background
    exposeColorCache.get(key)?.let { return it }
    val pixels = provider() ?: return background
    val picked = exposeColorFrom(pixels, darkTheme, background) ?: background
    exposeColorCache.put(key, picked)
    return picked
}

/** 页面露色取色：封面解码后按页缓存，缺图/失败回退主题背景。 */
@androidx.compose.runtime.Composable
internal fun rememberExposeColor(key: String, coverUrl: String?): androidx.compose.ui.graphics.Color {
    val background = androidx.compose.material3.MaterialTheme.colorScheme.background
    val dark = androidx.compose.foundation.isSystemInDarkTheme()
    var color by androidx.compose.runtime.remember(key, dark) {
        androidx.compose.runtime.mutableStateOf(exposeColorCache.get(key) ?: background)
    }
    androidx.compose.runtime.LaunchedEffect(key, coverUrl, dark) {
        if (exposeColorCache.get(key) != null || coverUrl.isNullOrBlank()) return@LaunchedEffect
        val bitmap = runCatching { com.olbyine.music.ui.loadUrlImage(coverUrl, 64) }.getOrNull() ?: return@LaunchedEffect
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return@LaunchedEffect
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        val picked = exposeColorFrom(pixels, dark, background)
        if (picked != null) {
            exposeColorCache.put(key, picked)
            color = picked
        }
    }
    return color
}
