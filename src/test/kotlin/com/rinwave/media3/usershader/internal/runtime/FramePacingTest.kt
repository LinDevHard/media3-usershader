package com.rinwave.media3.usershader.internal.runtime

import com.rinwave.media3.usershader.FramePacing
import org.junit.Assert.*
import org.junit.Test

class FramePacingTest {
    @Test fun fixedRestartsOnFlushAndRewind() {
        val p = FramePacer(FramePacing.Fixed(3))
        assertEquals(listOf(true, false, false, true), (0L..3L).map(p::accept))
        assertTrue(p.accept(0))
        assertEquals(2L, p.skipped)
        p.reset()
        assertTrue(p.accept(1))
        assertEquals(0L, p.skipped)
    }

    @Test fun adaptiveUsesFreshWindowsAndPtsGaps() {
        val p = FramePacer(FramePacing.Adaptive(24.0))
        repeat(19) { p.sample(100_000_000) }
        p.sample(0)
        assertEquals(1, p.stride)
        p.sample(100_000_000)
        assertEquals(2, p.stride)
        assertTrue(p.accept(0))
        assertFalse(p.accept(41667))
        assertTrue(p.accept(83333))
        assertTrue(p.accept(250000))
        repeat(59) { p.sample(30_000_000) }
        assertEquals(2, p.stride)
        p.sample(30_000_000)
        assertEquals(1, p.stride)
    }

    @Test fun ignoresOneOutlierAndAccountsForSpeed() {
        val p = FramePacer(FramePacing.Adaptive(25.0, 2.0, 3))
        repeat(19) { p.sample(18_000_000) }
        p.sample(200_000_000)
        assertEquals(1, p.stride)
        repeat(20) { p.sample(50_000_000) }
        assertEquals(3, p.stride)
        p.reset()
        assertEquals(1, p.stride)
    }

    @Test fun invalidSettings() {
        assertThrows(IllegalArgumentException::class.java) { FramePacing.Fixed(0) }
        assertThrows(IllegalArgumentException::class.java) { FramePacing.Adaptive(Double.NaN) }
        assertThrows(IllegalArgumentException::class.java) { FramePacing.Adaptive(24.0, 0.0) }
    }
}
