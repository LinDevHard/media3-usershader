package com.rinwave.media3.usershader.exoplayer

import kotlin.test.*

class FrameRateEstimatorTest {
    private val estimator = FrameRateEstimator()

    private fun estimates(times: List<Long>) = times.mapNotNull(estimator::add)

    /** Matroska rounds to whole milliseconds. */
    private fun times(fps: Double, frames: Int, startMs: Long = 0) = List(frames) { (startMs + (it * 1000 / fps).toLong()) * 1000 }

    @Test fun findsTheRateOfRoundedTimes() {
        for (fps in listOf(23.976, 25.0, 59.94)) {
            val found = estimates(times(fps, 200, startMs = 5000))
            assertTrue(found.size >= 3, "$fps: $found")
            for (rate in found) assertEquals(fps, rate, fps * 0.01)
        }
    }

    @Test fun unevenGapsGiveNoRate() = assertEquals(emptyList(), estimates(times(24.0, 400).filterIndexed { index, _ -> index % 10 != 0 }))

    @Test fun aSeekStartsOver() {
        assertEquals(emptyList(), estimates(times(24.0, 40, startMs = 60_000) + times(24.0, 40)))
        assertEquals(24.0, estimates(times(24.0, 60, startMs = 90_000)).single(), 0.3)
    }
}
