package com.rinwave.media3.usershader

import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.util.Log
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import com.rinwave.media3.usershader.internal.adaptive.LoadMonitor
import com.rinwave.media3.usershader.internal.adaptive.Measurement
import com.rinwave.media3.usershader.internal.adaptive.PlaybackDelta
import com.rinwave.media3.usershader.internal.adaptive.PlaybackProfileStore
import com.rinwave.media3.usershader.internal.adaptive.PlaybackRecorder
import com.rinwave.media3.usershader.internal.adaptive.QualityRecovery
import com.rinwave.media3.usershader.internal.adaptive.ShaderProfileStore
import com.rinwave.media3.usershader.internal.adaptive.ShaderVariant
import com.rinwave.media3.usershader.internal.adaptive.measureShader
import com.rinwave.media3.usershader.internal.adaptive.measuredDriver
import com.rinwave.media3.usershader.internal.adaptive.selectCandidate
import com.rinwave.media3.usershader.internal.graph.GraphPlan
import com.rinwave.media3.usershader.internal.graph.RuntimeCapabilities
import com.rinwave.media3.usershader.internal.graph.ShaderGraphPlanner
import com.rinwave.media3.usershader.internal.graph.TextureLimits
import com.rinwave.media3.usershader.internal.graph.canRenderDirectly
import com.rinwave.media3.usershader.internal.graph.forecast
import com.rinwave.media3.usershader.internal.graph.prepareGraph
import com.rinwave.media3.usershader.internal.graph.targetMemory
import com.rinwave.media3.usershader.internal.runtime.SwitchingShaderProgram
import com.rinwave.media3.usershader.internal.runtime.UserShaderProgram
import com.rinwave.media3.usershader.internal.runtime.resolveTargetSize
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.abs

/**
 * Chooses the shader for this device by itself: the first of [candidates] that its GPU can run
 * in time and within the memory limit. **List them from the best picture to the lightest.** The
 * library cannot judge quality and trusts the order. A candidate with several
 * [ShaderCandidate.allowedPrecisions] is tried in each of them before the next one.
 *
 * The first start on a device measures the candidates, one after another until one fits. That
 * delays the first frame, by at most about three seconds and one more shader. Call [prepare]
 * earlier to avoid it. The results are kept for each GPU, driver, video size, target size, shader
 * and precision. When no candidate fits, the original frames are shown.
 *
 * During playback the effect moves on to a lighter candidate when the GPU stays too slow for ten
 * seconds, or when Android reports severe heat for thirty. It returns to a heavier one only when the
 * player is prepared again, when [targetFps] falls, or with [qualityRecoveryEnabled]. Without GPU timing, see
 * [ShaderDiagnostics.gpuTimingMethod], only the heat counts, and the frames that the player lost.
 *
 * The effect cannot see what happens to a frame after the shader. The optional artifact
 * `media3-usershader-exoplayer` tells it about lost frames, the playback speed and the frame rate. For another
 * player, call [reportDroppedFrames] and set [targetFps] yourself.
 *
 * @param targetFps the first value of [AdaptiveShaderEffect.targetFps]
 * @param config applies to all candidates. GPU timing is always on, whatever [ShaderConfig.profilingEnabled]
 *   says. A scaler, frame pacing or compute precision is rejected: the first two are not supported
 *   here, and the precision belongs to each [ShaderCandidate]
 * @param onSelected runs on the GL thread after every choice
 */
