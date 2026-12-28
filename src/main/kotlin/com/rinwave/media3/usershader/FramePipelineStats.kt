package com.rinwave.media3.usershader

/** Nearest-rank percentiles of up to 120 recent observations, in nanoseconds. */
public data class FrameDurations(
    public val samples: Int,
    public val p50Ns: Long,
    public val p95Ns: Long,
)

/**
 * Snapshot since configure. Flush resets frame counts and wall times only. Null durations have no samples yet.
 * Wall times include scheduling and driver stalls. GPU samples rotate independently.
 * [outputHold] ends at Media3 texture release, not display scanout.
 * [inputGap] measures release to next queue entry, including normal playback pacing.
 */
public data class FramePipelineStats(
    public val frames: Long,
    public val inputInterval: FrameDurations?,
    public val queueToDraw: FrameDurations?,
    public val drawWall: FrameDurations?,
    public val presentWall: FrameDurations?,
    public val outputHold: FrameDurations?,
    public val inputGap: FrameDurations?,
    public val outputsInFlight: Int,
    public val graphGpu: FrameDurations?,
    public val presentGpu: FrameDurations?,
    /** Time from inserting the graph start fence until it signals, clamped at zero. */
    public val gpuQueueLatency: FrameDurations? = null,
    /** Gap from previous graph completion to next submission. Other GPU clients may still be busy. */
    public val gpuIdleEstimate: FrameDurations? = null,
    /** Median graph duration of valid samples 11–40, after warm-up. */
    public val baselineGpuNs: Long? = null,
    /** Median change for the latest 30 subsequent graph samples. Positive means slower. */
    public val gpuChangePercent: Double? = null,
    /** Maximum simultaneous output leases since configuration or flush. */
    public val peakOutputsInFlight: Int = 0,
)
