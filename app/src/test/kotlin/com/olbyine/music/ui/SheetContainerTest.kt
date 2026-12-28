package com.olbyine.music.ui

import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Test

class SheetContainerTest {
    private val mini = Rect(44f, 2130f, 182f, 2268f)

    @Test fun pZeroMatchesMiniOriginAndWidth() {
        val c = sheetContainerTransform(0f, mini, 1080f, 2400f)
        assertEquals(mini.left, c.dx, 1e-3f)
        assertEquals(mini.top, c.dy, 1e-3f)
        assertEquals(138f / 1080f, c.scale, 1e-4f)
    }

    @Test fun pHalfInterpolatesLinearly() {
        val c = sheetContainerTransform(.5f, mini, 1080f, 2400f)
        assertEquals(22f, c.dx, 1e-3f)
        assertEquals(1065f, c.dy, 1e-3f)
        assertEquals(609f / 1080f, c.scale, 1e-4f)
    }

    @Test fun pOneIsFullScreenOrigin() {
        val c = sheetContainerTransform(1f, mini, 1080f, 2400f)
        assertEquals(0f, c.dx, 1e-4f)
        assertEquals(0f, c.dy, 1e-4f)
        assertEquals(1f, c.scale, 1e-4f)
    }
}
