@file:OptIn(UnstableApi::class)

package com.rinwave.media3.usershader.internal.runtime

import android.opengl.GLES31
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import com.rinwave.media3.usershader.ComputePrecision
import com.rinwave.media3.usershader.OptimizationRefusal
import com.rinwave.media3.usershader.ShaderDiagnostics
import com.rinwave.media3.usershader.ShaderDocument
import com.rinwave.media3.usershader.ShaderOptimization
import com.rinwave.media3.usershader.UserShaderException
import com.rinwave.media3.usershader.internal.gl.FragmentProgram
import com.rinwave.media3.usershader.internal.gl.ResourceScope
import com.rinwave.media3.usershader.internal.gl.StageSource
import com.rinwave.media3.usershader.internal.gl.stages
import com.rinwave.media3.usershader.internal.graph.GraphPlan
import com.rinwave.media3.usershader.internal.graph.OnRefused
import com.rinwave.media3.usershader.internal.graph.PlannedPass
import com.rinwave.media3.usershader.internal.graph.PreparedGraph
import com.rinwave.media3.usershader.internal.graph.RuntimeCapabilities
import com.rinwave.media3.usershader.internal.graph.TargetLayout
import com.rinwave.media3.usershader.internal.graph.estimateMemory
import com.rinwave.media3.usershader.internal.graph.targetLayout
import com.rinwave.media3.usershader.internal.optimization.LoweredPass
import com.rinwave.media3.usershader.internal.optimization.LoweredSource
import com.rinwave.media3.usershader.internal.optimization.split
import com.rinwave.media3.usershader.internal.parser.ComputeLayout

/** A compiled pass: an ordinary fragment program or a compute program. */
internal sealed interface PassProgram {
    class Fragment(val program: FragmentProgram) : PassProgram
    class Compute(val programId: Int, val layout: ComputeLayout, val lowered: Lazy<LoweredSource>?) : PassProgram
}

/** What the driver accepted. [plan] may be less optimized than the prepared one. */
internal class CompiledGraph(
    val plan: GraphPlan,
    val programs: List<PassProgram>,
    val layout: TargetLayout,
    /** The last pass draws into the framebuffer of Media3. */
    val direct: Boolean,
    val lumaPacked: Boolean,
    val refusals: List<OptimizationRefusal>,
)

/** Compiles the passes of one graph. [scope] owns the programs. */
internal class GraphCompiler(
    private val document: ShaderDocument,
    private val paramValues: Map<String, Float>,
    private val precision: ComputePrecision,
    private val caps: RuntimeCapabilities,
    private val diagnostics: ShaderDiagnostics,
    private val scope: ResourceScope,
    /** Links the stages, or takes the program from the cache. */
    private val link: (List<StageSource>) -> Int,
) {
    /** Undoes merging and packing step by step while the driver rejects them. */
    fun compile(prepared: PreparedGraph, narrowing: Boolean, rendersDirectly: (GraphPlan) -> Boolean): CompiledGraph {
        val refusals = prepared.refusals.toMutableList()
        val separate = prepared.separate.toMutableList()
        val packedSeparate = prepared.packedSeparate.toMutableList()
        fun refuse(optimization: ShaderOptimization, into: MutableList<OptimizationRefusal> = refusals): OnRefused =
            { step, reason -> into += OptimizationRefusal(optimization, step?.pass?.desc, reason) }
        if (diagnostics.narrowTargetsEnabled && !caps.narrowTargets) {
            refuse(ShaderOptimization.NARROW_TARGETS)(null, "the GPU cannot render to R16F and RG16F textures")
        }
        var plan = prepared.plan
        var unpacked = prepared.unpacked
        val compiled = mutableMapOf<Pair<PlannedPass, Boolean>, PassProgram>()
        while (true) {
            val direct = rendersDirectly(plan)
            val layout = plan.targetLayout(document, narrowing, direct, diagnostics.targetReuseEnabled)
            diagnostics.checkBudget(plan.estimateMemory(layout.slots, document, prepared.bound, direct, layout.channels))
            try {
                val programs = plan.passes.mapIndexed { index, planned ->
                    val isFinal = direct && index == plan.passes.lastIndex
                    compiled.getOrPut(planned to isFinal) { compile(planned, isFinal) }
                }
                return CompiledGraph(
                    plan, programs, layout, direct, lumaPacked = unpacked != null,
                    refusals = refusals + if (unpacked != null) packedSeparate else separate,
                )
            } catch (rejected: MergeRejectedException) {
                Log.i(TAG, "'${rejected.step.pass.desc}' stays separate: ${rejected.cause?.message}")
                refuse(ShaderOptimization.PASS_MERGING, if (unpacked != null) packedSeparate else separate)(
                    rejected.step, "the driver rejected the merged pass: ${rejected.cause?.message}",
                )
                plan = plan.split(rejected.step)
            } catch (rejected: UserShaderException) {
                plan = unpacked ?: throw rejected
                unpacked = null
                refuse(ShaderOptimization.LUMA_PACKING)(null, "the driver rejected the packed graph: ${rejected.message}")
                Log.i(TAG, "luma stays unpacked: ${rejected.message}")
            }
        }
    }

    /** The driver accepts the passes of [step] one by one, but maybe not together. */
    private class MergeRejectedException(val step: PlannedPass, cause: UserShaderException) : Exception(cause)

    private fun compile(step: PlannedPass, isFinal: Boolean): PassProgram {
        val stages = step.stages(document, caps, paramValues, isFinal = isFinal, precision = precision)
        val compute = step.pass.compute
        if (compute != null) {
            val id = try {
                link(stages)
            } catch (failure: UserShaderException) {
                throw UserShaderException("compute pass '${step.pass.desc}': ${failure.message}", failure)
            }
            return PassProgram.Compute(scope.own(id) { GLES31.glDeleteProgram(it) }, compute, stages.single().lowered)
        }
        return try {
            PassProgram.Fragment(FragmentProgram(link(stages), scope))
        } catch (failure: UserShaderException) {
            throw if (step.parts.isEmpty()) failure else MergeRejectedException(step, failure)
        }
    }

    /** On demand, because a graph from the cache has not looked at the source yet. */
    fun loweredPasses(graph: CompiledGraph): Lazy<List<LoweredPass>> {
        if (precision == ComputePrecision.HIGH) return lazyOf(emptyList())
        val sources = graph.plan.passes.zip(graph.programs).mapNotNull { (step, program) ->
            (program as? PassProgram.Compute)?.lowered?.let { step.pass.desc to it }
        }
        return lazy { sources.map { (name, source) -> source.value.let { LoweredPass(name, it.precision, it.refusal) } } }
    }

    private companion object {
        const val TAG = "UserShader"
    }
}
