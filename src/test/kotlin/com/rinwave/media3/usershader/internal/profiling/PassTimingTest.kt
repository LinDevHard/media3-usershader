package com.rinwave.media3.usershader.internal.profiling

import com.rinwave.media3.usershader.GpuTimingMethod
import com.rinwave.media3.usershader.RuntimeShaderPass
import com.rinwave.media3.usershader.ShaderDiagnostics
import com.rinwave.media3.usershader.ShaderPassTiming
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

internal fun passes(count: Int) = List(count) { RuntimeShaderPass("pass $it", 64, 32) }

class PassTimingTest {
    private class FakeTimer : GraphTimer {
        val log = mutableListOf<String>()
        var busy = false
        private var active = false
        override val method get() = GpuTimingMethod.FENCE
        override fun begin(pass: Int): Boolean {
            check(!active) { "nested sample" }
            if (busy) return false
            active = true
            log += "begin $pass"
            return true
        }
        override fun end() {
            if (active) log += "end"
            active = false
        }
        override fun poll(): Long? = null
        override fun release() = Unit
    }

    private val timer = FakeTimer()

    private fun TimingCycle.frame(passes: Int) {
        beginFrame()
        repeat(passes) { index -> pass(index) { timer.log += "draw $index" } }
        endFrame()
    }

    @Test fun oneSampleIsTakenPerFrameInTurn() {
        val cycle = TimingCycle(timer, passCount = 2)
        repeat(4) { cycle.frame(2) }
        assertEquals(
            listOf(
                "begin -1", "draw 0", "draw 1", "end",
                "begin 0", "draw 0", "end", "draw 1",
                "draw 0", "begin 1", "draw 1", "end",
                "begin -1", "draw 0", "draw 1", "end",
            ),
            timer.log,
        )
    }

    @Test fun withoutPassTimingsEveryFrameTimesTheGraph() {
        val cycle = TimingCycle(timer, passCount = 0)
        repeat(2) { cycle.frame(1) }
        assertEquals(listOf("begin -1", "draw 0", "end", "begin -1", "draw 0", "end"), timer.log)
    }

    @Test fun aPassKeepsItsTurnWhileTheGpuIsBusy() {
        val cycle = TimingCycle(timer, passCount = 1)
        cycle.frame(1)
        timer.busy = true
        repeat(3) { cycle.frame(1) }
        timer.busy = false
        timer.log.clear()
        cycle.frame(1)
        assertEquals(listOf("begin 0", "draw 0", "end"), timer.log)
    }

    @Test fun aFailedPassStillClosesItsSample() {
        val cycle = TimingCycle(timer, passCount = 1)
        cycle.frame(1)
        cycle.beginFrame()
        assertFailsWith<IllegalStateException> { cycle.pass(0) { error("draw failed") } }
        cycle.endFrame()
        assertEquals("end", timer.log.last())
    }

    @Test fun aPassTimeIsTheMedianOfItsLatestSamples() {
        val diagnostics = ShaderDiagnostics()
        diagnostics.startPasses(passes(2))
        assertEquals(listOf(ShaderPassTiming(passes(2)[0], null, 0), ShaderPassTiming(passes(2)[1], null, 0)), diagnostics.passTimings)
        for (time in listOf(5L, 900L, 7L)) diagnostics.addPassSample(1, time)
        assertEquals(ShaderPassTiming(passes(2)[1], 7, 3), diagnostics.passTimings[1])
        // Old samples leave, so the value follows a change of the clock speed.
        repeat(9) { diagnostics.addPassSample(1, 20) }
        assertEquals(ShaderPassTiming(passes(2)[1], 20, 9), diagnostics.passTimings[1])
        assertEquals(null, diagnostics.passTimings[0].gpuTimeNs)
    }
}
