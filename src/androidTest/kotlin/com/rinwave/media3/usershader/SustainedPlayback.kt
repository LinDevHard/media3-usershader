package com.rinwave.media3.usershader

import android.app.Activity
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Debug
import android.os.PowerManager
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowManager
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.FrameDropEffect
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Shows the video on the real display, so late frames are dropped as in an app. */
class PlaybackActivity : Activity() {
    val created = CountDownLatch(1)
    lateinit var view: SurfaceView

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        view = SurfaceView(this)
        view.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) = created.countDown()
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit
            override fun surfaceDestroyed(holder: SurfaceHolder) = Unit
        })
        setContentView(view)
    }
}

/**
 * Plays one clip with one shader for a long time and reports a line per slice. Not a pass or fail test
 * of speed: it fails only if playback breaks or the expected passes did not run.
 * tools/sustained-playback/run.sh supplies the arguments and the clips.
 */
@UnstableApi
class SustainedPlayback {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val arguments = InstrumentationRegistry.getArguments()
    private val context = instrumentation.targetContext

    private class Case(val source: String, val passes: Int, val scale: Int = 1)

    private fun case(name: String) = when (name) {
        "passthrough" -> Case("//!HOOK MAIN\n//!BIND HOOKED\nvec4 hook() { return HOOKED_tex(HOOKED_pos); }", 1)
        "blur" -> Case(listOf("1,0", "0,1").joinToString("\n") {
            "//!HOOK MAIN\n//!BIND HOOKED\nvec4 hook() { return 0.5 * HOOKED_tex(HOOKED_pos) + " +
                "0.25 * (HOOKED_texOff(ivec2($it)) + HOOKED_texOff(-ivec2($it))); }"
        }, 2)
        "sharpen" -> Case(asset("adaptive-sharpen.glsl"), 1)
        "cnn" -> Case(asset("Anime4K_Upscale_CNN_x2_S.glsl"), 5, scale = 2)
        "fsrcnnx" -> Case(asset("FSRCNNX_x2_8-0-4-1.glsl"), 14, scale = 2)
        "cunny" -> Case(asset("CuNNy-2x12-DS.glsl"), 4, scale = 2)
        "ravu" -> Case(asset("ravu-r3.hook"), 4, scale = 2)
        "nnedi3" -> Case(asset("nnedi3-nns32-win8x4.hook"), 2, scale = 2)
        "artcnn" -> Case(asset("ArtCNN_C4F16.glsl"), 8, scale = 2)
        else -> error("unknown shader $name")
    }

    private fun asset(name: String) =
        context.assets.open("usershader/$name").bufferedReader().use { it.readText() }

