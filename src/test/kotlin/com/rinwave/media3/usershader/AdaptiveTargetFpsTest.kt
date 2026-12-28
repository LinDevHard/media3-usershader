package com.rinwave.media3.usershader

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class AdaptiveTargetFpsTest {
    @Test fun acceptsWholeAndFractionalRates() {
        AdaptiveShaderEffect(emptyList(), targetFps = 24)
        AdaptiveShaderEffect(emptyList(), targetFps = 23.976)
    }

    @Test fun rejectsRatesThatGiveNoFrameTime() {
        assertFailsWith<IllegalArgumentException> { AdaptiveShaderEffect(emptyList(), targetFps = 0) }
        for (fps in listOf(0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertFailsWith<IllegalArgumentException> { AdaptiveShaderEffect(emptyList(), targetFps = fps) }
        }
    }

    @Test fun theRateMayChange() {
        val effect = AdaptiveShaderEffect(emptyList(), targetFps = 24)
        effect.targetFps = 47.952
        assertFailsWith<IllegalArgumentException> { effect.targetFps = 0.0 }
        assertEquals(47.952, effect.targetFps)
    }
}
