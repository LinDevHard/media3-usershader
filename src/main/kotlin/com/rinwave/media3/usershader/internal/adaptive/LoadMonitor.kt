package com.rinwave.media3.usershader.internal.adaptive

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
    private var calmSince: Long? = null
    /** Whether a measured time has shown room to spare since [calmSince]. */
    private var measuredCalm = false

    /** Call before every frame. A pause or a seek starts over. */
    fun frame(now: Long) {
        val last = lastFrame
        if (last != null && now - last > GAP_NS) reset()
        lastFrame = now
        if (calmSince == null) calmSince = now
    }

    fun sample(gpuTimeNs: Long, now: Long) {
        if (used == 0) windowStart = now
        samples[used++] = gpuTimeNs
        if (used < samples.size) return
        used = 0
        samples.sort()
        val median = samples[samples.size / 2]
        slowSince = if (median > frameNs) slowSince ?: windowStart else null
        if (median <= frameNs * CALM_SHARE) measuredCalm = true else disturb()
    }

    fun thermal(severe: Boolean, now: Long) {
        hotSince = if (severe) hotSince ?: now else null
        if (severe) disturb()
    }

    fun overloaded(now: Long): Boolean =
        slowSince.let { it != null && now - it >= SLOW_NS } || hotSince.let { it != null && now - it >= HOT_NS }

    /**
     * Whether there was room to spare and no severe heat for [ns]. Without [timed] nobody
     * measures the graph, so only the heat counts.
     */
    fun calm(now: Long, ns: Long, timed: Boolean): Boolean =
        (measuredCalm || !timed) && calmSince.let { it != null && now - it >= ns }

    /** The calm time starts over with the next frame. */
    private fun disturb() {
        calmSince = null
        measuredCalm = false
    }

    fun reset() {
        disturb()
        used = 0
        slowSince = null
        hotSince = null
        lastFrame = null
    }

    internal companion object {
        const val SLOW_NS = 10_000_000_000

        /** Longer, because a device needs time to cool down after each change. */
        const val HOT_NS = 30_000_000_000

        /** A heavier shader is worth a try while the median leaves 35 % of the frame time free. */
        const val CALM_SHARE = 0.65
        const val GAP_NS = 5_000_000_000
    }
}
