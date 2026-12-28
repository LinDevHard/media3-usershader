package com.rinwave.media3.usershader

import com.rinwave.media3.usershader.internal.graph.GraphPlan
import com.rinwave.media3.usershader.internal.graph.PlannedPass
import com.rinwave.media3.usershader.internal.graph.ShaderStages
import com.rinwave.media3.usershader.internal.graph.estimateTraffic
import com.rinwave.media3.usershader.internal.profiling.FramePipeline
import kotlin.test.*

class ShaderPerformanceTest {
    private val pass = UserShaderParser.parse(
        "//!HOOK MAIN\n//!BIND HOOKED\nvec4 hook() { return HOOKED_tex(HOOKED_pos); }",
    ).passes.single()

    private fun step(width: Int, stage: String = "MAIN", save: String = "HOOKED") =
        PlannedPass(pass.copy(save = save, binds = listOf("HOOKED", "MAIN", "LUT")), stage, stage, width, 1)

    @Test fun countsReusedTargetsAndDeduplicatesAliases() {
        val plan = GraphPlan(listOf(step(4), step(4), step(4)), 4, 1, emptyList())
        assertEquals(ShaderTrafficEstimate(64, 96, 32), plan.estimateTraffic())
    }

    @Test fun usesProducerSizeAndPostAliasForPresentation() {
        val plan = GraphPlan(listOf(step(8), step(4, ShaderStages.POST, "tmp")), 8, 1, emptyList(), ShaderStages.POST)
        assertEquals(ShaderTrafficEstimate(64, 96, 64), plan.estimateTraffic())
    }

    @Test fun convertsFrameBytesAtTargetRate() {
        val traffic = ShaderTrafficEstimate(0, 1L shl 29, 1L shl 29)
        assertEquals(23.976, traffic.gibPerSecond(23.976))
        assertFailsWith<IllegalArgumentException> { traffic.gibPerSecond(Double.NaN) }
    }

    @Test fun reportsIndependentOverrunsAndSkipsSparseData() {
        val stats = FramePipeline().snapshot().copy(
            graphGpu = FrameDurations(20, 10, 41000000),
            presentGpu = FrameDurations(19, 10, 50000000),
            drawWall = FrameDurations(20, 10, 40000000),
            outputHold = FrameDurations(20, 10, 42000000),
            inputInterval = FrameDurations(20, 10, 43000000),
        )
        val report = stats.analyze(25.0)
        assertEquals(4, report.measured.size)
        assertEquals(setOf(ShaderPressure.GPU_GRAPH, ShaderPressure.OUTPUT_HOLD), report.overBudget)
        assertTrue(stats.analyze(20.0).overBudget.isEmpty())
        assertFailsWith<IllegalArgumentException> { stats.analyze(0.0) }
    }
}
