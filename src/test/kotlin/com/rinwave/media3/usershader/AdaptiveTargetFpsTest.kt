package com.rinwave.media3.usershader

import kotlin.test.Test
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
}
