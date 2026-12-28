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
