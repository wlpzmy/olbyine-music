package com.olbyine.music.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 真机反馈：播放卡片放大末帧急停/回弹、封面硬切突跳的回归约束。 */
class SmoothSheetFinishTest {
    @Test fun sheetEnvelopeIsC1ZeroSlopeAtKnee() {
        assertEquals(0f, motionVisualProgress(0f), 0f)
        assertEquals(1f, motionVisualProgress(VISUAL_ENVELOPE_KNEE), 0f)
        assertEquals(1f, motionVisualProgress(1f), 0f)
        var prev = 0f
        for (i in 0..1000) {
            val v = motionVisualProgress(i / 1000f)
            assertTrue(v >= prev - 1e-6f)
            assertTrue(v in 0f..1.0001f)
            prev = v
        }
        // 进入落位点前最后 1% 的位移必须很小（速度渐变到 0），不能斜率突降急停
        val before = motionVisualProgress(VISUAL_ENVELOPE_KNEE - 0.01f)
        assertTrue(1f - before < 0.02f)
    }

    @Test fun artworkHandoffIsContinuousSmoothstep() {
        assertEquals(0f, sheetArtworkHandoff(0f), 0f)
        assertEquals(0f, sheetArtworkHandoff(VISUAL_ENVELOPE_KNEE), 0f)
        assertEquals(1f, sheetArtworkHandoff(SHEET_ARTWORK_HANDOFF_END), 0f)
        assertEquals(1f, sheetArtworkHandoff(1f), 0f)
        var prev = 0f
        for (i in 0..1000) {
            val v = sheetArtworkHandoff(i / 1000f)
            assertTrue(v >= prev - 1e-6f)
            assertTrue(v in 0f..1f)
            prev = v
        }
        val mid = (VISUAL_ENVELOPE_KNEE + SHEET_ARTWORK_HANDOFF_END) / 2f
        assertEquals(.5f, sheetArtworkHandoff(mid), 1e-4f)
        // 末段相邻帧交接量连续，不再 0.999 一刀切
        assertTrue(sheetArtworkHandoff(.998f) - sheetArtworkHandoff(.997f) < 0.001f)
    }

    @Test fun sheetOpenSpringIsCriticallyDamped() {
        assertEquals(1.0f, sheetSettleSpec(1f).dampingRatio, 0f)
        assertEquals(1.0f, sheetSettleSpec(0f).dampingRatio, 0f)
        assertEquals(1.0f, SHEET_OPEN_DAMPING, 0f)
    }
}
