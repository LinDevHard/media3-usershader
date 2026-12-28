package com.rinwave.media3.usershader

import com.rinwave.media3.usershader.internal.adaptive.PlaybackProfile

/**
 * What this device has shown about one shader in one precision, see [AdaptiveShaderEffect.profiles].
 * The times during playback only inform: [AdaptiveShaderEffect] chooses by [coldGpuTimeNs].
 */
public class ShaderProfile internal constructor(
    public val candidate: ShaderCandidate,
    public val computePrecision: ComputePrecision,
    /** The short measurement before the first start, or null without one. */
    public val coldGpuTimeNs: Long?,
    playback: PlaybackProfile?,
) {
    /**
     * Median time of one frame after the first 30 seconds of playback, over all sessions, within 2.5 %.
     * Newer samples weigh more. Null without samples. A GPU with little to do lowers its clock, so
     * this may be longer than [coldGpuTimeNs] without any heat.
     */
    public val sustainedP50Ns: Long? = playback?.times?.percentile(0.5)

    /** 95 % of these frames took at most this long. */
    public val sustainedP95Ns: Long? = playback?.times?.percentile(0.95)

    /** How many frames these times come from. Not every frame is measured. */
    public val measuredFrames: Long = playback?.frames ?: 0

    /**
     * The highest `PowerManager` thermal status while frames were measured in the latest session, from
     * `THERMAL_STATUS_NONE`. Null without samples and before Android 10.
     */
    public val thermalStatus: Int? = playback?.thermalStatus

    /** Players that were released after measuring this shader, without an overload. */
    public val successfulSessions: Int = playback?.sessions ?: 0

    /** `System.currentTimeMillis()` of the latest update from playback, or null without one. */
    public val lastMeasuredMs: Long? = playback?.lastMeasuredMs

    override fun toString(): String = "ShaderProfile($candidate $computePrecision, cold=$coldGpuTimeNs, p50=$sustainedP50Ns, " +
        "p95=$sustainedP95Ns, frames=$measuredFrames, thermal=$thermalStatus, sessions=$successfulSessions, last=$lastMeasuredMs)"
}
