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
)

private class DurationWindow {
    private val times = LongArray(120)
    private var next = 0
    private var size = 0

    fun clear() {
        next = 0
        size = 0
    }

    fun add(ns: Long) {
        times[next] = ns
        next = (next + 1) % times.size
        if (size < times.size) size++
    }

    fun snapshot(): FrameDurations? {
        if (size == 0) return null
        val sorted = times.copyOf(size).apply { sort() }
        return FrameDurations(size, sorted[(size - 1) / 2], sorted[(95 * size - 1) / 100])
    }
}

/** Single-output Media3 pool. GL thread writes, UI reads on demand. */
internal class FramePipeline {
    private val interval = DurationWindow()
    private val setup = DurationWindow()
    private val draw = DurationWindow()
    private val present = DurationWindow()
    private val hold = DurationWindow()
    private val gap = DurationWindow()
    private val graphGpu = DurationWindow()
    private val presentGpu = DurationWindow()
    private val queueLatency = DurationWindow()
    private val idleEstimate = DurationWindow()
    private var frames = 0L
    private var lastInput = 0L
    private var released = 0L
    private var ready = 0L
    private var pendingFbo = -1

    @Synchronized fun resetFlow() {
        interval.clear()
        setup.clear()
        draw.clear()
        present.clear()
        hold.clear()
        gap.clear()
        frames = 0
        pendingFbo = -1
        released = 0L
    }

    @Synchronized fun submitted(input: Long, start: Long, presentStart: Long, presentEnd: Long, end: Long, fbo: Int) {
        if (frames > 0) {
            interval.add(input - lastInput)
            if (released != 0L) gap.add(input - released)
        }
        frames++
        lastInput = input
        setup.add(start - input)
        draw.add(end - start)
        present.add(presentEnd - presentStart)
        ready = end
        pendingFbo = fbo
        released = 0L
    }

    @Synchronized fun release(fbo: Int, now: Long) {
        if (pendingFbo < 0 || pendingFbo != fbo) return
        hold.add(now - ready)
        pendingFbo = -1
        released = now
    }

    @Synchronized fun graphFence(queueNs: Long, idleNs: Long?) {
        queueLatency.add(queueNs)
        if (idleNs != null) idleEstimate.add(idleNs)
    }

    @Synchronized fun gpu(pass: Int, ns: Long) {
        when (pass) {
            GraphTimer.GRAPH -> graphGpu.add(ns)
            GraphTimer.PRESENT -> presentGpu.add(ns)
        }
    }

    @Synchronized fun snapshot(): FramePipelineStats = FramePipelineStats(
        frames, interval.snapshot(), setup.snapshot(), draw.snapshot(), present.snapshot(),
        hold.snapshot(), gap.snapshot(), if (pendingFbo < 0) 0 else 1, graphGpu.snapshot(), presentGpu.snapshot(),
        queueLatency.snapshot(), idleEstimate.snapshot(),
    )
}
