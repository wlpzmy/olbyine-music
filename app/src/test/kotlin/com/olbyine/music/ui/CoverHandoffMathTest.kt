package com.olbyine.music.ui

import androidx.compose.ui.geometry.Rect
import com.olbyine.music.ui.motion.CoverOrigins
import com.olbyine.music.ui.motion.lerpRect
import com.olbyine.music.ui.motion.rectDistance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CoverHandoffMathTest {
    private val card = Rect(10f, 20f, 110f, 120f)
    private val header = Rect(180f, 100f, 420f, 340f)

    @Test fun lerpEndpointsAndMiddle() {
        assertEquals(card, lerpRect(card, header, 0f))
        assertEquals(header, lerpRect(card, header, 1f))
        val mid = lerpRect(card, header, .5f)
        assertEquals((card.left + header.left) / 2f, mid.left, 1e-4f)
        assertEquals((card.bottom + header.bottom) / 2f, mid.bottom, 1e-4f)
    }

    @Test fun lerpClampsOutsideUnit() {
        assertEquals(card, lerpRect(card, header, -1f))
        assertEquals(header, lerpRect(card, header, 2f))
    }

    @Test fun distanceIsSymmetricAndZeroForSame() {
        assertEquals(0f, rectDistance(card, card), 0f)
        assertEquals(rectDistance(card, header), rectDistance(header, card), 1e-4f)
        assertEquals(780f, rectDistance(card, header), 1e-4f)
    }

    @Test fun pickPrefersRoleWithFallback() {
        assertEquals(header, CoverOrigins.pick(true, card, header))
        assertEquals(card, CoverOrigins.pick(false, card, header))
        assertEquals(card, CoverOrigins.pick(true, card, null))
        assertEquals(header, CoverOrigins.pick(false, null, header))
        assertNull(CoverOrigins.pick(true, null, null))
    }
}
