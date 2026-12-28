package com.rinwave.media3.usershader

/**
 * The state of one running graph, from [ShaderDiagnostics.snapshot]. Immutable, so it can go to the
 * UI thread. All parts belong to the same configuration, but the parts that change during playback
 * may be a frame apart.
 */
public class ShaderDiagnosticsSnapshot internal constructor(
    /** What runs, and the reason if the shader does not. */
    public val graph: ShaderGraphRuntimeStats,
    /** See [ShaderDiagnostics.plannedMemory]. */
    public val memory: ShaderMemoryEstimate?,
    /** See [ShaderDiagnostics.traffic]. */
    public val traffic: ShaderTrafficEstimate?,
    public val timing: ShaderTimingSnapshot,
    public val optimizations: ShaderOptimizationSnapshot,
    /** See [ShaderDiagnostics.programCacheHits]. */
    public val programCacheHits: Int,
    /** See [ShaderDiagnostics.programCacheMisses]. */
    public val programCacheMisses: Int,
    /** See [ShaderDiagnostics.frameCounts]. */
    public val frames: ShaderFrameCounts,
    /** See [ShaderDiagnostics.frameStride]. */
    public val frameStride: Int,
    /** See [ShaderDiagnostics.framePipeline]. */
    public val framePipeline: FramePipelineStats?,
    /** See [ShaderDiagnostics.hostTimings]. */
    public val hostTimings: List<ShaderHostTiming>,
) {
    override fun toString(): String =
        "ShaderDiagnosticsSnapshot(graph=$graph, memory=$memory, traffic=$traffic, timing=$timing, " +
            "optimizations=$optimizations, programCacheHits=$programCacheHits, " +
            "programCacheMisses=$programCacheMisses, frames=$frames, frameStride=$frameStride, " +
            "framePipeline=$framePipeline, hostTimings=$hostTimings)"
}

/** GPU times in a [ShaderDiagnosticsSnapshot]. */
public class ShaderTimingSnapshot internal constructor(
    /** See [ShaderDiagnostics.gpuTimingMethod]. */
    public val method: GpuTimingMethod?,
    /** See [ShaderDiagnostics.gpuTimeNs]. */
    public val gpuTimeNs: Long?,
    /** See [ShaderDiagnostics.passTimings]. */
    public val passes: List<ShaderPassTiming>,
    /** See [ShaderDiagnostics.timingSamples]. */
    public val samples: ShaderTimingSamples,
) {
    override fun toString(): String =
        "ShaderTimingSnapshot(method=$method, gpuTimeNs=$gpuTimeNs, passes=$passes, samples=$samples)"
}

/** What was really optimized in a [ShaderDiagnosticsSnapshot]. */
public class ShaderOptimizationSnapshot internal constructor(
    /** See [ShaderDiagnostics.directRenderingActive]. */
    public val directRenderingActive: Boolean,
    /** See [ShaderDiagnostics.lumaPackingActive]. */
    public val lumaPackingActive: Boolean,
    /** See [ShaderDiagnostics.mergedPassCount]. */
    public val mergedPassCount: Int,
    /** See [ShaderDiagnostics.narrowTargetCount]. */
    public val narrowTargetCount: Int,
    /** See [ShaderDiagnostics.effectiveComputePrecision]. */
    public val effectiveComputePrecision: ComputePrecision,
    /** See [ShaderDiagnostics.optimizationRefusals]. */
    public val refusals: List<OptimizationRefusal>,
) {
    override fun toString(): String =
        "ShaderOptimizationSnapshot(directRenderingActive=$directRenderingActive, " +
            "lumaPackingActive=$lumaPackingActive, mergedPassCount=$mergedPassCount, " +
            "narrowTargetCount=$narrowTargetCount, effectiveComputePrecision=$effectiveComputePrecision, " +
            "refusals=$refusals)"
}
