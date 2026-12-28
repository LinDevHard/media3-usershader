package com.rinwave.media3.usershader

/** Logical intermediate traffic per frame, excluding external textures, LUTs and buffers. */
public data class ShaderTrafficEstimate(
    public val readBytes: Long,
    public val writeBytes: Long,
    public val presentReadBytes: Long,
) {
    public val bytesPerFrame: Long get() = readBytes + writeBytes + presentReadBytes

    /** Demand at the requested cadence, not a hardware bandwidth counter. */
    public fun gibPerSecond(fps: Double): Double {
        require(fps.isFinite() && fps > 0)
        return bytesPerFrame / 1073741824.0 * fps
    }
}

/**
 * Observed budget overruns. Multiple stages can overlap and these flags do not establish causality.
 *
 * New values may come in a minor version, so give a `when` an `else`.
 */
public enum class ShaderPressure {
    GPU_GRAPH, GPU_PRESENT, GPU_QUEUE, GL_DRAW, OUTPUT_HOLD, INPUT_GAP, INPUT_INTERVAL,
}

/** Each metric needs 20 observations. Empty findings alone do not imply smooth playback. */
public data class ShaderPerformanceReport(
    public val frameBudgetNs: Double,
    public val measured: Set<ShaderPressure>,
    public val overBudget: Set<ShaderPressure>,
)

/** Compare p95 to the target frame interval. Allow 10% pacing jitter on input cadence only. */
public fun FramePipelineStats.analyze(fps: Double): ShaderPerformanceReport {
    require(fps.isFinite() && fps > 0)
    val budget = 1e9 / fps
    val measured = linkedSetOf<ShaderPressure>()
    val over = linkedSetOf<ShaderPressure>()
    fun check(stage: ShaderPressure, times: FrameDurations?, limit: Double = budget) {
        if (times == null || times.samples < 20) return
        measured += stage
        if (times.p95Ns > limit) over += stage
    }
    check(ShaderPressure.GPU_GRAPH, graphGpu)
    check(ShaderPressure.GPU_PRESENT, presentGpu)
    check(ShaderPressure.GPU_QUEUE, gpuQueueLatency)
    check(ShaderPressure.GL_DRAW, drawWall)
    check(ShaderPressure.OUTPUT_HOLD, outputHold)
    check(ShaderPressure.INPUT_GAP, inputGap)
    check(ShaderPressure.INPUT_INTERVAL, inputInterval, budget * 1.1)
    return ShaderPerformanceReport(budget, measured, over)
}
