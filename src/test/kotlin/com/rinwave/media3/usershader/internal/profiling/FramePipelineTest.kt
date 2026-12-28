package com.rinwave.media3.usershader.internal.profiling

import com.rinwave.media3.usershader.FrameDurations
import com.rinwave.media3.usershader.GpuTimingMethod
import com.rinwave.media3.usershader.ShaderDocument
import com.rinwave.media3.usershader.UserShaderGlEffect
import kotlin.test.*

class FramePipelineTest {
    @Test fun tracksOneOutputAndIgnoresUnrelatedReleases() {
        val flow = FramePipeline()
        flow.submitted(10, 12, 15, 18, 20, 7)
        flow.release(8, 21)
        assertEquals(1, flow.snapshot().outputsInFlight)
        flow.release(7, 26)
        flow.release(7, 27)
        assertEquals(0, flow.snapshot().outputsInFlight)
        flow.submitted(30, 32, 35, 38, 40, 7)
        with(flow.snapshot()) {
            assertEquals(2L, frames)
            assertEquals(20L, inputInterval?.p50Ns)
            assertEquals(2L, queueToDraw?.p50Ns)
            assertEquals(8L, drawWall?.p50Ns)
            assertEquals(3L, presentWall?.p50Ns)
            assertEquals(FrameDurations(1, 6, 6), outputHold)
            assertEquals(4L, inputGap?.p50Ns)
        }
        flow.resetFlow()
        flow.release(7, 45)
        flow.submitted(100, 102, 105, 108, 110, 7)
        with(flow.snapshot()) {
            assertEquals(1L, frames)
            assertNull(inputInterval)
            assertNull(outputHold)
            assertNull(inputGap)
        }
    }

    @Test fun separatesGpuWindowsAndEvictsOldest() {
        val flow = FramePipeline()
        for (i in 1L..121L) flow.gpu(GraphTimer.GRAPH, i)
        flow.gpu(0, 999)
        flow.gpu(GraphTimer.PRESENT, 10)
        flow.resetFlow()
        assertEquals(FrameDurations(120, 61, 115), flow.snapshot().graphGpu)
        assertEquals(FrameDurations(1, 10, 10), flow.snapshot().presentGpu)
    }

    @Test fun retriesBusyPresentWithoutNesting() {
        val turns = mutableListOf<Int>()
        val timer = object : GraphTimer {
            override val method = GpuTimingMethod.FENCE
            var active = false
            override fun begin(pass: Int): Boolean {
                assertFalse(active)
                turns += pass
                active = turns.size != 4
                return active
            }
            override fun end() { active = false }
            override fun poll(): Long? = null
            override fun release() = Unit
        }
        val cycle = TimingCycle(timer, 1, present = true)
        repeat(6) {
            cycle.beginFrame()
            cycle.pass(0) {}
            cycle.beginPresent()
            cycle.endPresent()
            cycle.endFrame()
            assertFalse(timer.active)
        }
        assertEquals(listOf(GraphTimer.GRAPH, GraphTimer.GRAPH, 0, GraphTimer.PRESENT, GraphTimer.PRESENT, GraphTimer.GRAPH), turns)
    }

    @Test fun multipleOutputsCanReturnOutOfOrder() {
        val flow = FramePipeline()
        for (id in 1..3) {
            val t = id * 10L
            flow.submitted(t, t, t, t, t, id)
        }
        assertEquals(3, flow.snapshot().outputsInFlight)
        flow.release(2, 40)
        flow.release(2, 41)
        flow.release(1, 50)
        assertEquals(1, flow.snapshot().outputsInFlight)
        flow.submitted(60, 60, 60, 60, 60, 2)
        flow.release(3, 90)
        assertEquals(FrameDurations(3, 40, 60), flow.snapshot().outputHold)
        assertEquals(3, flow.snapshot().peakOutputsInFlight)
        flow.resetFlow()
        flow.release(2, 100)
        assertEquals(0, flow.snapshot().peakOutputsInFlight)
        assertNull(flow.snapshot().outputHold)
    }

    @Test fun capacityIsBoundedAndDefaultsToOne() {
        val effect = UserShaderGlEffect(ShaderDocument.EMPTY)
        assertEquals(1, effect.outputBufferCount)
        effect.outputBufferCount = 3
        assertFailsWith<IllegalArgumentException> { effect.outputBufferCount = 4 }
        assertFailsWith<IllegalArgumentException> { effect.outputBufferCount = 0 }
        assertEquals(3, effect.outputBufferCount)
    }
}
