package com.rinwave.media3.usershader

import kotlin.test.*

class LoadMonitorTest {
    private val frame = 40_000_000L
    private val monitor = LoadMonitor(frame)
    private var now = 0L

    /** Plays [seconds] and tells whether the monitor complained at any time. */
    private fun play(seconds: Int, gpuMs: (Int) -> Long = { 30 }, severe: Boolean = false): Boolean {
        var complained = false
        repeat(seconds * 25) {
            now += frame
            monitor.frame(now)
            monitor.thermal(severe, now)
            monitor.sample(gpuMs(it) * 1_000_000, now)
            complained = complained || monitor.overloaded(now)
        }
        return complained
    }

    @Test fun onlyLastingOverloadCounts() {
        assertFalse(play(60))
        assertFalse(play(8, { 50 }))
        assertFalse(play(5))
        assertFalse(play(8, { 50 }))
        assertTrue(play(5, { 50 }))
    }

    @Test fun singleSlowFramesDoNotCount() = assertFalse(play(60, { if (it % 3 == 0) 200 else 30 }))

    @Test fun aFullButSufficientFrameIsFine() = assertFalse(play(60, { 40 }))

    @Test fun severeHeatCountsLater() {
        assertFalse(play(29, severe = true))
        assertTrue(play(3, severe = true))
    }

    @Test fun pausesAndChangesStartOver() {
        assertFalse(play(9, { 50 }))
        now += 6_000_000_000
        assertFalse(play(9, { 50 }))
        monitor.reset()
        assertFalse(play(9, { 50 }))
    }
}
