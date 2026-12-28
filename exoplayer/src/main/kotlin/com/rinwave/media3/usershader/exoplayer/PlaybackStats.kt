package com.rinwave.media3.usershader.exoplayer

/** Counts since [ExoPlayerFeedback] was created. */
public class PlaybackStats internal constructor(
    /** Frames that ExoPlayer reported as dropped, in the decoder or after the shader. It reports 50 at a time, and the rest at a pause. */
    public val droppedFrames: Long,
    /** Frames handed to the screen. Android may still not show each of them. */
    public val releasedFrames: Long,
    /** Released frames whose time had already come. */
    public val lateFrames: Long,
    /** How long before its time a frame is released, on average, or null before the first one. Negative when frames are late. */
    public val averageLeadUs: Long?,
    /** Frames per second at normal speed. */
    public val sourceFps: Double,
    public val playbackSpeed: Float,
) {
    override fun toString(): String =
        "PlaybackStats(droppedFrames=$droppedFrames, releasedFrames=$releasedFrames, lateFrames=$lateFrames, " +
            "averageLeadUs=$averageLeadUs, sourceFps=$sourceFps, playbackSpeed=$playbackSpeed)"
}
