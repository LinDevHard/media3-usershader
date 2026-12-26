package com.rinwave.media3.usershader

import kotlin.test.*

class AdaptiveBufferingTest {
    private val bytes = 2560L * 1440 * 8
    private fun choose(fps: Map<Int, Double>, budget: Long = 2 * bytes) =
        AdaptiveBuffering.select(fps, 24.0, 2560, 1440, budget)

    @Test fun ignoresSmallGainsAndRatesAboveTarget() {
        assertEquals(1, choose(mapOf(1 to 5.07, 2 to 5.20, 3 to 4.8)))
        assertEquals(1, choose(mapOf(3 to 29.0, 1 to 24.0)))
        assertEquals(2, choose(mapOf(1 to 16.0, 3 to 24.0, 2 to 23.5)))
    }

    @Test fun enforcesExtraTextureBudget() {
        val rates = mapOf(1 to 10.0, 2 to 15.0, 3 to 20.0)
        assertEquals(1, choose(rates, bytes - 1))
        assertEquals(2, choose(rates, bytes))
        assertEquals(3, choose(rates))
    }

    @Test fun rejectsMissingBaselineAndInvalidMeasurements() {
        assertFailsWith<IllegalArgumentException> { choose(mapOf(2 to 20.0)) }
        assertFailsWith<IllegalArgumentException> { choose(mapOf(1 to Double.NaN)) }
        assertFailsWith<IllegalArgumentException> { choose(mapOf(1 to 22.0, 4 to 23.0)) }
    }
}
