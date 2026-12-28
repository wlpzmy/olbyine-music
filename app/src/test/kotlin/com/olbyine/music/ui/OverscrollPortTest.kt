package com.olbyine.music.ui

import com.olbyine.music.ui.motion.IrisOverscrollEffect
import com.olbyine.music.ui.motion.IrisOverscrollFactory
import com.olbyine.music.ui.motion.SpringReturn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt

/** U-13（R1）：Iris Overscroll 移植契约（SpringReturn 闭式数学 + 工厂/效果契约）。 */
class OverscrollPortTest {

    @Test
    fun factoryContract() {
        val first = IrisOverscrollFactory.createOverscrollEffect()
        val second = IrisOverscrollFactory.createOverscrollEffect()
        assertNotSame(first, second)
        assertTrue(IrisOverscrollFactory == IrisOverscrollFactory)
        assertEquals(17, IrisOverscrollFactory.hashCode())
    }

    @Test
    fun effectStartsIdle() {
        val effect = IrisOverscrollEffect()
        assertFalse(effect.isInProgress)
        assertEquals(0f, effect.offsetX, 0f)
        assertEquals(0f, effect.offsetY, 0f)
        assertEquals(3f, effect.density, 0f)
    }

    @Test
    fun springNumbers() {
        assertEquals(260f, SpringReturn.Stiffness, 0f)
        assertEquals(35.5f, SpringReturn.Damping, 0f)
        assertEquals(0.0214f, SpringReturn.PeakPerSpeed, 0f)
        val zeta = SpringReturn.Damping / (2f * sqrt(SpringReturn.Stiffness))
        assertTrue("zeta=$zeta", abs(zeta - 1.1008f) < 1e-3f)
        assertTrue("overdamped", zeta > 1f)
    }

    @Test
    fun springNoCrossing() {
        val s = SpringReturn(100f, 0f)
        assertEquals(100f, s.position(0f), 1e-3f)
        var previous = s.position(0f)
        var t = 0.05f
        while (t <= 4.0001f) {
            val current = s.position(t)
            assertTrue("crossed resting place at t=$t: $current", current >= -0.01f)
            assertTrue("not monotonic at t=$t: $previous -> $current", current <= previous + 1e-3f)
            previous = current
            t += 0.05f
        }
        assertTrue("does not settle: ${s.position(4f)}", abs(s.position(4f)) < 1f)
    }

    @Test
    fun throwPeakCalibration() {
        val s = SpringReturn(0f, 1f)
        var maxValue = 0f
        var peakTime = 0f
        var t = 0f
        while (t <= 0.2001f) {
            val v = s.position(t)
            if (v > maxValue) {
                maxValue = v
                peakTime = t
            }
            t += 0.0005f
        }
        assertTrue("peak=$maxValue", maxValue in 0.019f..0.024f)
        assertTrue("peakTime=$peakTime", peakTime in 0.045f..0.075f)
    }

    @Test
    fun settlesToZero() {
        val s = SpringReturn(50f, 200f)
        assertTrue("residual=${s.position(3f)}", abs(s.position(3f)) < 0.5f)
    }
}