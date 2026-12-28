package com.olbyine.music.ui

import com.olbyine.music.ui.motion.ContentBounceState
import com.olbyine.music.ui.motion.contentHeadCapPx
import com.olbyine.music.ui.motion.contentPullCapPx
import com.olbyine.music.ui.motion.contentRow0PullCapPx
import com.olbyine.music.ui.motion.headWeight
import com.olbyine.music.ui.motion.rowWeight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ContentBounceMathTest {
    @Test fun rowWeightDecaysFrom55() {
        assertEquals(.55f, rowWeight(0), 1e-5f)
        assertTrue(rowWeight(1) < rowWeight(0))
        assertTrue(rowWeight(10) < .06f)
    }

    @Test fun headWeightRampsFrom35To45At48dp() {
        assertEquals(.35f, headWeight(0f, 3f), 1e-5f)
        assertEquals(.45f, headWeight(144f, 3f), 1e-5f)
        assertEquals(.45f, headWeight(500f, 3f), 1e-5f)
    }

    @Test fun capsScaleWithDensity() {
        assertEquals(216f, contentPullCapPx(3f), 1e-4f)
        assertEquals(108f, contentHeadCapPx(3f), 1e-4f)
        assertEquals(144f, contentRow0PullCapPx(3f), 1e-4f)
    }

    @Test fun dragPopulatesLayersAndReleaseClears() {
        val st = ContentBounceState()
        st.drag(100f, 3f)
        assertEquals(100f * .35f, st.headerPx, 1e-3f)
        assertEquals(100f * .55f, st.row0Px, 1e-3f)
        assertTrue(st.imagePx > 0f)
        st.release()
        assertEquals(0f, st.headerPx, 0f)
        assertEquals(0f, st.row0Px, 0f)
        assertEquals(0f, st.imagePx, 0f)
    }
}
