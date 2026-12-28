package com.olbyine.music.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** U-10（R0）：播放页开/合/过拖回位弹簧口径 + 临界阻尼阈值（白盒断言，不走反射）。 */
class MotionUpgradeTest {

    @Test
    fun sheetOpenUsesCriticallyDampedSpring() {
        val spec = sheetSettleSpec(1f)
        assertEquals("opening dampingRatio", 1.0f, spec.dampingRatio, 0f)
        assertEquals("opening stiffness", 196f, spec.stiffness, 0f)
    }

    @Test
    fun sheetCloseUsesCriticallyDampedSpring() {
        val spec = sheetSettleSpec(0f)
        assertEquals("closing dampingRatio", 1.0f, spec.dampingRatio, 0f)
        assertEquals("closing stiffness", 272f, spec.stiffness, 0f)
    }

    @Test
    fun sheetDirectionPicksDifferentSprings() {
        assertNotEquals(sheetSettleSpec(1f), sheetSettleSpec(0f))
        assertEquals(sheetSettleSpec(1f), sheetSettleSpec(0.51f))
        assertEquals(sheetSettleSpec(0f), sheetSettleSpec(0.5f))
        assertEquals(sheetSettleSpec(0f), sheetSettleSpec(0.2f))
    }

    @Test
    fun sheetSpecMatchesNamedConstants() {
        assertEquals(SHEET_OPEN_DAMPING, sheetSettleSpec(1f).dampingRatio, 0f)
        assertEquals(SHEET_OPEN_STIFFNESS, sheetSettleSpec(1f).stiffness, 0f)
        assertEquals(SHEET_CLOSE_DAMPING, sheetSettleSpec(0f).dampingRatio, 0f)
        assertEquals(SHEET_CLOSE_STIFFNESS, sheetSettleSpec(0f).stiffness, 0f)
    }

    @Test
    fun returnSpecIsOverdamped() {
        assertEquals(SheetSpringSpec(1.2f, 169f), SHEET_RETURN_SPEC)
        assertEquals(SHEET_RETURN_DAMPING, SHEET_RETURN_SPEC.dampingRatio, 0f)
        assertEquals(SHEET_RETURN_STIFFNESS, SHEET_RETURN_SPEC.stiffness, 0f)
    }

    @Test
    fun visibilityThresholdIsTighter() {
        assertEquals(0.0002f, SHEET_SPRING_VISIBILITY, 0f)
    }

    @Test
    fun settleUsesVisibilityConstantAndOldValueIsGone() {
        val source = loadSource("src/main/kotlin/com/olbyine/music/ui/PlayerSheet.kt")
        assertTrue(
            "PlayerSheet.kt 缺 visibilityThreshold = SHEET_SPRING_VISIBILITY",
            source.contains("visibilityThreshold = SHEET_SPRING_VISIBILITY"),
        )
        assertFalse("PlayerSheet.kt 仍残留旧阈值 0.0005f", source.contains("0.0005f"))
    }

    private fun loadSource(relative: String): String {
        val candidates = listOf(
            File(relative),
            File("app", relative),
            File("..", relative),
            File("../app", relative),
        )
        val file = candidates.firstOrNull { it.isFile }
        assertNotNull("找不到源码文件 $relative（user.dir=${System.getProperty("user.dir")}）", file)
        return file!!.readText()
    }
}