    @Test fun play() {
        val seconds = arguments.getString("sustained")?.toInt()
        assumeTrue("pass -e sustained <seconds>", seconds != null)
        val name = checkNotNull(arguments.getString("shader"))
        val clip = File(checkNotNull(arguments.getString("clip")))
        val height = Regex("(\\d+)p").find(clip.name)!!.groupValues[1].toInt()
        val case = case(name)
        val output = Size(height * 16 / 9 * case.scale, height * case.scale)
        val stats = mutableListOf<ShaderGraphRuntimeStats>()
        val effect = UserShaderGlEffect(UserShaderParser.parse(case.source), targetSize = output) {
            synchronized(stats) { stats += it }
        }
        effect.outputBufferCount = arguments.getString("buffers")?.toInt() ?: 1
        effect.diagnostics.profilingEnabled = arguments.getString("gpuTime") != "false"

        effect.diagnostics.pipelineProfilingEnabled = arguments.getString("pipeline") == "true"
        effect.diagnostics.tracingEnabled = arguments.getString("trace") == "true"
        effect.diagnostics.directRenderingEnabled = arguments.getString("direct") != "false"
        effect.diagnostics.passMergingEnabled = arguments.getString("merging") == "true"
        effect.diagnostics.hostProfilingEnabled = arguments.getString("host") == "true"

        effect.mixedPrecisionCompute = arguments.getString("mixed") == "true"
        if (arguments.getString("adaptive") == "true") effect.framePacing = FramePacing.Adaptive(24.0)
        val timeline = if (arguments.getString("timeline") == "true") PlaybackTimeline() else null
        val stride = arguments.getString("stride")?.toInt() ?: 1
        require(stride in 1..3 && (stride == 1 || effect.framePacing == FramePacing.Original))
        val effects = buildList {
            if (stride > 1) add(FrameDropEffect.createSimpleFrameDropEffect(24f, 24f / stride))
            add(timeline?.observe(effect) ?: effect)
        }
        val activity = instrumentation.startActivitySync(
            Intent(context, PlaybackActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as PlaybackActivity
        lateinit var player: ExoPlayer
        try {
            assertTrue(activity.created.await(10, TimeUnit.SECONDS), "no surface; is the device locked?")
            val releases = mutableListOf<Long>()
            val gpu = mutableListOf<Long>()
            var error: PlaybackException? = null
            onMain {
                activity.view.holder.setFixedSize(output.width, output.height)
                player = ExoPlayer.Builder(context).build().apply {
                    volume = 0f
                    repeatMode = Player.REPEAT_MODE_ALL
                    addListener(object : Player.Listener {
                        override fun onPlayerError(cause: PlaybackException) { error = cause }
                    })
                    setVideoFrameMetadataListener { pts, releaseTimeNs, _, _ ->
                        timeline?.mark("display", pts)
                        synchronized(releases) {
                            releases += releaseTimeNs
                            effect.diagnostics.gpuTimeNs?.let { gpu += it }
                        }
                    }
                    setVideoEffects(effects)
                    setVideoSurfaceView(activity.view)
                    setMediaItem(MediaItem.fromUri(clip.toURI().toString()))
                    prepare()
                    play()
                }
            }
            // Shader compilation and the first frames are not sustained playback.
            Thread.sleep(WARM_UP_MS)
            assertNull(error, "$error")
            val shown = synchronized(stats) { stats.last() }
            assertNull(shown.degradedReason)
            // The runtime adds its own passes, such as <extract-luma>.
            assertEquals(case.passes, shown.passes.flatMap { it.description.split(" + ") }.count { !it.startsWith("<") }, "${shown.passes}")
            assertEquals(output.width to output.height, shown.outputWidth to shown.outputHeight)
            log("case=$name input=${height * 16 / 9}x$height output=${output.width}x${output.height} " +
                "buffers=${effect.outputBufferCount} passes=${shown.passes.size} direct=${effect.diagnostics.directRenderingActive} graphMiB=${effect.diagnostics.plannedMemory!!.totalBytes shr 20} " +
                "timing=${effect.diagnostics.gpuTimingMethod} hz=${activity.view.display.refreshRate} " +
                "device=${Build.MODEL} android=${Build.VERSION.RELEASE}")

            var frameRate = 0f
            onMain { frameRate = player.videoFormat!!.frameRate }
            assertTrue(frameRate > 0, "the clip has no frame rate")
            effect.diagnostics.traffic?.let {
                log("intermediateBytes=${it.bytesPerFrame} targetGiBps=${it.gibPerSecond(frameRate.toDouble())}")
            }
            timeline?.mark("start", -1)
            log("stride=$stride pacing=${effect.framePacing} mixed=${effect.mixedPrecisionCompute}")
            var dropped = dropped(player)
            var samples = effect.diagnostics.timingSamples
            synchronized(releases) { releases.clear(); gpu.clear() }
            val slices = SLICES.coerceAtMost(seconds!! / 5).coerceAtLeast(1)
            repeat(slices) { slice ->
                val start = System.nanoTime()
                Thread.sleep(seconds * 1000L / slices)
                val (times, gpuTimes) = synchronized(releases) {
                    (releases.toList() to gpu.toList()).also { releases.clear(); gpu.clear() }
                }
                val elapsed = (System.nanoTime() - start) / 1e9
                val total = dropped(player)
                val timed = effect.diagnostics.timingSamples
                assertNull(error, "slice $slice: $error")
                log("slice=$slice fps=${"%.2f".format(times.size / elapsed)} dropped=${total - dropped} " +
                    "lost=${(elapsed * frameRate - times.size).roundToInt().coerceAtLeast(0)} " +
                    "frameMs=${percentiles(times.zipWithNext { a, b -> b - a })} gpuMs=${percentiles(gpuTimes)} " +
                    "samples=${timed.completed - samples.completed}/${timed.delayed - samples.delayed}/" +
                    "${timed.dropped - samples.dropped}/${timed.disjoint - samples.disjoint} ${device()}")
                log("slice=$slice frameStride=${effect.diagnostics.frameStride} pacingSkips=${effect.diagnostics.skippedByPacing}")
                val pipeline = effect.diagnostics.framePipeline
                pipeline?.run {
                    fun FrameDurations?.ms() = if (this == null) "-" else
                        "%.2f/%.2f".format(java.util.Locale.ROOT, p50Ns / 1e6, p95Ns / 1e6)
                    log("slice=$slice pipelineMs frames=$frames inFlight=$outputsInFlight peak=$peakOutputsInFlight " +
                        "input=${inputInterval.ms()} setup=${queueToDraw.ms()} draw=${drawWall.ms()} " +
                        "present=${presentWall.ms()} hold=${outputHold.ms()} gap=${inputGap.ms()} " +
                        "graphGpu=${graphGpu.ms()} presentGpu=${presentGpu.ms()} " +
                        "gpuQueue=${gpuQueueLatency.ms()} gpuIdleEst=${gpuIdleEstimate.ms()}")
                }
                pipeline?.analyze(frameRate.toDouble())?.let {
                    log("slice=$slice measured=${it.measured} p95Alerts=${it.overBudget}")
                }
                pipeline?.gpuChangePercent?.let {
                    log("slice=$slice gpuChangePct=" + "%.2f".format(java.util.Locale.ROOT, it))
                }
                effect.diagnostics.hostTimings.forEachIndexed { index, host ->
                    fun FrameDurations?.us() = if (this == null) "-" else
                        "%.1f/%.1f".format(java.util.Locale.ROOT, p50Ns / 1e3, p95Ns / 1e3)
                    log("slice=$slice hostUs pass=$index cpu=${host.threadCpu.us()} wall=${host.wall.us()} " +
                        "dispatch=${host.dispatch.us()} barrier=${host.barrier.us()} flush=${host.flush.us()}")
                }
                dropped = total
                samples = timed
            }
            timeline?.mark("stop", -1)
            timeline?.snapshot()?.chunked(20)?.forEach { log("events=" + it.joinToString(";")) }
            assertEquals(1, synchronized(stats) { stats.size }, "the graph was rebuilt")
        } finally {
            onMain { player.release() }
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    private fun dropped(player: ExoPlayer): Int {
        var count = 0
        onMain { count = player.videoDecoderCounters!!.run { ensureUpdated(); droppedBufferCount } }
        return count
    }

    /** p50/p95 in milliseconds. */
    private fun percentiles(ns: List<Long>): String {
        if (ns.isEmpty()) return "none"
        val sorted = ns.sorted()
        return listOf(50, 95).joinToString("/") { "%.2f".format(sorted[(sorted.size * it - 1) / 100] / 1e6) }
    }

    private fun device(): String {
        val battery = checkNotNull(context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)))
        val power = context.getSystemService(PowerManager::class.java)
        val thermal = if (Build.VERSION.SDK_INT >= 29) power.currentThermalStatus else -1
        val memory = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }
        return "batteryC=${battery.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10.0} " +
            "level=${battery.getIntExtra(BatteryManager.EXTRA_LEVEL, 0)} " +
            "charging=${battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0} thermal=$thermal " +
            "pssMiB=${memory.getMemoryStat("summary.total-pss").toInt() / 1024} " +
            "graphicsMiB=${memory.getMemoryStat("summary.graphics").toInt() / 1024}"
    }

    /** Goes to the output of `am instrument -r`. Logcat could drop lines during a long run. */
    private fun log(line: String) = instrumentation.sendStatus(0, Bundle().apply { putString("sustained", line) })

    private fun onMain(action: () -> Unit) = instrumentation.runOnMainSync(action)

    private companion object {
        const val WARM_UP_MS = 10_000L
        const val SLICES = 10
    }
}
