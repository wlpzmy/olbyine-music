package com.olbyine.music.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerOverdragMathTest {
    @Test fun sixtyDpAt3xHitsCaps() {
        val l = playerOverdragLayers(180f, 3f)
        assertEquals(12f, l.backgroundPx / 3f, 1e-3f)
        assertEquals(18f, l.contentPx / 3f, 1e-3f)
        assertEquals(32f, l.artworkPx / 3f, 1e-3f)
    }

    @Test fun seventyTwoDpAt3xStaysAtCaps() {
        val l = playerOverdragLayers(216f, 3f)
        assertEquals(36f, l.backgroundPx, 1e-3f)
        assertEquals(54f, l.contentPx, 1e-3f)
        assertEquals(96f, l.artworkPx, 1e-3f)
    }

    @Test fun zeroOverdragIsZero() {
        val l = playerOverdragLayers(-5f, 3f)
        assertEquals(0f, l.backgroundPx, 0f)
        assertEquals(0f, l.contentPx, 0f)
        assertEquals(0f, l.artworkPx, 0f)
    }

    @Test fun settleWithin380msAndPositionBound() {
        assertTrue(playerOverdragSettleMs(96f, 260f, 34f) <= 380)
        assertTrue(playerOverdragSettlePosition(96f, 260f, 34f, 120) <= 52.8f)
        assertEquals(1f + 54f * .0004f, artworkScaleForPx(54f), 1e-6f)
        assertEquals(1f, artworkScaleForPx(0f), 0f)
    }
}
