package com.rinwave.media3.usershader.internal.graph

import android.opengl.GLES30
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import com.rinwave.media3.usershader.OptimizationRefusal
import com.rinwave.media3.usershader.ShaderDocument
import com.rinwave.media3.usershader.ShaderMemoryEstimate
import com.rinwave.media3.usershader.ShaderOptimization
import com.rinwave.media3.usershader.UserShaderException
import com.rinwave.media3.usershader.internal.adaptive.Measurement
import com.rinwave.media3.usershader.internal.optimization.merged
import com.rinwave.media3.usershader.internal.optimization.packedLuma

/** The largest textures of the current GL context. */
internal class TextureLimits(val flat: Int, val volume: Int) {
    companion object {
        /** Call on the GL thread. */
        fun probe(): TextureLimits {
            val value = IntArray(2)
            GLES30.glGetIntegerv(GLES30.GL_MAX_TEXTURE_SIZE, value, 0)
            GLES30.glGetIntegerv(GLES30.GL_MAX_3D_TEXTURE_SIZE, value, 1)
            return TextureLimits(value[0], value[1])
        }
    }
}

/** The graph for one input size before the driver has seen any of it. */
internal class PreparedGraph(
    /** What to build first. */
    val plan: GraphPlan,
    /** What runs if the driver rejects [plan], when that one is packed. */
    val unpacked: GraphPlan?,
    /** Textures and buffers that the passes bind. */
    val bound: Set<String>,
    val refusals: List<OptimizationRefusal>,
    /** What stays separate in the graph as written, and in the packed one. */
    val separate: List<OptimizationRefusal>,
    val packedSeparate: List<OptimizationRefusal>,
)

/** Checks and optimizes [written], without compiling and without GL calls. */
internal fun prepareGraph(
    written: GraphPlan,
    document: ShaderDocument,
    caps: RuntimeCapabilities,
    limits: TextureLimits,
    merging: Boolean,
    packing: Boolean,
    narrowing: Boolean,
    rendersDirectly: (GraphPlan) -> Boolean,
): PreparedGraph {
    val bound = written.boundNames()
    written.checkTextureSizes(limits.flat, document.textures.filter { it.name in bound }, limits.volume)
    written.checkComputeResources(document)
    val refusals = mutableListOf<OptimizationRefusal>()
    val separate = mutableListOf<OptimizationRefusal>()
    val packedSeparate = mutableListOf<OptimizationRefusal>()
    fun refuse(optimization: ShaderOptimization, into: MutableList<OptimizationRefusal>): OnRefused =
        { step, reason -> into += OptimizationRefusal(optimization, step?.pass?.desc, reason) }
    fun merged(plan: GraphPlan, into: MutableList<OptimizationRefusal>) =
        if (merging) plan.merged(caps.mergedReads, refuse(ShaderOptimization.PASS_MERGING, into)) else plan
    fun targetBytes(plan: GraphPlan) = plan.targetMemory(document, bound, narrowing, rendersDirectly(plan)).targetBytes

    val packed = if (packing) {
        written.packedLuma(refuse(ShaderOptimization.LUMA_PACKING, refusals))?.let { merged(it, packedSeparate) }
    } else {
        null
    }
    val plain = merged(written, separate)
    if (packed != null) {
        val bytes = targetBytes(plain)
        val packedBytes = targetBytes(packed)
        if (packedBytes <= bytes) return PreparedGraph(packed, plain, bound, refusals, separate, packedSeparate)
        refuse(ShaderOptimization.LUMA_PACKING, refusals)(null, "the graph would need $packedBytes bytes of targets instead of $bytes")
    }
    return PreparedGraph(plain, null, bound, refusals, separate, packedSeparate)
}

/** The memory of the targets that would be created. */
internal fun GraphPlan.targetMemory(document: ShaderDocument, bound: Set<String>, narrowing: Boolean, direct: Boolean): ShaderMemoryEstimate {
    val layout = targetLayout(document, narrowing, direct)
    return estimateMemory(layout.slots, document, bound, direct, layout.channels)
}

/** All texture and buffer names that the passes bind. */
internal fun GraphPlan.boundNames(): Set<String> = passes
    .flatMap { planned -> planned.pass.binds.map { ShaderGraphPlanner.canonicalStage(it, planned.stage) } }
    .toSet()

/** Two graphs of a shader do the same work per pixel when the same passes run on the same stages. */
internal fun GraphPlan.runsSamePasses(other: GraphPlan): Boolean =
    passes.map { Triple(it.pass, it.hook, it.stage) } == other.passes.map { Triple(it.pass, it.hook, it.stage) }

/**
 * What planning tells about a shader at [size] that was not measured there, or null when its time
 * stays unknown. The time of [measured] counts only if the same passes run at both sizes, because
 * a `//!WHEN` may have changed the graph.
 *
 * @param plan the graph as written for a size
 * @param memory planned bytes of the graph that would run
 */
@UnstableApi
internal fun forecast(
    size: Size,
    maxBytes: Long,
    measured: Pair<Measurement.Timed, Size>?,
    plan: (Size) -> GraphPlan,
    memory: (GraphPlan) -> Long,
): Measurement? = try {
    val graph = plan(size)
    if (graph.passes.isEmpty()) {
        Measurement.Inactive
    } else {
        val bytes = memory(graph)
        when {
            bytes > maxBytes -> Measurement.OverMemory(bytes)
            measured != null && graph.runsSamePasses(plan(measured.second)) ->
                Measurement.Timed(measured.first.scaledTime(measured.second, size), bytes)
            else -> null
        }
    }
} catch (e: UserShaderException) {
    Measurement.Unsupported(e.message.orEmpty())
}

/** Cost grows with the number of pixels. Good enough until the next start can measure. */
@UnstableApi
private fun Measurement.Timed.scaledTime(from: Size, to: Size): Long =
    (gpuTimeNs * (to.width.toDouble() * to.height / (from.width.toDouble() * from.height))).toLong()
