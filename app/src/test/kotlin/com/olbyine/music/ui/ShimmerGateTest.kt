package com.olbyine.music.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShimmerGateTest {
    @Test fun fourCases() {
        assertFalse(shimmerEnabled(reduce = true, paused = false, transitioning = false))
        assertFalse(shimmerEnabled(reduce = false, paused = true, transitioning = false))
        assertFalse(shimmerEnabled(reduce = false, paused = false, transitioning = true))
        assertTrue(shimmerEnabled(reduce = false, paused = false, transitioning = false))
    }
}
