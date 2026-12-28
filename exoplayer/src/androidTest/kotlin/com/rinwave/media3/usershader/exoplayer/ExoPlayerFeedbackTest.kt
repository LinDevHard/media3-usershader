package com.rinwave.media3.usershader.exoplayer

import android.graphics.PixelFormat
import android.media.ImageReader
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.platform.app.InstrumentationRegistry
import com.rinwave.media3.usershader.AdaptiveShaderEffect
import com.rinwave.media3.usershader.SelectionReason
import com.rinwave.media3.usershader.ShaderCandidate
import com.rinwave.media3.usershader.ShaderSelection
import com.rinwave.media3.usershader.UserShaderParser
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*

/** Plays a real clip into an ImageReader. */
@UnstableApi
class ExoPlayerFeedbackTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val readerThread = HandlerThread("reader").apply { start() }
    private val reader = ImageReader.newInstance(640, 360, PixelFormat.RGBA_8888, 3).apply {
        setOnImageAvailableListener({ it.acquireLatestImage()?.close() }, Handler(readerThread.looper))
    }
    private val selections = Collections.synchronizedList(mutableListOf<ShaderSelection>())
    private val ownFrames = AtomicInteger()
    private lateinit var player: ExoPlayer
    private lateinit var feedback: ExoPlayerFeedback
    @Volatile private var error: PlaybackException? = null

    private val heavy = candidate("heavy", 0.001)
    private val light = candidate("light", 0.002)

    /** Wastes GPU time in proportion to its parameter. Equal sources would share one measured time, hence [weight]. */
    private fun candidate(name: String, weight: Double) = ShaderCandidate(name, UserShaderParser.parse(
        "//!PARAM load\n//!TYPE DYNAMIC int\n1\n//!HOOK MAIN\n//!BIND HOOKED\nvec4 hook() {\nfloat x = HOOKED_pos.x;\n" +
            "for (int i = 0; i < load; i++) x = fract(sin(x * 12.9898 + HOOKED_pos.y) * 437.5);\n" +
            "return HOOKED_tex(HOOKED_pos) + $weight * x;\n}\n",
    ))

    private fun play(targetFps: Double): AdaptiveShaderEffect {
        AdaptiveShaderEffect.clearProfiles(instrumentation.targetContext)
        val effect = AdaptiveShaderEffect(listOf(heavy, light), targetFps) { selections += it }
        effect.diagnostics.profilingEnabled = false
        onMain {
            player = ExoPlayer.Builder(instrumentation.targetContext).build().apply {
                volume = 0f
                repeatMode = Player.REPEAT_MODE_ONE
                addListener(object : Player.Listener {
                    override fun onPlayerError(cause: PlaybackException) { error = cause }
                })
                setVideoEffects(listOf(effect))
                feedback = ExoPlayerFeedback(this, effect) { _, _, _, _ -> ownFrames.incrementAndGet() }
                setVideoSurface(reader.surface)
                setMediaItem(MediaItem.fromUri("asset:///dusk-640x360.mp4"))
                prepare()
                play()
            }
        }
        return effect
    }

    @AfterTest fun stop() {
        onMain {
            feedback.close()
            player.release()
        }
        reader.close()
        readerThread.quitSafely()
    }

    private fun waitFor(seconds: Int, what: String, done: () -> Boolean) {
        val deadline = System.nanoTime() + seconds * 1_000_000_000L
        while (!done() && System.nanoTime() < deadline && error == null) Thread.sleep(20)
        assertNull(error, "$what: ${error?.cause}")
        assertTrue(done(), "$what: $selections, ${stats()}")
    }

    private fun stats(): PlaybackStats {
        lateinit var stats: PlaybackStats
        onMain { stats = feedback.stats }
        instrumentation.sendStatus(0, Bundle().apply { putString("feedback", "$stats") })
        return stats
    }

    /** The GPU is not timed here, so only the lost frames tell that the shader is too heavy. */
    @Test fun lostFramesLeadToALighterShader() {
        play(24.0)
        waitFor(15, "first choice") { selections.firstOrNull()?.candidate === heavy }
        Thread.sleep(2000)
        assertEquals(0, selections.count { it.reason == SelectionReason.FRAMES_DROPPED })
        heavy.parameters["load"] = 20_000f
        waitFor(45, "lost frames") { selections.last().reason == SelectionReason.FRAMES_DROPPED }
        assertSame(light, selections.last().candidate)
        assertTrue(stats().droppedFrames >= 100)
    }

    @Test fun followsTheSpeedAndTheFrameRate() {
        val effect = play(50.0)
        waitFor(15, "frame rate of the clip") { effect.targetFps in 23.0..25.0 }
        val normal = effect.targetFps
        waitFor(5, "frames") { ownFrames.get() > 24 }
        onMain { player.setPlaybackSpeed(2f) }
        waitFor(10, "double speed") { selections.last().reason == SelectionReason.RATE_CHANGED && effect.targetFps == normal * 2 }
        val stats = stats()
        assertEquals(normal, stats.sourceFps)
        assertEquals(2f, stats.playbackSpeed)
        assertTrue(stats.releasedFrames > 24 && stats.averageLeadUs != null, "$stats")
    }

    private fun onMain(action: () -> Unit) = instrumentation.runOnMainSync(action)
}
