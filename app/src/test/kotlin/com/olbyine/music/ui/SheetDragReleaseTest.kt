package com.olbyine.music.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** U-11（R0）：PlayerSheet 松手判关只看位置（<50%），上拉拖过头按 72dp rubberband 软限幅。 */
class SheetDragReleaseTest {

    @Test
    fun releaseCloseOnlyLooksAtPosition() {
        assertTrue(sheetReleaseClose(0.4999f))
        assertFalse(sheetReleaseClose(0.5f))
        assertFalse(sheetReleaseClose(0.5001f))
        assertTrue(sheetReleaseClose(0f))
        assertFalse(sheetReleaseClose(1f))
        assertEquals(0.5f, SHEET_CLOSE_THRESHOLD, 0f)
    }

    @Test
    fun legacyDragBehaviourIsUnchangedWhenNoOverdragLimit() {
        assertEquals(0f, playerSheetDragProgress(1f, 1640f, 18f, 1553f), 0f)
        assertEquals(1f - 300f / 1553f, playerSheetDragProgress(1f, 318f, 18f, 1553f), 1e-5f)
        assertEquals(1f, playerSheetDragProgress(1f, 0f, 18f, 1553f), 0f)
    }

    @Test
    fun overdragPastFullOpenIsSoftLimited() {
        val travel = 2000f
        val limit = 216f // 72dp × 3
        val p = playerSheetDragProgress(1f, -500f, 0f, travel, limit)
        assertTrue("p>1f actual=$p", p > 1f)
        assertTrue("extra px <= limit+eps", (p - 1f) * travel <= limit + 1e-3f)
        val deeper = playerSheetDragProgress(1f, -1000f, 0f, travel, limit)
        val shallower = playerSheetDragProgress(1f, -500f, 0f, travel, limit)
        assertTrue("deeper drag must be further out", deeper > shallower)
        val extreme = playerSheetDragProgress(1f, -100000f, 0f, travel, limit)
        val extra = (extreme - 1f) * travel
        assertTrue("asymptote <= limit+eps actual=$extra", extra <= limit + 1e-2f)
        assertTrue("asymptote approaches limit actual=$extra", extra > 200f)
    }

    @Test
    fun zeroLimitDegradesToHardClamp() {
        assertEquals(1f, playerSheetDragProgress(1f, -500f, 0f, 2000f, 0f), 0f)
        assertEquals(72f, SHEET_OVERDRAG_LIMIT_DP, 0f)
        assertEquals(0.55f, SHEET_OVERDRAG_COEFFICIENT, 0f)
    }
}