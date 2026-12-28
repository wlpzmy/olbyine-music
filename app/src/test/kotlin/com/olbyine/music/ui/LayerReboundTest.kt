package com.olbyine.music.ui

import com.olbyine.music.ui.motion.ClosedFormSpring
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LayerReboundTest {
    @Test fun closedFormMatchesInitialPositionAndVelocity() {
        assertEquals(144f, ClosedFormSpring.position(144f, 0f, 300f, 37f, 0f), 1e-4f)
        val v = ClosedFormSpring.speed(144f, 0f, 300f, 37f, 0.0001f)
        assertTrue(v < 0f)
        assertTrue(ClosedFormSpring.position(144f, 0f, 300f, 37f, 1f).let { kotlin.math.abs(it) } < 1f)
    }

    @Test fun settleThresholdsStayUnder650ms() {
        assertTrue(ClosedFormSpring.settleTimeMs(144f, 0f, 300f, 37f) <= 650)
        assertTrue(ClosedFormSpring.settleTimeMs(144f, 2000f, 300f, 37f) <= 650)
        assertTrue(ClosedFormSpring.settleTimeMs(0f, 1500f, 210f, 31f) <= 650)
        assertEquals(0, ClosedFormSpring.settleTimeMs(.2f, 3f, 300f, 37f))
    }

    @Test fun dampingRatiosClassified() {
        assertTrue(ClosedFormSpring.zeta(37f, 300f) < 1.2f)
        assertTrue(ClosedFormSpring.zeta(34f, 260f) < 1.2f)
    }
}
