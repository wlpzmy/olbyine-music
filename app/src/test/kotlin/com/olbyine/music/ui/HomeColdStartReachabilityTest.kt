package com.olbyine.music.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 真机坏包回归（S+M sm2）：进入首页 300ms 后预组合整页 PlayerSheetHost，
 * 其根 Box 是全屏 pointerInput，命中测试抢占主界面全部点击 → 首页无响应。
 * 锁死修复口径：sheet 不在场时绝不组合播放页插槽。
 */
class HomeColdStartReachabilityTest {
    @Test fun homeColdStartNeverComposesPlayerSheetSlot() {
        assertFalse(PLAYER_PREWARM_ENABLED)
        assertFalse(sheetSlotComposedFor(sheetPresent = false, playerWarm = false))
        assertFalse(sheetSlotComposedFor(sheetPresent = false, playerWarm = true))
    }

    @Test fun playerSheetStillComposesWhenPresent() {
        assertTrue(sheetSlotComposedFor(sheetPresent = true, playerWarm = false))
        assertTrue(sheetSlotComposedFor(sheetPresent = true, playerWarm = true))
    }
}
