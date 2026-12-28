package com.olbyine.music.ui

import androidx.compose.ui.geometry.Offset
import com.olbyine.music.ui.motion.LayeredOverscrollFactory
import com.olbyine.music.ui.motion.OverscrollField
import com.olbyine.music.ui.motion.overscrollRowWeight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Test

class OverscrollFieldTest {
    @Test fun updateStoresOwnerAndOffset() {
        val f = OverscrollField()
        val owner = Any()
        f.update(owner, 4f, -12f)
        assertEquals(Offset(4f, -12f), f.offset)
        assertEquals(owner, f.owner)
        f.reset()
        assertEquals(Offset.Zero, f.offset)
        assertEquals(null, f.owner)
    }

    @Test fun layeredFlagControlsFieldLayered() {
        val f = OverscrollField()
        val effect = IrisOverscrollEffect(f)
        assertEquals(true, effect.fieldLayered())
        f.layered = false
        assertFalse(effect.fieldLayered())
    }

    @Test fun factoryComparesByFieldIdentity() {
        val a = OverscrollField()
        val b = OverscrollField()
        assertEquals(LayeredOverscrollFactory(a), LayeredOverscrollFactory(a))
        assertNotEquals(LayeredOverscrollFactory(a), LayeredOverscrollFactory(b))
    }

    @Test fun rowWeightBaseAndDecay() {
        assertEquals(.85f, overscrollRowWeight(0), 1e-5f)
        assert(overscrollRowWeight(1) < overscrollRowWeight(0))
    }
}
