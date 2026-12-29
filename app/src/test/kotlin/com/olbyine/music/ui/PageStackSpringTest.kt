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

    @Test
    fun heroCardSpecsAreSlowerButStillCriticallyDamped() {
        // R3-FIX6：歌单 Hero 卡片展开/收回逻辑不变，弹簧响应放慢，封面飞行看得清。
        val push = pageHeroPushSpec()
        val pop = pageHeroPopSpec()
        assertEquals(1f, push.dampingRatio, 0f)
        assertEquals(1f, pop.dampingRatio, 0f)
        assertEquals(0.0002f, push.visibilityThreshold ?: Float.NaN, 0f)
        assertEquals(0.0002f, pop.visibilityThreshold ?: Float.NaN, 0f)
        assertEquals(.46f, PAGE_HERO_PUSH_RESPONSE, 0f)
        assertEquals(.44f, PAGE_HERO_POP_RESPONSE, 0f)
        assertTrue("hero push stiffness actual=${push.stiffness}", push.stiffness in 185.5f..187.5f)
        assertTrue("hero pop stiffness actual=${pop.stiffness}", pop.stiffness in 203.0f..205.0f)
        assertTrue(PAGE_HERO_PUSH_RESPONSE > PAGE_PUSH_RESPONSE)
        assertTrue(PAGE_HERO_POP_RESPONSE > PAGE_POP_RESPONSE)
    }
}