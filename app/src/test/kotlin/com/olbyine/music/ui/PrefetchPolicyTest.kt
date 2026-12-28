package com.olbyine.music.ui

import com.olbyine.music.ui.motion.PrefetchPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrefetchPolicyTest {
    @Test fun disabledOrBlankNeverStarts() {
        val p = PrefetchPolicy(clock = { 0L })
        assertFalse(p.shouldStart("a", enabled = false))
        assertFalse(p.shouldStart(""))
        assertTrue(p.shouldStart("a"))
    }

    @Test fun markedKeyNotStartedAgainAndPrunedAfterTtl() {
        var now = 1_000L
        val p = PrefetchPolicy(ttlMs = 15_000L, maxEntries = 2, clock = { now })
        p.mark("a")
        assertTrue(p.contains("a"))
        assertFalse(p.shouldStart("a"))
        now += 15_001L
        assertTrue(p.shouldStart("a"))
    }

    @Test fun maxEntriesEvictsOldest() {
        val p = PrefetchPolicy(maxEntries = 2, clock = { 0L })
        p.mark("a"); p.mark("b"); p.mark("c")
        assertEquals(2, p.size())
        assertFalse(p.contains("a"))
        assertTrue(p.contains("b") && p.contains("c"))
        p.clear()
        assertEquals(0, p.size())
    }
}
