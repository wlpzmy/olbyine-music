package com.olbyine.music.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SheetDismissDecisionTest {
    @Test fun nineReferenceCases() {
        assertTrue(sheetDismissDecision(.49f, 0f, 400f))
        assertTrue(sheetDismissDecision(.85f, .66f, 120f))
        assertTrue(sheetDismissDecision(.90f, .45f, 80f))
        assertFalse(sheetDismissDecision(.90f, .44f, 80f))
        assertTrue(sheetDismissDecision(.94f, 1.20f, 48f))
        assertFalse(sheetDismissDecision(.97f, 1.50f, 4f))
        assertFalse(sheetDismissDecision(.60f, -.50f, 320f))
        assertTrue(sheetDismissDecision(.20f, 0f, 400f))
        assertFalse(sheetDismissDecision(1.20f, 2f, 400f))
    }

    @Test fun velocityIsClampedToFour() {
        assertEquals(4f, sheetDismissVelocity(9f), 0f)
        assertEquals(-4f, sheetDismissVelocity(-9f), 0f)
        assertEquals(.3f, sheetDismissVelocity(.3f), 0f)
    }
}
