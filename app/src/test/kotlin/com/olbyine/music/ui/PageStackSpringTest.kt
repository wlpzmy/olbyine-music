package com.olbyine.music.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** U-12（R0）：PageStack push/pop/手势取消三套临界阻尼弹簧 + 0.0002 收敛阈值。 */
class PageStackSpringTest {

    @Test
    fun pushSpecIsCriticallyDampedAndStiff() {
        val spec = pagePushSpec()
        assertEquals(1f, spec.dampingRatio, 0f)
        assertTrue("push stiffness actual=${spec.stiffness}", spec.stiffness in 503.0f..504.0f)
    }

    @Test
    fun popSpecIsCriticallyDamped() {
        val spec = pagePopSpec()
        assertEquals(1f, spec.dampingRatio, 0f)
        assertTrue("pop stiffness actual=${spec.stiffness}", spec.stiffness in 321.8f..322.8f)
    }

    @Test
    fun gestureCancelSpecIsCriticallyDamped() {
        val spec = pageGestureCancelSpec()
        assertEquals(1f, spec.dampingRatio, 0f)
        assertTrue("gesture stiffness actual=${spec.stiffness}", spec.stiffness in 410.0f..411.6f)
    }

    @Test
    fun allPageSpecsShareVisibilityThresholdAndDamping() {
        assertEquals(0.0002f, PAGE_SPRING_VISIBILITY, 0f)
        listOf(pagePushSpec(), pagePopSpec(), pageGestureCancelSpec()).forEach { spec ->
            assertEquals(1f, spec.dampingRatio, 0f)
            assertEquals(0.0002f, spec.visibilityThreshold ?: Float.NaN, 0f)
        }
        assertEquals(1f, PAGE_SPRING_DAMPING, 0f)
        assertEquals(.28f, PAGE_PUSH_RESPONSE, 0f)
        assertEquals(.35f, PAGE_POP_RESPONSE, 0f)
        assertEquals(.31f, PAGE_GESTURE_RESPONSE, 0f)
    }
}