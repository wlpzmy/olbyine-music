package com.olbyine.music.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** U-05（P0-3）：backdropSource 按需录制——enabled 门控关时零录制、开时计数、默认 {true} 与基线一致。 */
class BackdropGateTest {

    @Test
    fun disabledGateSkipsRecording() {
        val source = BackdropSource()
        assertFalse(source.gate(false))
        assertFalse(source.gate(false))
        assertFalse(source.gate(false))
        assertEquals("disabled gate must not record", 0, source.records)
    }

    @Test
    fun enabledGateRecords() {
        val source = BackdropSource()
        assertTrue(source.gate(true))
        assertEquals(1, source.records)
        assertTrue(source.gate(true))
        assertEquals(2, source.records)
    }

    @Test
    fun toggleGateStopsRecordingWhenDisabled() {
        val source = BackdropSource()
        var enabled = true
        assertTrue(source.gate(enabled))
        assertTrue(source.gate(enabled))
        enabled = false
        assertFalse(source.gate(enabled))
        assertFalse(source.gate(enabled))
        assertEquals(2, source.records)
        enabled = true
        assertTrue(source.gate(enabled))
        assertEquals(3, source.records)
    }

    @Test
    fun defaultEnabledMatchesBaselineAlwaysRecord() {
        // Modifier.backdropSource(source) 的默认 enabled 值：与基线一样永远录制
        assertTrue(DefaultBackdropEnabled())
        val source = BackdropSource()
        assertTrue(source.gate(DefaultBackdropEnabled()))
        assertEquals(1, source.records)
    }
}