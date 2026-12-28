package com.olbyine.music.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class BounceCardsInitTest {
    @Test fun finalStateStartsAtOne() {
        assertEquals(1f, bounceCardInitialScale(false, false), 0f)
        assertEquals(1f, bounceCardInitialScale(true, false, "FINAL_STATE"), 0f)
        assertEquals(1f, bounceCardInitialScale(false, true), 0f)
    }

    @Test fun animateModeStartsAtZeroUntilStarted() {
        assertEquals(0f, bounceCardInitialScale(true, false, "ANIMATE"), 0f)
        assertEquals(1f, bounceCardInitialScale(true, true, "ANIMATE"), 0f)
    }
}
