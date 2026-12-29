/*
 * Copyright 2026 Markus-Q (ColorOS-17-Jetpack-Compose)
 * Upstream: https://github.com/Markus-Q/ColorOS-17-Jetpack-Compose
 *           iris-effects/src/main/kotlin/dev/irisui/effects/Fling.kt
 *           @ commit 6eecaf8bdd7280ece47381d2567bba535feff734
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 *
 * Modified for Olbyine (R3, 2026-12-29):
 *   - package renamed to com.olbyine.music.ui.motion;
 *   - pure plan construction exposed for JVM tests and debug telemetry;
 *   - rollback switch IRIS_FLING_ENABLED (tokens) and hairline telemetry hooks;
 *   - spring math, factors and stopping rules are unchanged from upstream.
 */
package com.olbyine.music.ui.motion

import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.ScrollScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.LocalView
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal const val FLING_FRICTION_SLOW = 2.5f
internal const val FLING_FRICTION_FAST = 1.6f

/** Distance factor of the raw friction travel, per upstream FlingPlan.distanceFactor. */
internal fun flingDistanceFactor(speed: Float): Float = when {
    speed <= 2000f -> 1f
    speed <= 6000f -> 1f - (speed - 2000f) / 4000f * 0.2f
    speed <= 10000f -> 0.8f
    speed <= 20000f -> 0.8f - (speed - 10000f) / 10000f * 0.4f
    else -> 0.4f
}

/** Duration factor of the raw friction travel, per upstream FlingPlan.durationFactor. */
internal fun flingDurationFactor(speed: Float): Float = when {
    speed <= 2000f -> 1.3f
    speed <= 6000f -> 1.3f - (speed - 2000f) / 4000f * 0.5f
    speed <= 8000f -> 0.8f
    speed <= 10000f -> 0.8f
    speed <= 20000f -> 0.8f - (speed - 10000f) / 10000f * 0.3f
    else -> 0.5f
}

/** One planned fling (immutable). Position over time = distance * overdamped response(t / duration). */
internal data class FlingPlan(
    val initialSpeed: Int,
    val refreshHz: Float,
    val distancePx: Float,
    val durationMs: Float,
    val stopPlace: Int,
    val startSpeed: Float,
    val moving: Boolean,
) {
    data class State(val position: Double, val speed: Float, val done: Boolean)

    private val frame: Float get() = 1f / refreshHz.coerceAtLeast(1f)
    private val slope: Double = min(abs(initialSpeed.toDouble()), 20000.0) / 15000.0
    private val omega: Double = sqrt(40.0)
    private val zeta: Double = 1.15
    private val damped: Double = sqrt(zeta * zeta - 1.0) * omega
    private val slow: Double = zeta - zeta * omega
    private val fast: Double = -(zeta + zeta * omega)
    private val total: Double = rawResponse(1.0).let { if (it != 0.0 && !it.isNaN()) it else 1.0 }

    private fun rawResponse(u: Double): Double {
        val t = u.coerceAtLeast(0.0)
        val a = exp(slow * t)
        val b = exp(fast * t)
        val sinh = (a - b) / 2.0
        val cosh = (a + b) / 2.0
        return 1.0 - (sinh * (omega * zeta - slope) + cosh * damped) / damped
    }

    private fun response(u: Double): Double = rawResponse(u) / total

    private fun speedAt(u: Double): Double {
        val t = u.coerceAtLeast(0.0)
        val a = exp(slow * t)
        val b = exp(fast * t)
        val sinh = (a - b) / 2.0
        val cosh = (a + b) / 2.0
        val k = slope * zeta * omega + damped * damped - zeta * zeta * omega * omega
        val unit = abs((cosh * ((zeta * omega - slope) - omega * damped) * zeta + sinh * k) / damped)
        return unit * distancePx / durationMs * 1000.0
    }

    /** Position and speed [ms] after lift-off given the position of the previous frame. */
    fun at(ms: Float, previous: Double): State {
        if (!moving || durationMs <= 0f) return State(stopPlace.toDouble(), 0f, true)
        val u = (ms / durationMs).toDouble()
        val place = distancePx * response(u)
        val speed = speedAt(u).toFloat()
        return when {
            (place - stopPlace) * (previous - stopPlace) <= 0.0 -> State(stopPlace.toDouble(), speed, true)
            abs(speed) < 5f -> State(place, speed, true)
            else -> State(place, speed, false)
        }
    }

    /** Hit-end state: the list consumed less than planned; hand the current speed back to overscroll. */
    fun hitEnd(atMs: Float): State {
        val speed = speedAt((atMs / durationMs.coerceAtLeast(1f)).toDouble()).toFloat().coerceAtLeast(0f)
        return State(stopPlace.toDouble(), speed, true)
    }
}

