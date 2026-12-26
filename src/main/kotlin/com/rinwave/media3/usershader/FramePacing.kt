package com.rinwave.media3.usershader

/** Playback only. Specify the source cadence and the playback speed before creating the GL program. */
public sealed interface FramePacing {
    public data object Original : FramePacing

    /** Process one input in [stride], starting with the first frame after a flush. */
    public data class Fixed(public val stride: Int) : FramePacing {
        init { require(stride >= 1) }
    }

    /** Adapt to whole-graph fence timings. Without native fences all frames pass through. */
    public data class Adaptive(
        public val sourceFps: Double,
        public val playbackSpeed: Double = 1.0,
        public val maxStride: Int = 2,
    ) : FramePacing {
        init {
            require(sourceFps.isFinite() && sourceFps > 0)
            require(playbackSpeed.isFinite() && playbackSpeed > 0)
            require(maxStride >= 1)
        }
    }
}

/** GL thread only. Never change the selection on an individual slow frame. */
internal class FramePacer(private val mode: FramePacing) {
    private val samples = LongArray(20)
    private var used = 0
    private var recovery = 0
    private var lastPts: Long? = null
    private var remaining = 0
    var stride = (mode as? FramePacing.Fixed)?.stride ?: 1
        private set
    var skipped = 0L
        private set

    fun reset() {
        lastPts = null
        remaining = 0
        skipped = 0
        used = 0
        recovery = 0
        stride = (mode as? FramePacing.Fixed)?.stride ?: 1
    }

    fun sample(ns: Long) {
        if (mode !is FramePacing.Adaptive || ns <= 0) return
        samples[used++] = ns
        if (used < samples.size) return
        used = 0
        samples.sort()
        val load = samples[18] * mode.sourceFps * mode.playbackSpeed / 1e9
        if (load > stride) {
            stride = kotlin.math.ceil(load).toInt().coerceAtMost(mode.maxStride)
            recovery = 0
        } else if (stride > 1 && load <= (stride - 1) * 0.9) {
            if (++recovery == 3) {
                stride--
                recovery = 0
            }
        } else recovery = 0
    }

    fun started(ptsUs: Long) {
        lastPts = ptsUs
        remaining = stride - 1
    }

    fun accept(ptsUs: Long): Boolean {
        val previous = lastPts
        val keep = when {
            previous == null || ptsUs <= previous || stride == 1 -> true
            mode is FramePacing.Adaptive -> (ptsUs - previous) * mode.sourceFps >= (stride - 0.5) * 1e6
            else -> remaining == 0
        }
        if (keep) {
            started(ptsUs)
        } else {
            skipped++
            if (mode is FramePacing.Fixed) remaining--
        }
        return keep
    }
}
