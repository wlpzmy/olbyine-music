package com.olbyine.music.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SheetSwipeDecisionTest {
    @Test fun mixedDecisionSeventeenCases() {
        assertTrue(sheetReleaseCloseMixed(.5f, 2400f, 3f))
        assertFalse(sheetReleaseCloseMixed(.95f, 2400f, 3f))
        assertFalse(sheetReleaseCloseMixed(.4f, -2400f, 3f))
        assertFalse(sheetReleaseCloseMixed(.05f, -2400f, 3f))
        assertTrue(sheetReleaseCloseMixed(.85f, 2100f, 3f))
        assertFalse(sheetReleaseCloseMixed(.5f, 0f, 3f))
        assertTrue(sheetReleaseCloseMixed(.49f, 0f, 3f))
        assertTrue(sheetReleaseCloseMixed(.3f, -2000f, 3f))
        assertFalse(sheetReleaseCloseMixed(.6f, -2100f, 3f))
        assertFalse(sheetReleaseCloseMixed(1.2f, 5000f, 3f))
        assertFalse(sheetReleaseCloseMixed(.94f, 1500f, 3f))
        assertTrue(sheetReleaseCloseMixed(.93f, 2400f, 3f))
        assertTrue(sheetReleaseCloseMixed(.4f, 500f, 3f))
        assertFalse(sheetReleaseCloseMixed(.9f, -300f, 3f))
        assertFalse(sheetReleaseCloseMixed(.85f, -2400f, 3f))
        assertFalse(sheetReleaseCloseMixed(.8f, 300f, 3f))
        assertTrue(sheetReleaseCloseMixed(.1f, 0f, 3f))
    }

    @Test fun overDragNeverClosesEvenWithFastDownVelocity() {
        assertFalse(sheetReleaseCloseMixed(1.0001f, 6000f, 3f))
        assertFalse(sheetReleaseCloseMixed(1.5f, 6000f, 3f))
    }
}
