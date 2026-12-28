package com.olbyine.music.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HeaderGeometryTest {
    @Test fun showSearchFieldCases() {
        assertTrue(showSearchField(9, 0, true))
        assertFalse(showSearchField(0, 20, true))
        assertTrue(showSearchField(0, 20, false))
        assertFalse(showSearchField(8, 8, true))
    }

    @Test fun stableTrackCountCases() {
        assertEquals(9, stableTrackCount(9, 0, true))
        assertEquals(0, stableTrackCount(0, 20, true))
        assertEquals(20, stableTrackCount(0, 20, false))
        assertEquals(9, stableTrackCount(9, 5, false))
        assertEquals(44f, RESUME_ROW_SLOT_DP, 0f)
    }
}
