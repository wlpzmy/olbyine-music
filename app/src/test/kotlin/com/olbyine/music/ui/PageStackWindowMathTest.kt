package com.olbyine.music.ui

import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PageStackWindowMathTest {
    private val mini = Rect(44f, 2130f, 182f, 2268f)

    @Test fun containerStartsAtMiniCard() {
        val c = sheetContainerTransform(0f, mini, 1080f, 2400f)
        assertEquals(mini.left, c.dx, 1e-3f)
        assertEquals(mini.top, c.dy, 1e-3f)
        assertEquals(mini.width / 1080f, c.scale, 1e-4f)
    }

    @Test fun containerEndsFullScreen() {
        val c = sheetContainerTransform(1f, mini, 1080f, 2400f)
        assertEquals(0f, c.dx, 1e-4f)
        assertEquals(0f, c.dy, 1e-4f)
        assertEquals(1f, c.scale, 1e-4f)
    }

    @Test fun visibilityRemapReachesOneAtKnee() {
        assertEquals(1f, motionVisualProgress(.95f), 0f)
        assertEquals(.5f / .95f, motionVisualProgress(.5f), 1e-5f)
        assertTrue(motionVisualProgress(.94f) <= 1f)
        assertEquals(1f, sheetVisualProgress(1.3f), 0f)
    }
}
