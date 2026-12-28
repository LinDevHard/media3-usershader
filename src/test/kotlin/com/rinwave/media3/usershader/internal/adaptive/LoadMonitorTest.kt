package com.rinwave.media3.usershader.internal.adaptive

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

    private fun calm(seconds: Int, timed: Boolean = true) = monitor.calm(now, seconds * 1_000_000_000L, timed)

    @Test fun roomToSpareMustLast() {
        play(89, { 25 })
        assertFalse(calm(90))
        play(3, { 25 })
        assertTrue(calm(90))
        play(3, { 30 })
        assertFalse(calm(1))
        play(60, { 25 })
        play(2, { 25 }, severe = true)
        play(60, { 25 })
        assertFalse(calm(90))
        assertTrue(calm(55))
        now += 6_000_000_000
        play(5, { 25 })
        assertFalse(calm(10))
    }

    @Test fun singleSlowFramesDoNotDisturbTheCalm() {
        play(92, { if (it % 3 == 0) 200 else 20 })
        assertTrue(calm(90))
    }

    @Test fun withoutTimesOnlyTheHeatDisturbs() {
        repeat(25 * 91) { now += frame; monitor.frame(now); monitor.thermal(false, now) }
        assertFalse(calm(90))
        assertTrue(calm(90, timed = false))
        monitor.thermal(true, now)
        assertFalse(calm(0, timed = false))
    }

    @Test fun pausesAndChangesStartOver() {
        assertFalse(play(9, { 50 }))
        now += 6_000_000_000
        assertFalse(play(9, { 50 }))
        monitor.reset()
        assertFalse(play(9, { 50 }))
    }

    /** Plays while the player reports the share of lost frames every [every] seconds. */
    private fun lose(seconds: Int, share: Double, every: Int = 4, gpuMs: Long = 30) {
        repeat(seconds / every) {
            val start = now
            play(every, { gpuMs })
            monitor.dropped((every * 25 * share).toInt(), start, now)
        }
    }

    @Test fun lastingLossCountsAlthoughTheGpuTimeFits() {
        lose(8, 0.5)
        assertFalse(monitor.losesFrames(now))
        lose(4, 0.5)
        assertTrue(monitor.losesFrames(now))
        assertFalse(monitor.overloaded(now))
        monitor.reset()
        assertFalse(monitor.losesFrames(now))
    }

    @Test fun fewLostFramesOrOneStutterDoNotCount() {
        lose(60, 0.05)
        assertFalse(monitor.losesFrames(now))
        lose(20, 0.2, every = 20)
        assertFalse(monitor.losesFrames(now))
        lose(8, 0.0)
        lose(8, 0.5)
        assertFalse(monitor.losesFrames(now))
    }

    @Test fun anIdleGpuIsNotToBlame() {
        lose(20, 0.5, gpuMs = 10)
        assertFalse(monitor.losesFrames(now))
        assertFalse(calm(10))
    }

    @Test fun lossCountsWithoutGpuTimes() {
        repeat(3) { monitor.dropped(50, it * 4_000_000_000L, (it + 1) * 4_000_000_000L) }
        assertTrue(monitor.losesFrames(12_000_000_000))
        assertFalse(monitor.losesFrames(50_000_000_000))
    }

    @Test fun reportsMustFollowOneAnother() {
        repeat(4) { monitor.dropped(50, it * 8_000_000_000L, it * 8_000_000_000L + 4_000_000_000L) }
        assertFalse(monitor.losesFrames(28_000_000_000))
    }
}