/** Plan one fling from an initial velocity; frame = 1 / refreshHz. Mirrors upstream FlingPlan.init. */
internal fun computeFlingPlan(initialSpeed: Int, refreshHz: Float = 60f): FlingPlan {
    val frame = 1f / refreshHz.coerceAtLeast(1f)
    val slope = min(abs(initialSpeed.toDouble()), 20000.0) / 15000.0
    val omega = sqrt(40.0)
    val zeta = 1.15
    val damped = sqrt(zeta * zeta - 1.0) * omega
    val slow = zeta - zeta * omega
    val fast = -(zeta + zeta * omega)
    fun raw(u: Double): Double {
        val t = u.coerceAtLeast(0.0)
        val a = exp(slow * t)
        val b = exp(fast * t)
        val sinh = (a - b) / 2.0
        val cosh = (a + b) / 2.0
        return 1.0 - (sinh * (omega * zeta - slope) + cosh * damped) / damped
    }
    val total = raw(1.0).let { if (it != 0.0 && !it.isNaN()) it else 1.0 }
    fun response(u: Double): Double = raw(u) / total
    fun speedAt(u: Double, distance: Float, durationMs: Float): Double {
        val t = u.coerceAtLeast(0.0)
        val a = exp(slow * t)
        val b = exp(fast * t)
        val sinh = (a - b) / 2.0
        val cosh = (a + b) / 2.0
        val k = slope * zeta * omega + damped * damped - zeta * zeta * omega * omega
        val unit = abs((cosh * ((zeta * omega - slope) - omega * damped) * zeta + sinh * k) / damped)
        return unit * distance / durationMs * 1000.0
    }
    val mag = abs(initialSpeed).toFloat()
    val perFrame = when {
        mag <= 5000f -> 0.2
        mag <= 8000f -> 0.3
        else -> 0.35
    }
    val friction = if (mag < 10000f) FLING_FRICTION_SLOW.toDouble() else FLING_FRICTION_FAST.toDouble()
    val decay = exp(-friction * frame)
    var speed = initialSpeed.toDouble()
    var travelled = 0.0
    var frames = 1
    var step: Double
    do {
        step = speed * (1.0 - decay) / friction
        travelled += step
        speed *= decay
        frames++
    } while (abs(speed) >= 5.0 && abs(step) >= perFrame)
    val distance = (travelled.toInt() * flingDistanceFactor(mag)).toInt().toFloat()
    val durationMs = ((frame * frames * 1000f).toInt() * flingDurationFactor(mag)).toInt().toFloat()
    if (durationMs <= 0f) return FlingPlan(initialSpeed, refreshHz, 0f, 0f, 0, initialSpeed.toFloat(), false)
    var count = 1
    var place = 0.0
    var last = 0.0
    var current: Double
    var moved: Double
    do {
        val u = (frame * count * 1000f / durationMs).toDouble()
        place = distance * response(u)
        current = speedAt(u, distance, durationMs)
        moved = abs(place - last)
        last = place
        count++
    } while (abs(current) >= 5.0 && moved >= perFrame)
    return FlingPlan(initialSpeed, refreshHz, distance, durationMs, place.toInt(), initialSpeed.toFloat(), abs(initialSpeed) > 20)
}

/**
 * ColorOS coasting. A friction pass plans distance/duration, then frames follow a fixed overdamped curve.
 * Running into the end of the list stops coasting on that frame and returns the remaining speed for overscroll.
 */
@Composable
internal fun rememberIrisFlingBehavior(): FlingBehavior {
    val view = LocalView.current
    val refresh = view.display?.refreshRate?.takeIf { it.isFinite() && it >= 30f } ?: 60f
    return remember(refresh) { IrisFlingBehavior(refresh) }
}

internal class IrisFlingBehavior(private val refreshHz: Float) : FlingBehavior {
    override suspend fun ScrollScope.performFling(initialVelocity: Float): Float {
        if (!IrisSwitches.IRIS_FLING_ENABLED) return performFlingDefault(initialVelocity)
        val plan = computeFlingPlan(initialVelocity.toInt(), refreshHz)
        if (MotionTelemetry.enabled) MotionTelemetry.event("fling.plan")
        if (!plan.moving) return 0f
        var shown = 0
        var place = 0.0
        var speed = plan.startSpeed
        var firstNanos = -1L
        var ms = 0f
        while (true) {
            val frame = withFrameNanos { it }
            if (firstNanos < 0L) firstNanos = frame
            ms = (frame - firstNanos) / 1_000_000f
            if (abs(speed) <= 20f) return 0f
            val state = plan.at(ms, place)
            place = state.position
            speed = state.speed
            val target = place.roundToInt()
            val step = (target - shown).toFloat()
            shown = target
            val taken = scrollBy(step)
            if (abs(step - taken) > 0.5f) {
                if (MotionTelemetry.enabled) MotionTelemetry.event("fling.hitEnd")
                return speed
            }
            if (state.done) return 0f
        }
    }
}

/** Rollback helper: Compose's default spline fling when IRIS_FLING_ENABLED=false. */
private suspend fun ScrollScope.performFlingDefault(initialVelocity: Float): Float {
    if (abs(initialVelocity) < 1f) return 0f
    val friction = 2f
    var v = initialVelocity
    var last = withFrameNanos { it }
    while (abs(v) > 20f) {
        val now = withFrameNanos { it }
        val dt = ((now - last) / 1_000_000_000f).coerceAtMost(0.05f)
        last = now
        val next = v * kotlin.math.exp(-friction * dt)
        val delta = (v - next) / friction
        val consumed = scrollBy(delta)
        if (abs(delta - consumed) > 0.5f) return 0f
        v = next
    }
    return 0f
}
