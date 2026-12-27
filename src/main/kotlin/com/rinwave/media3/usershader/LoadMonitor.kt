package com.rinwave.media3.usershader

/**
 * Tells when the GPU has been unable to keep up for a while. Android's thermal status alone does not
 * show it: ArtCNN lost a fifth of its speed on Adreno 730 while the status stayed at 0.
 *
 * The limit is the whole time between two frames. A GPU lowers its clock until a graph nearly
 * fills that time, so a shorter limit would reject shaders that lose no frames. GL thread only.
 */
internal class LoadMonitor(private val frameNs: Long) {
    private val samples = LongArray(20)
    private var used = 0
    private var windowStart = 0L
    private var slowSince: Long? = null
    private var hotSince: Long? = null
    private var lastFrame: Long? = null

    /** Call before every frame. A pause or a seek starts over. */
    fun frame(now: Long) {
        val last = lastFrame
        if (last != null && now - last > GAP_NS) reset()
        lastFrame = now
    }

    fun sample(gpuTimeNs: Long, now: Long) {
        if (used == 0) windowStart = now
        samples[used++] = gpuTimeNs
        if (used < samples.size) return
        used = 0
        samples.sort()
        slowSince = if (samples[samples.size / 2] > frameNs) slowSince ?: windowStart else null
    }

    fun thermal(severe: Boolean, now: Long) {
        hotSince = if (severe) hotSince ?: now else null
    }

    fun overloaded(now: Long): Boolean =
        slowSince.let { it != null && now - it >= SLOW_NS } || hotSince.let { it != null && now - it >= HOT_NS }

    fun reset() {
        used = 0
        slowSince = null
        hotSince = null
        lastFrame = null
    }

    internal companion object {
        const val SLOW_NS = 10_000_000_000

        /** Longer, because a device needs time to cool down after each change. */
        const val HOT_NS = 30_000_000_000
        const val GAP_NS = 5_000_000_000
    }
}
