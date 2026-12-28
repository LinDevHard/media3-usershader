package com.rinwave.media3.usershader.internal.graph

import com.rinwave.media3.usershader.UserShaderParser
import com.rinwave.media3.usershader.internal.gl.stages
import com.rinwave.media3.usershader.internal.parser.ComputeLayout
import com.rinwave.media3.usershader.internal.profiling.FramePipeline
import kotlin.test.*

class DirectRenderingTest {
    private val doc = UserShaderParser.parse(
        "//!HOOK MAIN\n//!BIND HOOKED\nvec4 hook() { return HOOKED_tex(HOOKED_pos); }",
    )
    private val step = PlannedPass(doc.passes.single(), "MAIN", "MAIN", 64, 32)
    private val graph = GraphPlan(listOf(step), 64, 32, emptyList())

    @Test fun requiresFullFinalFragmentWritingTheDisplayedSlot() {
        assertTrue(graph.canRenderDirectly())
        assertFalse(graph.copy(passes = emptyList()).canRenderDirectly())
        assertFalse(graph.copy(offsetY = 0.5f).canRenderDirectly())
        assertFalse(graph.copy(outputWidth = 32).canRenderDirectly())
        assertFalse(graph.copy(presentSlot = ShaderStages.POST).canRenderDirectly())
        for (pass in listOf(
            step.pass.copy(save = "TMP"),
            step.pass.copy(body = "discard;"),
            step.pass.copy(compute = ComputeLayout(8, 8, 8, 8)),
        )) assertFalse(graph.copy(passes = listOf(step.copy(pass = pass))).canRenderDirectly())
        val post = step.copy(stage = ShaderStages.POST, hook = "OUTPUT")
        assertTrue(graph.copy(passes = listOf(post), presentSlot = ShaderStages.POST).canRenderDirectly())
    }

    @Test fun removesOnlyTheLastWriteAndPresentRead() {
        for (count in 1..4) {
            val plan = graph.copy(passes = List(count) { step })
            val bytes = 64L * 32 * 8
            val memory = plan.estimateMemory(plan.targetSlots(), doc, emptySet(), direct = true)
            assertEquals(minOf(count - 1, 2) * bytes, memory.targetBytes)
            assertEquals(2 * bytes, plan.estimateTraffic().bytesPerFrame - plan.estimateTraffic(true).bytesPerFrame)
        }
    }

    @Test fun onlyDirectOutputForcesOpaqueAlpha() {
        fun fragment(direct: Boolean) = step.stages(doc, RuntimeCapabilities.BASELINE, emptyMap(), direct).last().text
        assertContains(fragment(false), "frag_out = hook();")
        assertContains(fragment(true), "frag_out = vec4(hook().rgb, 1.0);")
        val flow = FramePipeline()
        flow.submitted(1, 2, 0, 0, 5, 7, direct = true)
        assertNull(flow.snapshot().presentWall)
        assertEquals(1, flow.snapshot().outputsInFlight)
    }
}