@UnstableApi
public class AdaptiveShaderEffect(
    candidates: List<ShaderCandidate>,
    targetFps: Double,
    config: ShaderConfig,
    private val quality: ShaderQuality = ShaderQuality.BALANCED,
    private val onSelected: (ShaderSelection) -> Unit = {},
) : GlEffect {
    /**
     * With the default [ShaderConfig], except for the target size and a memory limit.
     *
     * @param maxMemoryMb limit for each graph in MiB, counted as in [ShaderDiagnostics.maxGraphBytes]
     * @param targetSize as in [UserShaderGlEffect]
     */
    public constructor(
        candidates: List<ShaderCandidate>,
        targetFps: Double,
        quality: ShaderQuality = ShaderQuality.BALANCED,
        maxMemoryMb: Int? = null,
        targetSize: Size? = null,
        onSelected: (ShaderSelection) -> Unit = {},
    ) : this(candidates, targetFps, adaptiveConfig(maxMemoryMb, targetSize), quality, onSelected)

    /** For a whole number of frames per second. */
    public constructor(
        candidates: List<ShaderCandidate>,
        targetFps: Int,
        quality: ShaderQuality = ShaderQuality.BALANCED,
        maxMemoryMb: Int? = null,
        targetSize: Size? = null,
        onSelected: (ShaderSelection) -> Unit = {},
    ) : this(candidates, targetFps.toDouble(), quality, maxMemoryMb, targetSize, onSelected)

    private val targetSize: Size? = config.targetSize
    private val candidates = candidates.toList()
    /** On first use, because telling the precisions apart takes a look at the source. */
    private val variants by lazy { this.candidates.flatMap { it.variants } }
    private val losses = ConcurrentLinkedQueue<FrameLoss>()

    /**
     * Frames to draw per second: the frame rate of the video times the playback speed, such as 23.976. May change during
     * playback, from any thread. Once a new value has lasted a second, the choice is made again from the saved
     * times. Nothing is measured then, so call [prepare] before playback.
     */
    @Volatile public var targetFps: Double = checkedRate(targetFps)
        set(value) { field = checkedRate(value) }

    private val frameNs: Long get() = (1e9 / targetFps).toLong()

    private fun limitNs(frameNs: Long) = (frameNs * quality.frameShare).toLong()

    /** As in [UserShaderGlEffect.outputBufferCount]. */
    @Volatile public var outputBufferCount: Int = config.outputBufferCount
        set(value) {
            require(value in 1..3) { "outputBufferCount must be 1, 2 or 3" }
            field = value
        }

    /**
     * Recommended here. Measuring fills it, so the chosen shader starts without a second
     * compilation, and so does a lighter one during playback if [prepare] has measured it.
     */
    @Volatile public var programCache: ShaderProgramCache? = config.programCache

    /**
     * Experimental and off by default. Tries the previous shader again after the lighter one has run for 90
     * seconds with 35 % of the frame time to spare and without severe heat. If the GPU cannot keep up again,
     * the next wait is twice as long. After three failed returns the lighter shader stays until the player
     * is prepared again.
     *
     * The return builds the heavier shader between two frames, so set a [programCache] to keep that short.
     */
    @Volatile public var qualityRecoveryEnabled: Boolean = false

    /** Shorter in tests. */
    internal var recoveryWaitNs = QualityRecovery.WAIT_NS
    internal var warmUpNs = PlaybackRecorder.WARM_UP_NS

    /**
     * Describes the running shader. Its options apply to all candidates, also while they are
     * measured. Turning [ShaderDiagnostics.profilingEnabled] off saves the timing fences, but then
     * only heat leads to a lighter shader.
     */
    public val diagnostics: ShaderDiagnostics = shaderDiagnostics(config).apply { profilingEnabled = true }

    /** The latest choice of a player, or null before the first frame. */
    @Volatile public var selection: ShaderSelection? = null
        private set

    init {
        require(config.scaler == null) { "AdaptiveShaderEffect does not support a scaler" }
        require(config.framePacing == FramePacing.Original) { "AdaptiveShaderEffect does not support frame pacing" }
        require(config.computePrecision == ComputePrecision.HIGH) {
            "set the compute precision in each ShaderCandidate"
        }
    }

    /**
     * Tells that the player lost [count] frames in the latest [elapsedMs] of playback, as in `onDroppedVideoFrames` of
     * ExoPlayer's `AnalyticsListener`. When at least a tenth of the frames is lost for ten seconds, over two or more
     * reports in a row, a lighter candidate takes over. This does not happen while the GPU is measured to be idle for more
     * than half of the time, because then a lighter shader would not help.
     *
     * Do not report frames that were left out on purpose. May be called from any thread.
     */
    public fun reportDroppedFrames(count: Int, elapsedMs: Long) {
        require(count >= 0 && elapsedMs >= 0) { "count and elapsedMs must not be negative" }
        val now = System.nanoTime()
        losses += FrameLoss(count, now - elapsedMs * 1_000_000, now)
    }

    /**
     * Measures every candidate for SDR video of this size, unless its result is known, and tells
     * which one a player would start with. Blocks for up to some seconds per candidate, so call
     * it on a worker thread, preferably while nothing is playing.
     */
    public fun prepare(context: Context, inputWidth: Int, inputHeight: Int): ShaderSelection {
        val size = Size(inputWidth, inputHeight)
        val profiles = Profiles(context, useHdr = false)
        val results = variants.associateWith { profiles.known(it, size) ?: profiles.measure(it, size) }
        return selection(SelectionReason.START, size, selectCandidate(variants, limitNs(frameNs), diagnostics.maxGraphBytes, known = results::get))
    }

    /**
     * What is known about every candidate at this size: the measurement before the start, and what
     * playback has added after its first 30 seconds. Measures nothing. Playback saves about once a minute
     * and shortly after the player is released. Reads a file, so call it on a worker thread.
     *
     * Only playback with the current target size and [diagnostics] options counts, and [clearProfiles]
     * forgets it. Nothing leaves the device.
     */
    public fun profiles(context: Context, inputWidth: Int, inputHeight: Int, useHdr: Boolean = false): List<ShaderProfile> {
        val size = Size(inputWidth, inputHeight)
        val profiles = Profiles(context, useHdr)
        return variants.map {
            val cold = profiles.known(it, size) as? Measurement.Timed
            ShaderProfile(it.candidate, it.precision, cold?.gpuTimeNs, profiles.playback.find(profiles.key(it, size)))
        }
    }

    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram {
        val outputs = outputBufferCount
        losses.clear()
        val session = Session(context, useHdr, outputs)
        return SwitchingShaderProgram(outputs, session::end, session::next)
    }

    override fun isNoOp(inputWidth: Int, inputHeight: Int): Boolean = candidates.all { it.document.isEmpty }

    private fun selection(reason: SelectionReason, size: Size, reports: List<CandidateReport>) = ShaderSelection(
        reports.find { it.status == CandidateStatus.SELECTED }?.candidate, reason, size.width, size.height, reports,
    )

    private fun program(
        variant: ShaderVariant?,
        useHdr: Boolean,
        diagnostics: ShaderDiagnostics,
        outputs: Int = 1,
        onConfigured: (ShaderGraphRuntimeStats) -> Unit,
    ) = UserShaderProgram(
        variant?.candidate?.document ?: ShaderDocument.EMPTY,
        targetSize = targetSize,
        paramValues = variant?.candidate?.paramValues.orEmpty(),
        parameters = variant?.candidate?.parameters ?: DynamicShaderParameters(ShaderDocument.EMPTY),
        diagnostics = diagnostics,
        allowDirect = !useHdr,
        precision = variant?.precision ?: ComputePrecision.HIGH,
        outputBufferCount = outputs,
        programCache = { programCache },
        onConfigured = onConfigured,
    )

    /** Saved and new measurements. */
    private inner class Profiles(context: Context, private val useHdr: Boolean) {
        private val store = store(context)
        val playback = playbackStore(context)

        fun key(variant: ShaderVariant, size: Size) = ShaderProfileStore.key(
            listOf(
                "four inputs", measuredDriver.orEmpty(), "${size.width}x${size.height}", "$targetSize", "hdr=$useHdr",
                diagnostics.run { "$passMergingEnabled $lumaPackingEnabled $directRenderingEnabled $narrowTargetsEnabled" },
            ) + variant.candidate.fingerprint(variant.precision),
        )

        fun known(variant: ShaderVariant, size: Size): Measurement? = store.find(key(variant, size))

        fun measure(variant: ShaderVariant, size: Size): Measurement {
            val key = key(variant, size)
            store.begin(key)
            val result = measureShader(size, { own, onConfigured -> program(variant, useHdr, own, onConfigured = onConfigured) }) {
                maxGraphBytes = diagnostics.maxGraphBytes
                passMergingEnabled = diagnostics.passMergingEnabled
                lumaPackingEnabled = diagnostics.lumaPackingEnabled
                directRenderingEnabled = diagnostics.directRenderingEnabled
                narrowTargetsEnabled = diagnostics.narrowTargetsEnabled
            }
            store.finish(key, result)
            Log.i(TAG, "$variant at ${size.width}x${size.height}: $result")
            return result
        }
    }

    /** The choices for one player. GL thread only. */
    private inner class Session(context: Context, private val useHdr: Boolean, private val outputs: Int) {
        private val profiles = Profiles(context, useHdr)
        private val power = context.getSystemService(PowerManager::class.java)
        /** What the current choice was made for. */
        private var chosenFrameNs = frameNs
        private var newFrameNs = chosenFrameNs
        private var newFrameSince = 0L
        private var changedAt = 0L
        private val monitor = LoadMonitor(chosenFrameNs)
        private val recorder = PlaybackRecorder(warmUpNs)
        private val recovery = QualityRecovery<ShaderVariant>(recoveryWaitNs)
        private val rejected = mutableMapOf<ShaderVariant, Measurement>()
        /** The latest measured time of each variant and the size it belongs to. */
        private val times = mutableMapOf<ShaderVariant, Pair<Measurement.Timed, Size>>()
        /** For the current [size]. The precision changes neither the graph nor its memory. */
        private val plans = mutableMapOf<Pair<ShaderCandidate, Size>, GraphPlan>()
        private val memory = mutableMapOf<ShaderCandidate, Long>()
        private var replanning = false
        private var size: Size? = null
        private var active: ShaderVariant? = null
        private var failure: String? = null
        private var thermalCheck = 0L

        fun next(width: Int, height: Int): GlShaderProgram? {
            val now = System.nanoTime()
            val size = Size(width, height)
            val previous = this.size
            val active = active
            val reason = when {
                previous == null -> SelectionReason.START
                previous != size -> SelectionReason.SIZE_CHANGED
                active != null && failure != null -> SelectionReason.REJECTED
                else -> {
                    watch(now)
                    when {
                        rateChanged(now) -> SelectionReason.RATE_CHANGED
                        active != null && monitor.overloaded(now) -> SelectionReason.SUSTAINED_LOAD
                        active != null && monitor.losesFrames(now) -> SelectionReason.FRAMES_DROPPED
                        mayReturn(now) -> SelectionReason.RECOVERED
                        else -> return null
                    }
                }
            }
            replanning = previous != null
            plans.clear()
            memory.clear()
            val overloaded = reason == SelectionReason.SUSTAINED_LOAD || reason == SelectionReason.FRAMES_DROPPED
            if (overloaded || reason == SelectionReason.REJECTED) recorder.overloaded()
            if (active != null) {
                failure?.let { rejected[active] = Measurement.Unsupported(it) }
                if (overloaded) leaveOut(active, size)
            }
            if (reason == SelectionReason.RECOVERED) recovery.undoStep()
            // A graph that is too large here may fit at another size.
            if (reason == SelectionReason.SIZE_CHANGED) rejected.clear()
            val frameNs = frameNs
            if (frameNs > chosenFrameNs && reason == SelectionReason.RATE_CHANGED) recovery.forget()
            chosenFrameNs = frameNs
            failure = null
            this.size = size
            monitor.reset()
            monitor.frameNs = frameNs
            changedAt = now

            // Later on, a measurement would freeze the picture.
            val deadline = if (previous == null) now + MEASURE_NS else now
            val reports = selectCandidate(variants, limitNs(frameNs), diagnostics.maxGraphBytes, recovery.leftOut, { known(it, size) }) {
                if (System.nanoTime() >= deadline) null else profiles.measure(it, size).also { result -> remember(it, result, size) }
            }
            val selected = selection(reason, size, reports)
            val chosen = selected.candidate?.let { ShaderVariant(it, checkNotNull(selected.computePrecision)) }
            if (reason == SelectionReason.RECOVERED) {
                // What was left out may not fit any more, for example at another size.
                if (chosen == active) return null
                recovery.switchedUp()
            }
            selection = selected
            this.active = chosen
            recorder.switchTo(chosen?.let { profiles.key(it, size) })
            Log.i(TAG, "$reason: ${chosen ?: "original frames"}")
            onSelected(selected)
            // The running program adapts to a new size by itself.
            if (previous != null && chosen == active) return null
            return create(chosen)
        }

        private fun create(variant: ShaderVariant?): GlShaderProgram {
            diagnostics.onGraphSample = {
                val now = System.nanoTime()
                monitor.sample(it, now)
                recorder.sample(it, now)
            }
            return program(variant, useHdr, diagnostics, outputs) { failure = it.degradedReason }
        }

        private fun known(variant: ShaderVariant, size: Size): Measurement? =
            rejected[variant]
                ?: profiles.known(variant, size)?.also { remember(variant, it, size) }
                // At the start the candidates are measured instead.
                ?: if (replanning) forecast(variant, size) else null

        /** Plans the graph for this size, because another one may run than at the measured size. Compiles nothing. */
        private fun forecast(variant: ShaderVariant, size: Size): Measurement? {
            val candidate = variant.candidate
            val document = candidate.document
            val caps = RuntimeCapabilities.probe()
            fun rendersDirectly(plan: GraphPlan) = !useHdr && diagnostics.directRenderingEnabled && plan.canRenderDirectly()
            return forecast(
                size, diagnostics.maxGraphBytes, times[variant],
                plan = {
                    plans.getOrPut(candidate to it) {
                        val target = resolveTargetSize(it.width, it.height, targetSize)
                        ShaderGraphPlanner.plan(document, it.width, it.height, target.width, target.height, caps, candidate.paramValues)
                    }
                },
                memory = {
                    memory.getOrPut(candidate) {
                        val narrowing = caps.narrowTargets && diagnostics.narrowTargetsEnabled
                        val prepared = prepareGraph(
                            it, document, caps, TextureLimits.probe(),
                            diagnostics.passMergingEnabled, diagnostics.lumaPackingEnabled, narrowing, ::rendersDirectly,
                        )
                        val plan = prepared.plan
                        plan.targetMemory(document, prepared.bound, narrowing, rendersDirectly(plan)).totalBytes
                    }
                },
            )
        }

        private fun remember(variant: ShaderVariant, result: Measurement, size: Size) {
            if (result is Measurement.Timed) times[variant] = result to size
        }

        /** Also everything that is known to need about as long. */
        private fun leaveOut(active: ShaderVariant, size: Size) {
            val limit = (known(active, size) as? Measurement.Timed)?.let { it.gpuTimeNs * 0.9 }
            val similar = if (limit == null) emptyList() else variants.filter { other ->
                (known(other, size) as? Measurement.Timed)?.let { it.gpuTimeNs >= limit } == true
            }
            recovery.stepDown(similar.toSet() + active)
        }

        /** Showing the original frames costs next to nothing, so then only the heat counts. */
        private fun mayReturn(now: Long): Boolean {
            val wait = if (qualityRecoveryEnabled) recovery.waitNs else null
            return wait != null && monitor.calm(now, wait, timed = active != null && diagnostics.gpuTimingMethod != null)
        }

        /** Waits a second, because a finger on a speed slider passes many values. */
        private fun rateChanged(now: Long): Boolean {
            val frameNs = frameNs
            if (abs(frameNs - chosenFrameNs) < chosenFrameNs / 100) {
                newFrameNs = chosenFrameNs
                return false
            }
            if (frameNs != newFrameNs) {
                newFrameNs = frameNs
                newFrameSince = now
            }
            return now - newFrameSince >= RATE_NS
        }

        private fun watch(now: Long) {
            while (true) {
                val loss = losses.poll() ?: break
                // Partly about the shader before.
                if (loss.startNs >= changedAt) monitor.dropped(loss.count, loss.startNs, loss.endNs)
            }
            monitor.frame(now)
            recorder.frame(now)
            save(recorder.due(now))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && now - thermalCheck >= 1_000_000_000) {
                thermalCheck = now
                val status = power?.currentThermalStatus
                recorder.thermal(status)
                monitor.thermal(status != null && status >= PowerManager.THERMAL_STATUS_SEVERE, now)
            }
        }

        fun end() = save(recorder.finish())

        /** Not on the GL thread, where a slow file would delay a frame. */
        private fun save(deltas: Map<String, PlaybackDelta>) {
            if (deltas.isEmpty()) return
            val nowMs = System.currentTimeMillis()
            Thread({ profiles.playback.add(deltas, nowMs) }, "UserShaderProfile").start()
        }
    }

    private class FrameLoss(val count: Int, val startNs: Long, val endNs: Long)

    public companion object {
        private const val TAG = "UserShader"

        /** No measurement of a first start begins later than this. */
        private const val MEASURE_NS = 3_000_000_000

        private const val RATE_NS = 1_000_000_000

        private fun checkedRate(fps: Double): Double {
            require(fps.isFinite() && fps > 0) { "targetFps must be positive, was $fps" }
            return fps
        }

        private fun store(context: Context) = ShaderProfileStore(File(context.codeCacheDir, "usershader-profiles/times"))

        private fun playbackStore(context: Context) = PlaybackProfileStore(File(context.codeCacheDir, "usershader-profiles/playback"))

        private fun adaptiveConfig(maxMemoryMb: Int?, targetSize: Size?): ShaderConfig {
            require(maxMemoryMb == null || maxMemoryMb > 0) { "maxMemoryMb must be positive, was $maxMemoryMb" }
            return shaderConfig {
                this.targetSize = targetSize
                if (maxMemoryMb != null) maxGraphBytes = maxMemoryMb * 1024L * 1024
            }
        }

        /** Forgets all measurements of this app, also of shaders that failed, and what playback has added. */
        public fun clearProfiles(context: Context) {
            store(context).clear()
            playbackStore(context).clear()
        }
    }
}
