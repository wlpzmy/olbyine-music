package com.olbyine.music.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RefreshModeTest {
    @Test fun fiveDesiredCases() {
        assertEquals(RefreshMode.LYRICS, desiredRefreshMode(true, .6f, false, false, false, true))
        assertEquals(RefreshMode.LYRICS, desiredRefreshMode(true, 0f, true, false, false, true))
        assertEquals(RefreshMode.PLAYER, desiredRefreshMode(true, 0f, false, false, false, true))
        assertEquals(RefreshMode.PLAYER, desiredRefreshMode(false, 0f, false, true, true, false))
        assertEquals(RefreshMode.CARD, desiredRefreshMode(false, 0f, false, true, true, true))
        assertEquals(RefreshMode.SYSTEM, desiredRefreshMode(false, 0f, false, false, false, false))
        assertNull(desiredRefreshMode(false, 0f, false, false, false, true))
    }

    @Test fun boostOffNeverSelectsCard() {
        val m = desiredRefreshMode(false, 0f, false, true, true, true, boost = false)
        assertEquals(RefreshMode.PLAYER, m)
    }

    @Test fun downDelayConstant() {
        assertEquals(150L, REFRESH_DOWN_DELAY_MS)
    }
}
