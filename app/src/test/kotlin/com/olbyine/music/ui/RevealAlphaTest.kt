package com.olbyine.music.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class RevealAlphaTest {
    @Test fun playerContentAlphaRampsAtSixPercent() {
        assertEquals(0f, playerContentAlpha(0f), 0f)
        assertEquals(.5f, playerContentAlpha(.03f), 1e-5f)
        assertEquals(1f, playerContentAlpha(.06f), 0f)
        assertEquals(1f, playerContentAlpha(1f), 0f)
    }

    @Test fun legacyAlphaStartsAt45Percent() {
        assertEquals(0f, playerContentAlphaLegacy(.45f), 0f)
        assertEquals(0f, playerContentAlphaLegacy(.4f), 0f)
        assertEquals(1f, playerContentAlphaLegacy(.9f), 1e-5f)
        assertEquals(1f, playerContentAlphaLegacy(1f), 0f)
    }

    @Test fun pageRevealAlphaRampsAtEightPercent() {
        assertEquals(0f, pageRevealAlpha(0f), 0f)
        assertEquals(.5f, pageRevealAlpha(.04f), 1e-5f)
        assertEquals(1f, pageRevealAlpha(.08f), 0f)
    }

    @Test fun miniAlphaEndsAtTwelvePercent() {
        assertEquals(1f, playerMiniAlpha(0f), 0f)
        assertEquals(.5f, playerMiniAlpha(.16f), 1e-5f)
        assertEquals(0f, playerMiniAlpha(.32f), 0f)
    }
}
