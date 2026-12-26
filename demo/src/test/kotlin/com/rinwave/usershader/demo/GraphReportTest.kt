package com.rinwave.usershader.demo

import com.rinwave.media3.usershader.*
import kotlin.test.Test
import kotlin.test.assertEquals

class GraphReportTest {
    private val memory = ShaderMemoryEstimate(96L * 1024 * 1024, 512 * 1024, 0)
    private val passes = List(5) { RuntimeShaderPass("pass $it", 2560, 1440) }
    private val graph = ShaderGraphRuntimeStats(2560, 1440, passes)

    @Test fun showsTheRunningGraph() {
        val timings = passes.mapIndexed { i, pass -> ShaderPassTiming(pass, (i + 1) * 1_000_000L, 9) }
        assertEquals(
            """
            5 active passes, output 2560×1440
            Memory: 96.5 MiB (estimate)
            GPU: 15.2 ms per frame, from fences
            Samples: 120 done (4 late), 2 skipped, 1 invalid
            Slowest: pass 4 5.0 ms, pass 3 4.0 ms, pass 2 3.0 ms
            """.trimIndent(),
            graphReport(graph, memory, GpuTimingMethod.FENCE, 15_200_000, ShaderTimingSamples(120, 4, 2, 1), timings),
        )
    }

    @Test fun saysWhenTheGpuCannotBeTimed() {
        assertEquals(
            "5 active passes, output 2560×1440\nMemory: 96.5 MiB (estimate)\nGPU: no reliable timing on this device",
            graphReport(graph, memory, null, null, ShaderTimingSamples(), emptyList()),
        )
    }

    @Test fun waitsForTheFirstSample() {
        assertEquals(
            "1 active pass, output 2560×1440\nMemory: 96.5 MiB (estimate)\nGPU: waiting for the first sample, from a timer query\n" +
                "Samples: 0 done (0 late), 0 skipped, 0 invalid",
            graphReport(graph.copy(passes = passes.take(1)), memory, GpuTimingMethod.TIMER_QUERY, null, ShaderTimingSamples(), emptyList()),
        )
    }

    @Test fun aFallbackShowsItsReasonAndTheRejectedMemory() {
        assertEquals(
            "Original video, the shader does not run\nReason: budget exceeded\nMemory: 96.5 MiB (estimate)",
            graphReport(graph.copy(passes = emptyList(), degradedReason = "budget exceeded\n"), memory, null, null, ShaderTimingSamples(), emptyList()),
        )
    }

    @Test fun aGraphWithoutActivePassesIsExplained() {
        val report = graphReport(graph.copy(passes = emptyList()), null, null, null, ShaderTimingSamples(), emptyList())
        assertEquals("No active passes: the conditions of this shader do not hold for this video\nOutput 2560×1440", report)
    }

    @Test fun theShaderCanBeOffOrStarting() {
        assertEquals("Waiting for the first frame", graphReport(null, null, null, null, ShaderTimingSamples(), emptyList()))
    }

    @Test fun pipelineWorksWithoutGpuTiming() {
        val sample = FrameDurations(2, 1000000, 2500000)
        val flow = FramePipelineStats(2, sample, sample, sample, sample, null, null, 1, null, null)
        val text = graphReport(graph, memory, null, null, ShaderTimingSamples(), emptyList(), flow)
        assertEquals("Input 1.0/2.5 · Setup 1.0/2.5", text.lines().first { it.startsWith("Input ") })
        assertEquals("Output hold — · Input gap —", text.lines().last())
    }

    @Test fun showsTrafficAndOnlyReportsPressureWithKnownRate() {
        val slow = FrameDurations(25, 1, 50000000)
        val flow = FramePipelineStats(25, null, null, null, null, null, null, 0, slow, null)
        val traffic = ShaderTrafficEstimate(0, 1L shl 29, 1L shl 29)
        val host = ShaderHostTiming(passes[0], null, slow, null, null, null)
        fun report(fps: Double?) = graphReport(
            graph, memory, null, null, ShaderTimingSamples(), emptyList(), flow, listOf(host), traffic, fps,
        )
        kotlin.test.assertContains(report(25.0), "25.00 GiB/s")
        kotlin.test.assertContains(report(25.0), "Check gpu graph")
        kotlin.test.assertContains(report(null), "Wall 50000.0")
        kotlin.test.assertFalse("GiB/s" in report(null))
        kotlin.test.assertFalse("Budget" in report(null))
    }
}
