package com.rinwave.media3.usershader

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import android.view.SurfaceHolder
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.platform.app.InstrumentationRegistry
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/** Plays real video through the effect. Each shader paints one colour, so a frame shows which graph drew it. */
@UnstableApi
class PlayerLifecycleTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val readerThread = HandlerThread("reader").apply { start() }
    private lateinit var player: ExoPlayer
    @Volatile private var error: PlaybackException? = null
    private val sizes = Collections.synchronizedSet(mutableSetOf<String>())
    private val degraded = Collections.synchronizedList(mutableListOf<String>())
    /** GL objects alive in the player's context each time an effect is built. */
    private val objects = Collections.synchronizedList(mutableListOf<GlObjects>())

    @Before fun start() {
        error = null
        onMain {
            player = ExoPlayer.Builder(instrumentation.targetContext).build().apply {
                repeatMode = Player.REPEAT_MODE_ALL
                volume = 0f
                addListener(object : Player.Listener {
                    override fun onPlayerError(cause: PlaybackException) { error = cause }
                })
                setMediaItems(listOf("dusk-640x360", "dusk-320x240").map { MediaItem.fromUri("asset:///$it.mp4") })
            }
        }
    }

    @After fun stop() {
        onMain { player.release() }
        readerThread.quitSafely()
    }

    @Test fun seeksWhilePlayingAndPaused() = Screen().use { screen ->
        play(screen, Color.GREEN)
        for (paused in listOf(false, true)) {
            onMain { player.playWhenReady = !paused }
            for (position in listOf(1500L, 100L, 900L, 0L, 1200L, 400L)) {
                Thread.sleep(150)
                screen.expect(Color.GREEN, "seek to $position, paused=$paused") { player.seekTo(0, position) }
            }
        }
    }

    @Test fun replacesTheSurface() = Screen().use { first ->
        play(first, Color.GREEN)
        repeat(5) { round ->
            Screen().use { next ->
                // Views do the same. Without it Media3 1.11.2 to 1.12.0-rc02 ignores a new surface of equal size.
                next.expect(Color.GREEN, "surface $round") {
                    player.clearVideoSurface()
                    player.setVideoSurfaceHolder(next)
                }
            }
        }
    }

    @Test fun survivesBackgrounding() = Screen().use { screen ->
        play(screen, Color.GREEN)
        repeat(5) { round ->
            onMain { screen.destroySurface() }
            Thread.sleep(200)
            screen.expect(Color.GREEN, "return $round") { screen.createSurface() }
        }
    }

    @Test fun changesResolution() = Screen().use { screen ->
        play(screen, Color.GREEN)
        repeat(4) { round ->
            screen.expect(Color.GREEN, "clip $round") { player.seekToNextMediaItem() }
            Thread.sleep(200)
        }
        assertEquals(setOf("640x360", "320x240"), sizes.toSet())
    }

    @Test fun swapsGraphsWithoutLeaks() = Screen().use { screen ->
        play(screen, Color.GREEN)
        repeat(24) { round ->
            val color = if (round % 2 == 0) Color.BLUE else Color.GREEN
            // Media3 1.11.2 to 1.12.0-rc02 freezes, with its own effects too, when effects change once the
            // decoder has reached the end of a clip.
            if (round % 2 == 0) screen.expect(Color.GREEN, "rewind $round") { player.seekTo(0, 0) }
            screen.expect(color, "swap $round") { player.setVideoEffects(listOf(effect(color))) }
        }
        // The first swaps fill Media3's own pools.
        val counts = objects.drop(4)
        assertTrue(counts.size >= 16, "only ${objects.size} effects were built")
        assertEquals(counts.first(), counts.last(), "GL objects grow: $counts")
    }

    @Test fun adaptiveEffectSkipsWhatDoesNotFitAndRemembersIt() {
        AdaptiveShaderEffect.clearProfiles(instrumentation.targetContext)
        val broken = ShaderCandidate("broken", UserShaderParser.parse("//!HOOK MAIN\n//!BIND HOOKED\nvec4 hook() { return nonsense; }"))
        val candidates = listOf(broken, loaded("heavy", Color.RED, 20_000f), loaded("fits", Color.GREEN), loaded("spare", Color.BLUE))
        val times = List(2) { start ->
            val effect = AdaptiveShaderEffect(candidates, targetFps = 100)
            Screen().use {
                play(it, Color.GREEN, seconds = 15, effect)
                // The first green frame of the second start may still come from the first effect.
                val deadline = System.nanoTime() + 15_000_000_000
                while (effect.selection == null && error == null && System.nanoTime() < deadline) Thread.sleep(5)
            }
            val selection = effect.selection!!
            assertEquals(
                listOf(CandidateStatus.UNSUPPORTED, CandidateStatus.TOO_SLOW, CandidateStatus.SELECTED, CandidateStatus.NOT_NEEDED),
                selection.candidates.map { it.status }, "start $start: $selection",
            )
            selection.candidates.map { it.gpuTimeNs }
        }
        // Two measurements never agree to the nanosecond.
        assertEquals(times[0], times[1])
    }

    @Test fun adaptiveEffectFollowsTheResolution() = Screen().use { screen ->
        AdaptiveShaderEffect.clearProfiles(instrumentation.targetContext)
        val selections = Collections.synchronizedList(mutableListOf<ShaderSelection>())
        val effect = AdaptiveShaderEffect(listOf(loaded("fits", Color.GREEN)), targetFps = 100) { selections += it }
        play(screen, Color.GREEN, seconds = 15, effect)
        repeat(3) { round ->
            screen.expect(Color.GREEN, "clip $round") { player.seekToNextMediaItem() }
            Thread.sleep(300)
        }
        assertEquals(setOf(640, 320), selections.map { it.inputWidth }.toSet())
        assertTrue(selections.drop(1).all { it.reason == SelectionReason.SIZE_CHANGED }, "$selections")
    }

    @Test fun adaptiveEffectMovesOnUnderLastingLoad() = lighterShaderTakesOver(outputs = 1)

    @Test fun adaptiveEffectMovesOnWithSeveralOutputs() = lighterShaderTakesOver(outputs = 3)

    private fun lighterShaderTakesOver(outputs: Int) = Screen().use { screen ->
        AdaptiveShaderEffect.clearProfiles(instrumentation.targetContext)
        val first = loaded("first", Color.GREEN)
        val effect = AdaptiveShaderEffect(listOf(first, loaded("second", Color.BLUE)), targetFps = 100)
        effect.outputBufferCount = outputs
        onMain { player.repeatMode = Player.REPEAT_MODE_ONE }
        play(screen, Color.GREEN, seconds = 15, effect)
        assumeTrue("this device cannot time a graph", effect.diagnostics.gpuTimingMethod != null)
        Thread.sleep(3000)
        assertEquals(first, effect.selection!!.candidate)
        // Stands for a GPU that has become slower.
        first.parameters["load"] = 20_000f
        screen.expect(Color.BLUE, "overload", seconds = 40) {}
        val selection = effect.selection!!
        assertEquals(SelectionReason.SUSTAINED_LOAD, selection.reason)
        assertEquals(listOf(CandidateStatus.OVERLOADED, CandidateStatus.SELECTED), selection.candidates.map { it.status })
        screen.expect(Color.BLUE, "seek afterwards") { player.seekTo(0, 500) }
    }

    @Test fun adaptiveEffectReturnsWhenTheLoadIsGone() = Screen().use { screen ->
        AdaptiveShaderEffect.clearProfiles(instrumentation.targetContext)
        val first = loaded("first", Color.GREEN)
        val effect = AdaptiveShaderEffect(listOf(first, loaded("second", Color.BLUE)), targetFps = 100)
        effect.qualityRecoveryEnabled = true
        effect.recoveryWaitNs = 3_000_000_000
        onMain { player.repeatMode = Player.REPEAT_MODE_ONE }
        play(screen, Color.GREEN, seconds = 15, effect)
        assumeTrue("this device cannot time a graph", effect.diagnostics.gpuTimingMethod != null)
        first.parameters["load"] = 20_000f
        screen.expect(Color.BLUE, "overload", seconds = 40) {}
        first.parameters["load"] = 1f
        screen.expect(Color.GREEN, "recovery", seconds = 30) {}
        val selection = effect.selection!!
        assertEquals(SelectionReason.RECOVERED, selection.reason)
        assertEquals(listOf(CandidateStatus.SELECTED, CandidateStatus.NOT_NEEDED), selection.candidates.map { it.status })
    }

    @Test fun playbackAddsToTheProfile() {
        val context = instrumentation.targetContext
        AdaptiveShaderEffect.clearProfiles(context)
        val effect = AdaptiveShaderEffect(listOf(loaded("first", Color.GREEN), loaded("second", Color.BLUE)), targetFps = 100)
        effect.warmUpNs = 1_000_000_000
        val before = System.currentTimeMillis()
        onMain { player.repeatMode = Player.REPEAT_MODE_ONE }
        Screen().use { screen ->
            play(screen, Color.GREEN, seconds = 15, effect)
            assumeTrue("this device cannot time a graph", effect.diagnostics.gpuTimingMethod != null)
            Thread.sleep(4000)
            assertEquals(0, effect.profiles(context, 640, 360).first().measuredFrames, "saved too early")
            onMain { player.release() }
        }
        val deadline = System.nanoTime() + 5_000_000_000
        while (effect.profiles(context, 640, 360).first().successfulSessions == 0 && System.nanoTime() < deadline) Thread.sleep(20)
        val (first, second) = effect.profiles(context, 640, 360)
        assertEquals(1, first.successfulSessions, "$first")
        assertTrue(first.measuredFrames > 10, "$first")
        assertTrue(first.coldGpuTimeNs!! > 0 && first.sustainedP50Ns!! in 1..first.sustainedP95Ns!!, "$first")
        assertTrue(first.lastMeasuredMs!! in before..System.currentTimeMillis(), "$first")
        assertEquals(android.os.Build.VERSION.SDK_INT >= 29, first.thermalStatus != null)
        assertEquals(0, second.measuredFrames)
        assertNull(second.sustainedP50Ns)
        AdaptiveShaderEffect.clearProfiles(context)
        assertEquals(0, effect.profiles(context, 640, 360).first().measuredFrames)
    }

    /** Opt-in: pass -e profileSeconds 90 to compare the cold time of real upscalers with playback to 1440p. */
    @Test fun comparesColdTimesWithPlayback() {
        val seconds = InstrumentationRegistry.getArguments().getString("profileSeconds")?.toLong()
        assumeTrue("pass -e profileSeconds", seconds != null)
        val context = instrumentation.targetContext
        for (name in listOf("CuNNy-2x12-DS.glsl", "ravu-lite-r3.hook")) {
            AdaptiveShaderEffect.clearProfiles(context)
            val text = instrumentation.context.assets.open("usershader/$name").bufferedReader().use { it.readText() }
            val effect = AdaptiveShaderEffect(
                listOf(ShaderCandidate(name, UserShaderParser.parse(text))), targetFps = 15, targetSize = androidx.media3.common.util.Size(1280, 720),
            )
            onMain { player.release() }
            start()
            Screen().use { screen ->
                onMain {
                    player.repeatMode = Player.REPEAT_MODE_ONE
                    player.setVideoEffects(listOf(effect))
                    player.setVideoSurfaceHolder(screen)
                    player.prepare()
                    player.play()
                }
                Thread.sleep(seconds!! * 1000)
                assertNull(error)
                onMain { player.release() }
            }
            Thread.sleep(1000)
            instrumentation.sendStatus(0, android.os.Bundle().apply { putString("profile", effect.profiles(context, 640, 360).single().toString()) })
        }
    }

    /** Paints [color] and wastes GPU time in proportion to [load]. */
    private fun loaded(name: String, color: Int, load: Float = 1f): ShaderCandidate {
        val rgb = "${Color.red(color) / 255}.0, ${Color.green(color) / 255}.0, ${Color.blue(color) / 255}.0"
        val shader = "//!PARAM load\n//!TYPE DYNAMIC int\n1\n//!HOOK MAIN\n//!BIND HOOKED\nvec4 hook() {\n" +
            "float x = HOOKED_pos.x;\nfor (int i = 0; i < load; i++) x = fract(sin(x * 12.9898 + HOOKED_pos.y) * 437.5);\n" +
            "return vec4($rgb, 1.0) + 0.001 * x;\n}\n"
        return ShaderCandidate(name, UserShaderParser.parse(shader), mapOf("load" to load))
    }

    /** Opt-in, see [ContextLossTest]. The process must survive, and a lighter shader must play afterwards. */
    @Test fun recoversFromGpuReset() = Screen().use { screen ->
        assumeTrue("pass -e gpuReset true", InstrumentationRegistry.getArguments().getString("gpuReset") == "true")
        play(screen, Color.GREEN)
        onMain { player.setVideoEffects(listOf(UserShaderGlEffect(UserShaderParser.parse(HEAVY)))) }
        val deadline = System.nanoTime() + 20_000_000_000
        while (error == null && System.nanoTime() < deadline) Thread.sleep(20)
        val causes = generateSequence<Throwable>(error) { it.cause }.toList()
        // The old player keeps its dead context.
        onMain { player.release() }
        start()
        // A GPU that did not reset may still be busy, and must not delay the next test.
        Screen().use { next -> play(next, Color.BLUE, seconds = 60) }
        assumeTrue("this GPU finished the pass", causes.isNotEmpty())
        assertTrue(causes.any { it is GpuContextLostException }, "$causes")
    }

    private fun play(screen: Screen, color: Int, seconds: Int = 5, effect: GlEffect = effect(color)) = screen.expect(color, "first frame", seconds) {
        player.setVideoEffects(listOf(effect))
        player.setVideoSurfaceHolder(screen)
        player.prepare()
        player.play()
    }

    private fun effect(color: Int): GlEffect {
        val rgb = "${Color.red(color) / 255}.0, ${Color.green(color) / 255}.0, ${Color.blue(color) / 255}.0"
        val shader = UserShaderParser.parse(
            "//!HOOK MAIN\n//!BIND HOOKED\n//!SAVE A\nvec4 hook() { return HOOKED_tex(HOOKED_pos); }\n" +
                "//!HOOK MAIN\n//!BIND A\nvec4 hook() { return vec4($rgb, 1.0) + 0.001 * A_tex(A_pos); }\n",
        )
        val inner = UserShaderGlEffect(shader) { stats ->
            sizes += "${stats.outputWidth}x${stats.outputHeight}"
            stats.degradedReason?.let { degraded += it }
        }
        return object : GlEffect {
            override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram {
                objects += GlObjects.count()
                return inner.toGlShaderProgram(context, useHdr)
            }
        }
    }

    private fun onMain(action: () -> Unit) = instrumentation.runOnMainSync(action)

    /** A SurfaceHolder over an ImageReader: the player treats it as a view's surface. */
    private inner class Screen : SurfaceHolder, AutoCloseable {
        private val callbacks = mutableListOf<SurfaceHolder.Callback>()
        private var reader = newReader()
        private var valid = true
        private val frames = AtomicInteger()
        @Volatile private var color = 0

        private fun newReader() = ImageReader.newInstance(WIDTH, HEIGHT, PixelFormat.RGBA_8888, 3).apply {
            setOnImageAvailableListener({ source ->
                source.acquireLatestImage()?.use { image ->
                    val plane = image.planes[0]
                    val at = HEIGHT / 2 * plane.rowStride + WIDTH / 2 * plane.pixelStride
                    val (r, g, b) = List(3) { plane.buffer.get(at + it).toInt() and 255 }
                    color = Color.rgb(r, g, b)
                    frames.incrementAndGet()
                }
            }, Handler(readerThread.looper))
        }

        /** Runs [action] on the main thread and waits for a new frame of [expected] colour. */
        fun expect(expected: Int, step: String, seconds: Int = 5, action: () -> Unit) {
            var from = 0
            onMain {
                from = frames.get()
                action()
            }
            val deadline = System.nanoTime() + seconds * 1_000_000_000L
            while (System.nanoTime() < deadline && error == null && !(frames.get() > from && close(color, expected))) {
                Thread.sleep(5)
            }
            assumeTrue("$step: Media3 lost a race, androidx/media issue 2956", !isMedia3SeekRace(error))
            assertNull(error, "$step: ${error?.errorCodeName} ${error?.cause}")
            assertTrue(degraded.isEmpty(), "$step: $degraded")
            assertTrue(frames.get() > from, "$step: no frame in $seconds s")
            assertTrue(close(color, expected), "$step: ${Integer.toHexString(color)}")
        }

        /** Rarely, a seek empties Media3's frame queue while its GL thread is reading from it. */
        private fun isMedia3SeekRace(error: Throwable?): Boolean {
            val root = generateSequence(error) { it.cause }.lastOrNull()
            return root is NoSuchElementException &&
                root.stackTrace.any { it.className == "androidx.media3.effect.ExternalTextureManager" }
        }

        private fun close(a: Int, b: Int) = abs(Color.red(a) - Color.red(b)) < 24 &&
            abs(Color.green(a) - Color.green(b)) < 24 && abs(Color.blue(a) - Color.blue(b)) < 24

        fun destroySurface() {
            callbacks.toList().forEach { it.surfaceDestroyed(this) }
            valid = false
            reader.close()
        }

        fun createSurface() {
            reader = newReader()
            valid = true
            callbacks.toList().forEach {
                it.surfaceCreated(this)
                it.surfaceChanged(this, PixelFormat.RGBA_8888, WIDTH, HEIGHT)
            }
        }

        override fun close() {
            onMain {
                player.clearVideoSurfaceHolder(this)
                if (valid) reader.close()
            }
        }

        override fun addCallback(callback: SurfaceHolder.Callback) { callbacks += callback }
        override fun removeCallback(callback: SurfaceHolder.Callback) { callbacks -= callback }
        override fun getSurface(): Surface? = if (valid) reader.surface else null
        override fun getSurfaceFrame() = Rect(0, 0, WIDTH, HEIGHT)
        override fun isCreating() = false
        @Deprecated("unused") override fun setType(type: Int) = Unit
        override fun setFixedSize(width: Int, height: Int) = Unit
        override fun setSizeFromLayout() = Unit
        override fun setFormat(format: Int) = Unit
        override fun setKeepScreenOn(on: Boolean) = Unit
        override fun lockCanvas(): Canvas? = null
        override fun lockCanvas(dirty: Rect?): Canvas? = null
        override fun unlockCanvasAndPost(canvas: Canvas?) = Unit
    }

    private companion object {
        const val WIDTH = 640
        const val HEIGHT = 360
        const val HEAVY = "//!HOOK MAIN\n//!BIND HOOKED\n//!COMPUTE 8 8\nvoid hook() {\n" +
            "float x = HOOKED_pos.x;\n" +
            "for (int i = 0; i < 2000000; i++) x = fract(sin(x * 12.9898 + HOOKED_pos.y) * 437.5);\n" +
            "imageStore(out_image, ivec2(gl_GlobalInvocationID.xy), vec4(x, 0.0, 0.0, 1.0));\n}\n"
    }
}
