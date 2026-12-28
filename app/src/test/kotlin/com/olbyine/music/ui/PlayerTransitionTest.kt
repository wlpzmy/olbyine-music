package com.olbyine.music.ui

import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class PlayerTransitionTest {
    private val mini = Rect(44f, 2130f, 182f, 2268f)
    private val full = Rect(82f, 604f, 998f, 1520f)

    @Test
    fun artworkUsesMeasuredEndpoints() {
        assertEquals(mini, playerArtworkRect(0f, mini, full))
        assertEquals(full, playerArtworkRect(1f, mini, full))
    }

    @Test
    fun artworkMatchesReferenceMotionSamples() {
        val samples = listOf(
            .096f to Rect(84f, 1984f, 364f, 2264f),
            .173f to Rect(108f, 1876f, 492f, 2260f),
            .277f to Rect(124f, 1732f, 632f, 2244f),
            .418f to Rect(132f, 1544f, 784f, 2196f),
            .603f to Rect(116f, 1288f, 912f, 2084f),
            .772f to Rect(98f, 1028f, 974f, 1904f),
        )
        samples.forEach { (progress, expected) ->
            val actual = playerArtworkRect(progress, mini, full)
            assertEquals(expected.left, actual.left, 6f)
            assertEquals(expected.top, actual.top, 6f)
            assertEquals(expected.right, actual.right, 6f)
            assertEquals(expected.bottom, actual.bottom, 6f)
        }
    }

    @Test
    fun artworkHasNoThresholdJumpOrOvershoot() {
        var previous = mini
        for (step in 1..1000) {
            val current = playerArtworkRect(step / 1000f, mini, full)
            assertTrue(current.width >= previous.width)
            assertTrue(current.width <= full.width)
            assertTrue(current.top <= previous.top)
            assertTrue(abs(current.left - previous.left) < 2f)
            assertTrue(abs(current.top - previous.top) < 4f)
            assertTrue(current.bottom <= previous.bottom)
            previous = current
        }
    }

    @Test
    fun fastDragKeepsTravelBeforeTheFirstDeliveredMove() {
        val travel = 1553f
        assertEquals(0f, playerSheetDragProgress(1f, 1640f, 18f, travel), 0f)
        assertEquals(1f - 300f / travel, playerSheetDragProgress(1f, 318f, 18f, travel), .00001f)
        assertEquals(1f, playerSheetDragProgress(1f, 0f, 18f, travel), 0f)
    }

    @Test
    fun sheetDragOverdragIsSoftLimitedAboveFullOpen() {
        val travel = 2000f
        val limit = 216f
        val p = playerSheetDragProgress(1f, -500f, 0f, travel, limit)
        assertTrue(p > 1f)
        assertTrue((p - 1f) * travel <= limit + 1e-3f)
        // 未超过 1 的向下拖拽与 4 参旧行为一致
        assertEquals(1f - 600f / travel, playerSheetDragProgress(1f, 600f, 0f, travel, limit), 1e-5f)
    }

    @Test
    fun sheetDragDefaultsToHardClampWhenLimitOmitted() {
        for (d in listOf(-400f, -50f, 0f, 100f, 1553f, 3000f)) {
            val expected = (1f - (d - 18f) / 1553f).coerceIn(0f, 1f)
            assertEquals(expected, playerSheetDragProgress(1f, d, 18f, 1553f), 1e-6f)
        }
    }

    @Test
    fun miniContentIsOpaqueWhileHoldingAtCollapsedEndpoint() {
        assertEquals(1f, playerMiniAlpha(0f), 0f)
        assertEquals(0f, playerMiniAlpha(1f), 0f)
        assertTrue(playerMiniAlpha(.05f) > .8f)
        assertEquals(0f, playerMiniAlpha(.35f), 0f)
    }

    @Test
    fun fullContentAppearsAfterArtworkHasExpanded() {
        assertEquals(1f, playerContentAlpha(.06f), 0f)
        assertEquals(0f, playerContentAlphaLegacy(.4f), 0f)
        assertTrue(playerArtworkRect(.4f, mini, full).width > full.width * .6f)
        assertTrue(playerContentAlphaLegacy(.7f) > .5f)
        assertEquals(1f, playerContentAlpha(1f), 0f)
        assertEquals(1f, playerContentAlphaLegacy(1f), 0f)
    }
}
