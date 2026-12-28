package com.olbyine.music.ui

import com.olbyine.music.ui.motion.silkVisualProgress
import com.olbyine.music.ui.motion.visualEnvelope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VisualEnvelopeTest {
    @Test fun zeroAndBelowAreZero() {
        assertEquals(0f, visualEnvelope(0f), 0f)
        assertEquals(0f, visualEnvelope(-.5f), 0f)
    }

    @Test fun linearBeforeStart() {
        assertEquals(.4f, visualEnvelope(.4f), 1e-6f)
        assertEquals(.8f, visualEnvelope(.8f), 1e-6f)
    }

    @Test fun reachesOneAtEndAndSaturates() {
        assertEquals(1f, visualEnvelope(.95f), 1e-5f)
        assertEquals(1f, visualEnvelope(1f), 0f)
        assertEquals(1f, visualEnvelope(1.5f), 0f)
    }

    @Test fun monotonicAndBounded() {
        var prev = 0f
        for (i in 0..1000) {
            val v = visualEnvelope(i / 1000f)
            assertTrue(v >= prev - 1e-6f)
            assertTrue(v in 0f..1.0001f)
            prev = v
        }
    }

    @Test fun silkProgressSwitchOn() {
        assertEquals(.5f, silkVisualProgress(.5f), 1e-5f)
        assertEquals(1f, silkVisualProgress(.95f), 0f)
        assertEquals(1f, silkVisualProgress(1f), 0f)
    }

    @Test fun revealAlphaRamp() {
        assertEquals(0f, pageRevealAlpha(0f), 0f)
        assertEquals(.5f, pageRevealAlpha(.04f), 1e-5f)
        assertEquals(1f, pageRevealAlpha(.08f), 0f)
        assertEquals(1f, pageRevealAlpha(1f), 0f)
    }
}
