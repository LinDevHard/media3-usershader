package com.rinwave.media3.usershader

/** Picks a pool for the next GL program from comparable playback trials on this device. */
public object AdaptiveBuffering {
    /**
     * [releasedFps] maps output buffer count to frames released for display per second.
     * Use one shader, output size, device and playback speed. A single-buffer baseline is required.
     * Prefer the smallest pool within 5% of the best affordable rate, capped at [targetFps].
     * [maxExtraBytes] covers only the extra RGBA16F outputs beyond the first.
     */
    public fun select(
        releasedFps: Map<Int, Double>,
        targetFps: Double,
        outputWidth: Int,
        outputHeight: Int,
        maxExtraBytes: Long,
    ): Int {
        require(targetFps.isFinite() && targetFps > 0)
        require(outputWidth > 0 && outputHeight > 0 && maxExtraBytes >= 0)
        require(1 in releasedFps && releasedFps.all { (count, fps) ->
            count in 1..3 && fps.isFinite() && fps >= 0
        })
        val extra = maxExtraBytes / 8 / outputWidth / outputHeight
        val allowed = releasedFps.filterKeys { it - 1 <= extra }
        val threshold = minOf(targetFps, allowed.values.max()) * 0.95
        return allowed.filterValues { it >= threshold }.keys.min()
    }
}
