package com.olbyine.music.ui

import com.olbyine.music.ui.motion.LocalPageTransitioning
import com.olbyine.music.ui.motion.TransitionBudget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class TransitionBudgetTest {
    @Test fun reportTracksActiveKeys() {
        TransitionBudget.clear()
        assertEquals(0, TransitionBudget.active())
        TransitionBudget.report("a", true)
        TransitionBudget.report("b", true)
        assertEquals(2, TransitionBudget.active())
        TransitionBudget.report("a", false)
        assertEquals(1, TransitionBudget.active())
        TransitionBudget.clear()
        assertEquals(0, TransitionBudget.active())
    }

    @Test fun defaultPageTransitioningIsFalse() {
        var value = true
        value = LocalPageTransitioning.defaultValue
        assertFalse(value)
    }
}
