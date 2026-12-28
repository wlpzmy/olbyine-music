package com.olbyine.music.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 基线遗留问题：本文件 1.5.0 起就按旧的静态（object）API 书写，而主源码
 * SheetContentScrollConnection 已是实例类（并带 listScrolled 门控），基线测试源码本身编译不过。
 * 这里只修调用形式为实例调用，并给依赖“列表先滚过”语义的两条用例补上前置状态；
 * 6 条断言与期望值逐字未改。
 */
class SheetContentScrollConnectionTest {
    @Test
    fun consumesDownwardRemainderAfterListReachesTop() {
        val connection = SheetContentScrollConnection()
        assertEquals(Offset(0f, 160f), connection.onPostScroll(Offset(0f, 60f), Offset(0f, 160f), NestedScrollSource.UserInput))
    }

    @Test
    fun leavesUpwardMotionAvailableToTheExistingSheet() {
        val connection = SheetContentScrollConnection()
        assertEquals(Offset.Zero, connection.onPostScroll(Offset.Zero, Offset(0f, -60f), NestedScrollSource.UserInput))
    }

    @Test
    fun doesNotConsumeHorizontalRemainder() {
        val connection = SheetContentScrollConnection()
        connection.listScrolled = true
        assertEquals(Offset(0f, 30f), connection.onPostScroll(Offset.Zero, Offset(90f, 30f), NestedScrollSource.UserInput))
    }

    @Test
    fun doesNotInterfereWithMotionAlreadyConsumedByTheList() {
        val connection = SheetContentScrollConnection()
        assertEquals(Offset.Zero, connection.onPostScroll(Offset(0f, 180f), Offset.Zero, NestedScrollSource.UserInput))
    }

    @Test
    fun consumesDownwardFlingRemainder() = runBlocking {
        val connection = SheetContentScrollConnection()
        connection.listScrolled = true
        assertEquals(Velocity(0f, 1600f), connection.onPostFling(Velocity(0f, 900f), Velocity(80f, 1600f)))
    }

    @Test
    fun leavesUpwardFlingAvailable() = runBlocking {
        val connection = SheetContentScrollConnection()
        assertEquals(Velocity.Zero, connection.onPostFling(Velocity.Zero, Velocity(40f, -900f)))
    }
}