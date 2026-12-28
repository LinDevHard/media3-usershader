package com.rinwave.media3.usershader.internal.adaptive

/**
 * Tells when the GPU has been unable to keep up for a while. Android's thermal status alone does not
 * show it: ArtCNN lost a fifth of its speed on Adreno 730 while the status stayed at 0.
 *
 * The limit is the whole time between two frames. A GPU lowers its clock until a graph nearly
 * fills that time, so a shorter limit would reject shaders that lose no frames. GL thread only.
 */
internal class LoadMonitor(var frameNs: Long) {
    private val samples = LongArray(20)
    private var used = 0
    private var windowStart = 0L
    private var slowSince: Long? = null
    private var hotSince: Long? = null
    private var lastFrame: Long? = null
    private var calmSince: Long? = null
    /** Whether a measured time has shown room to spare since [calmSince]. */
    private var measuredCalm = false
    private var latestMedian: Long? = null
    private var lossSince: Long? = null
    private var lossEnd = 0L
    private var lossReports = 0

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
        latestMedian = median
        slowSince = if (median > frameNs) slowSince ?: windowStart else null
        if (median <= frameNs * CALM_SHARE) measuredCalm = true else disturb()
    }

    fun thermal(severe: Boolean, now: Long) {
        hotSince = if (severe) hotSince ?: now else null
        if (severe) disturb()
    }

    fun overloaded(now: Long): Boolean =
        slowSince.let { it != null && now - it >= SLOW_NS } || hotSince.let { it != null && now - it >= HOT_NS }

    /** The player lost [dropped] frames between [start] and [end]. Reports should follow one another. */
    fun dropped(dropped: Int, start: Long, end: Long) {
        if (end <= start || dropped.toDouble() * frameNs / (end - start) < LOSS_SHARE) {
            lossSince = null
            return
        }
        disturb()
        if (lossSince == null || start - lossEnd > LOSS_GAP_NS) {
            lossSince = start
            lossReports = 0
        }
        lossEnd = end
        lossReports++
    }

    /**
     * Whether the player has kept losing frames, probably because of the shader. A single report may be about one
     * long stutter. A GPU with half of its time left is not the cause: then the decoder or something else is slow.
     */
    fun losesFrames(now: Long): Boolean {
        val since = lossSince ?: return false
        return lossReports >= 2 && lossEnd - since >= SLOW_NS && now - lossEnd < LOSS_EXPIRES_NS &&
            latestMedian.let { it == null || it >= frameNs / 2 }
    }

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
        latestMedian = null
        lossSince = null
    }

    internal companion object {
        const val SLOW_NS = 10_000_000_000

        /** Longer, because a device needs time to cool down after each change. */
        const val HOT_NS = 30_000_000_000

        /** A heavier shader is worth a try while the median leaves 35 % of the frame time free. */
        const val CALM_SHARE = 0.65
        const val GAP_NS = 5_000_000_000

        /** Losing every tenth frame is visible. */
        const val LOSS_SHARE = 0.1
        const val LOSS_GAP_NS = 1_000_000_000
        const val LOSS_EXPIRES_NS = 30_000_000_000
    }
}
