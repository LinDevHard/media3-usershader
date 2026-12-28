package com.rinwave.media3.usershader.internal.profiling

import com.rinwave.media3.usershader.FrameDurations
import com.rinwave.media3.usershader.RuntimeShaderPass
import kotlin.test.*

class HostPassProfilerTest {
    private var wall = 0L
    private var active = 0L
    private val host = HostPassProfiler(RuntimeShaderPass("cnn", 32, 32), { wall }, { active })

    @Test fun separatesActiveTimeAndCalls() {
        val draw = host.wrap {
            wall += 10
            active += 5
            host.measure(HostPassProfiler.Call.DISPATCH) { wall += 20 }
            host.measure(HostPassProfiler.Call.BARRIER) { wall += 30 }
            host.measure(HostPassProfiler.Call.FLUSH) { wall += 40 }
        }
        repeat(130) { draw() }
        with(host.snapshot()) {
            assertEquals(FrameDurations(120, 100, 100), wall)
            assertEquals(5L, threadCpu?.p95Ns)
            assertEquals(20L, dispatch?.p95Ns)
            assertEquals(30L, barrier?.p95Ns)
            assertEquals(40L, flush?.p95Ns)
        }
        host.reset()
        assertNull(host.snapshot().wall)
        assertNull(host.snapshot().dispatch)
    }

    @Test fun ignoresFailuresAndUnavailableCpuClock() {
        assertFailsWith<IllegalStateException> {
            host.wrap {
                host.measure(HostPassProfiler.Call.DISPATCH) { wall++ }
                error("failed")
            }()
        }
        active = -1
        host.wrap { wall++ }()
        with(host.snapshot()) {
            assertEquals(1, wall?.samples)
            assertNull(threadCpu)
            assertNull(dispatch)
        }
    }

    @Test fun gpuTrendIgnoresWarmupAndNonGraphSamples() {
        val flow = FramePipeline()
        repeat(10) { flow.gpu(GraphTimer.GRAPH, 900) }
        repeat(30) { flow.gpu(GraphTimer.GRAPH, 100) }
        repeat(40) { flow.gpu(GraphTimer.PRESENT, 10) }
        assertEquals(100L, flow.snapshot().baselineGpuNs)
        repeat(29) { flow.gpu(GraphTimer.GRAPH, 125) }
        assertNull(flow.snapshot().gpuChangePercent)
        flow.gpu(GraphTimer.GRAPH, 125)
        assertEquals(25.0, flow.snapshot().gpuChangePercent)
        repeat(30) { flow.gpu(GraphTimer.GRAPH, 75) }
        assertEquals(-25.0, flow.snapshot().gpuChangePercent)
    }
}
