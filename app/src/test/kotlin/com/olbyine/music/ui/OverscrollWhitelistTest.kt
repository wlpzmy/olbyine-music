package com.olbyine.music.ui

import com.olbyine.music.ui.motion.LYRICS_OVERSCROLL_ENABLED
import com.olbyine.music.ui.motion.contentOverscrollPageKeys
import com.olbyine.music.ui.motion.overscrollDecisionFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class OverscrollWhitelistTest {
    @Test fun whitelistIsExactlyThreePages() {
        assertEquals(setOf("netease-playlist", "netease-collection", "library-tracks"), contentOverscrollPageKeys)
        assertFalse(LYRICS_OVERSCROLL_ENABLED)
    }

    @Test fun unlistedPagesFallBackToIrisAndLyricsOff() {
        assertEquals("IRIS", overscrollDecisionFor("some-other-page"))
        assertEquals("OFF", overscrollDecisionFor("lyrics"))
        assertEquals("IRIS", overscrollDecisionFor("library-tracks"))
    }
}
