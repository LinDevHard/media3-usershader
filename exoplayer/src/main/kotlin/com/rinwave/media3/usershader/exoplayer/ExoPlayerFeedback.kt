package com.rinwave.media3.usershader.exoplayer

import android.os.Handler
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.video.VideoFrameMetadataListener
import com.rinwave.media3.usershader.AdaptiveShaderEffect

/**
 * Tells [effect] what [player] knows and the effect cannot see:
 *
 * - dropped frames, so that a lighter shader takes over when frames get lost although the GPU time fits or is unknown;
 * - the playback speed and the frame rate of the video, which together set [AdaptiveShaderEffect.targetFps].
 *
 * Create it on the thread of the player, next to `setVideoEffects`, and [close] it on the same thread before you
 * release the player. Use one for each player and effect. Until the frame rate is known, the
 * [AdaptiveShaderEffect.targetFps] of the effect counts as right for the current speed.
 *
 * @param frameListener ExoPlayer has room for one `VideoFrameMetadataListener`, and this class takes it. Pass yours here
 */
@UnstableApi
public class ExoPlayerFeedback(
    private val player: ExoPlayer,
    private val effect: AdaptiveShaderEffect,
    private val frameListener: VideoFrameMetadataListener? = null,
) : AutoCloseable {
    private val handler = Handler(player.applicationLooper)
    private var closed = false

    // Player thread only.
    private var speed = player.playbackParameters.speed
    private var sourceFps = effect.targetFps / speed
    /** Whether the container tells the frame rate, so that no estimate is needed. */
    private var declared = false
    private var droppedBefore = 0

    // Guarded by this, because frames arrive on the playback thread.
    private var dropped = 0L
    private var released = 0L
    private var late = 0L
    private var leadNs = 0L

    private val analytics = object : AnalyticsListener {
        override fun onDroppedVideoFrames(eventTime: AnalyticsListener.EventTime, droppedFrames: Int, elapsedMs: Long) {
            synchronized(this@ExoPlayerFeedback) { dropped += droppedFrames }
            effect.reportDroppedFrames(droppedFrames, elapsedMs)
        }

        override fun onPlaybackParametersChanged(eventTime: AnalyticsListener.EventTime, playbackParameters: PlaybackParameters) {
            speed = playbackParameters.speed
            updateRate()
        }

        override fun onVideoInputFormatChanged(
            eventTime: AnalyticsListener.EventTime,
            format: Format,
            decoderReuseEvaluation: DecoderReuseEvaluation?,
        ) = use(format)
    }

    private val frames = object : VideoFrameMetadataListener {
        private val estimator = FrameRateEstimator()

        override fun onVideoFrameAboutToBeRendered(
            presentationTimeUs: Long, releaseTimeNs: Long, format: Format, mediaFormat: android.media.MediaFormat?,
        ) {
            // A frame that is only drawn again has no time of its own.
            if (releaseTimeNs != C.TIME_UNSET) {
                val lead = releaseTimeNs - System.nanoTime()
                synchronized(this@ExoPlayerFeedback) {
                    released++
                    leadNs += lead
                    if (lead <= 0) late++
                }
                estimator.add(presentationTimeUs)?.let { fps -> handler.post { useEstimate(fps) } }
            }
            frameListener?.onVideoFrameAboutToBeRendered(presentationTimeUs, releaseTimeNs, format, mediaFormat)
        }
    }

    init {
        player.videoFormat?.let(::use)
        player.addAnalyticsListener(analytics)
        player.setVideoFrameMetadataListener(frames)
    }

    /** What has happened so far. Call on the thread of the player. */
    public val stats: PlaybackStats
        get() = synchronized(this) {
            PlaybackStats(dropped, released, late, if (released == 0L) null else leadNs / released / 1000, sourceFps, speed)
        }

    /** Stops listening. The effect keeps its latest [AdaptiveShaderEffect.targetFps]. */
    override fun close() {
        closed = true
        player.removeAnalyticsListener(analytics)
        player.clearVideoFrameMetadataListener(frames)
    }

    private fun use(format: Format) {
        declared = format.frameRate > 0
        if (!declared) return
        sourceFps = format.frameRate.toDouble()
        updateRate()
    }

    /** With lost frames the rate would come out too low, and a shader that is too heavy would seem to fit. */
    private fun useEstimate(fps: Double) {
        if (closed || declared) return
        val now = player.videoDecoderCounters?.run { ensureUpdated(); droppedBufferCount } ?: return
        val complete = now == droppedBefore
        droppedBefore = now
        if (!complete) return
        sourceFps = fps
        updateRate()
    }

    private fun updateRate() {
        effect.targetFps = sourceFps * speed
    }
}
