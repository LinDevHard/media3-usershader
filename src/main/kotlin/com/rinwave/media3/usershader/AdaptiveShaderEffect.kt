package com.rinwave.media3.usershader

import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.util.Log
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import java.io.File

/**
 * Chooses the shader for this device by itself: the first of [candidates] that its GPU can run
 * in time and within the memory limit. **List them from the best picture to the lightest.** The
 * library cannot judge quality and trusts the order.
 *
 * The first start on a device measures the candidates, one after another until one fits. That
 * delays the first frame, by at most about three seconds and one more shader. Call [prepare]
 * earlier to avoid it. The results are kept for each GPU, driver, video size, target size, shader
 * and precision. When no candidate fits, the original frames are shown.
 *
 * During playback the effect moves on to a lighter candidate when the GPU stays too slow for ten
 * seconds, or when Android reports severe heat for thirty. It does not return to a heavier one before
 * the player is prepared again. Without GPU timing, see [ShaderDiagnostics.gpuTimingMethod], only
 * the heat counts.
 *
 * @param targetFps frames to draw per second: the frame rate of the video times the playback speed
 * @param maxMemoryMb limit for each graph in MiB, counted as in [ShaderDiagnostics.maxGraphBytes]
 * @param targetSize as in [UserShaderGlEffect]
 * @param onSelected runs on the GL thread after every choice
 */
@UnstableApi
public class AdaptiveShaderEffect(
    candidates: List<ShaderCandidate>,
    targetFps: Int,
    private val quality: ShaderQuality = ShaderQuality.BALANCED,
    maxMemoryMb: Int? = null,
    private val targetSize: Size? = null,
    private val onSelected: (ShaderSelection) -> Unit = {},
) : GlEffect {
    private val candidates = candidates.toList()
    private val frameNs = 1_000_000_000L / targetFps.also { require(it > 0) { "targetFps must be positive, was $it" } }
    private val limitNs = (frameNs * quality.frameShare).toLong()

    /** As in [UserShaderGlEffect.outputBufferCount]. */
    @Volatile public var outputBufferCount: Int = 1
        set(value) {
            require(value in 1..3) { "outputBufferCount must be 1, 2 or 3" }
            field = value
        }

    /**
     * Recommended here. Measuring fills it, so the chosen shader starts without a second
     * compilation, and so does a lighter one during playback if [prepare] has measured it.
     */
    @Volatile public var programCache: ShaderProgramCache? = null

    /**
     * Describes the running shader. Its options apply to all candidates, also while they are
     * measured. Turning [ShaderDiagnostics.profilingEnabled] off saves the timing fences, but then
     * only heat leads to a lighter shader.
     */
    public val diagnostics: ShaderDiagnostics = ShaderDiagnostics().apply { profilingEnabled = true }

    /** The latest choice of a player, or null before the first frame. */
    @Volatile public var selection: ShaderSelection? = null
        private set

    init {
        require(targetSize == null || (targetSize.width > 0 && targetSize.height > 0)) {
            "targetSize must be positive, was $targetSize"
        }
        require(maxMemoryMb == null || maxMemoryMb > 0) { "maxMemoryMb must be positive, was $maxMemoryMb" }
        if (maxMemoryMb != null) diagnostics.maxGraphBytes = maxMemoryMb * 1024L * 1024
    }

    /**
     * Measures every candidate for SDR video of this size, unless its result is known, and tells
     * which one a player would start with. Blocks for up to some seconds per candidate, so call
     * it on a worker thread, preferably while nothing is playing.
     */
    public fun prepare(context: Context, inputWidth: Int, inputHeight: Int): ShaderSelection {
        val size = Size(inputWidth, inputHeight)
        val profiles = Profiles(context, useHdr = false)
        val results = candidates.associateWith { profiles.known(it, size) ?: profiles.measure(it, size) }
        return selection(SelectionReason.START, size, selectCandidate(candidates, limitNs, diagnostics.maxGraphBytes, known = results::get))
    }

    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram {
        val outputs = outputBufferCount
        return SwitchingShaderProgram(outputs, Session(context, useHdr, outputs)::next)
    }

    override fun isNoOp(inputWidth: Int, inputHeight: Int): Boolean = candidates.all { it.document.isEmpty }

    private fun selection(reason: SelectionReason, size: Size, reports: List<CandidateReport>) = ShaderSelection(
        reports.find { it.status == CandidateStatus.SELECTED }?.candidate, reason, size.width, size.height, reports,
    )

    private fun program(
        candidate: ShaderCandidate?,
        useHdr: Boolean,
        diagnostics: ShaderDiagnostics,
        outputs: Int = 1,
        onConfigured: (ShaderGraphRuntimeStats) -> Unit,
    ) = UserShaderProgram(
        candidate?.document ?: ShaderDocument.EMPTY,
        targetSize = targetSize,
        paramValues = candidate?.paramValues.orEmpty(),
        parameters = candidate?.parameters ?: DynamicShaderParameters(ShaderDocument.EMPTY),
        diagnostics = diagnostics,
        allowDirect = !useHdr,
        precision = candidate?.computePrecision ?: ComputePrecision.HIGH,
        outputBufferCount = outputs,
        programCache = { programCache },
        onConfigured = onConfigured,
    )

    /** Saved and new measurements. */
    private inner class Profiles(context: Context, private val useHdr: Boolean) {
        private val store = store(context)

        private fun key(candidate: ShaderCandidate, size: Size) = ShaderProfileStore.key(
            listOf(
                measuredDriver.orEmpty(), "${size.width}x${size.height}", "$targetSize", "hdr=$useHdr",
                diagnostics.run { "$passMergingEnabled $lumaPackingEnabled $directRenderingEnabled" },
            ) + candidate.fingerprint,
        )

        fun known(candidate: ShaderCandidate, size: Size): Measurement? = store.find(key(candidate, size))

        fun measure(candidate: ShaderCandidate, size: Size): Measurement {
            val key = key(candidate, size)
            store.begin(key)
            val result = measureShader(size, { own, onConfigured -> program(candidate, useHdr, own, onConfigured = onConfigured) }) {
                maxGraphBytes = diagnostics.maxGraphBytes
                passMergingEnabled = diagnostics.passMergingEnabled
                lumaPackingEnabled = diagnostics.lumaPackingEnabled
                directRenderingEnabled = diagnostics.directRenderingEnabled
            }
            store.finish(key, result)
            Log.i(TAG, "$candidate at ${size.width}x${size.height}: $result")
            return result
        }
    }

    /** The choices for one player. GL thread only. */
    private inner class Session(context: Context, private val useHdr: Boolean, private val outputs: Int) {
        private val profiles = Profiles(context, useHdr)
        private val power = context.getSystemService(PowerManager::class.java)
        private val monitor = LoadMonitor(frameNs)
        private val overloaded = mutableSetOf<ShaderCandidate>()
        private val rejected = mutableMapOf<ShaderCandidate, Measurement>()
        /** The latest measured time of each candidate and the size it belongs to. */
        private val times = mutableMapOf<ShaderCandidate, Pair<Measurement.Timed, Size>>()
        /** What planning told about candidates without a measurement at the current [size]. */
        private val forecasts = mutableMapOf<ShaderCandidate, Forecast>()
        private var replanning = false
        private var size: Size? = null
        private var active: ShaderCandidate? = null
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
                active == null -> return null
                failure != null -> SelectionReason.REJECTED
                isOverloaded(now) -> SelectionReason.SUSTAINED_LOAD
                else -> return null
            }
            replanning = previous != null
            forecasts.clear()
            if (active != null) {
                failure?.let { rejected[active] = Measurement.Unsupported(it) }
                if (reason == SelectionReason.SUSTAINED_LOAD) leaveOut(active, size)
            }
            // A graph that is too large here may fit at another size.
            if (reason == SelectionReason.SIZE_CHANGED) rejected.clear()
            failure = null
            this.size = size
            monitor.reset()

            // Later on, a measurement would freeze the picture.
            val deadline = if (previous == null) now + MEASURE_NS else now
            val reports = selectCandidate(candidates, limitNs, diagnostics.maxGraphBytes, overloaded, { known(it, size) }) {
                if (System.nanoTime() >= deadline) null else profiles.measure(it, size).also { result -> remember(it, result, size) }
            }
            val selected = selection(reason, size, reports)
            selection = selected
            this.active = selected.candidate
            Log.i(TAG, "$reason: ${selected.candidate ?: "original frames"}")
            onSelected(selected)
            // The running program adapts to a new size by itself.
            if (previous != null && selected.candidate === active) return null
            return create(selected.candidate)
        }

        private fun create(candidate: ShaderCandidate?): GlShaderProgram {
            diagnostics.onGraphSample = { monitor.sample(it, System.nanoTime()) }
            return program(candidate, useHdr, diagnostics, outputs) { failure = it.degradedReason }
        }

        private fun known(candidate: ShaderCandidate, size: Size): Measurement? =
            rejected[candidate]
                ?: profiles.known(candidate, size)?.also { remember(candidate, it, size) }
                // At the start the candidates are measured instead.
                ?: if (replanning) forecasts.getOrPut(candidate) { Forecast(forecast(candidate, size)) }.result else null

        /** Plans the graph for this size, because another one may run than at the measured size. Compiles nothing. */
        private fun forecast(candidate: ShaderCandidate, size: Size): Measurement? {
            val document = candidate.document
            val caps = RuntimeCapabilities.probe()
            fun rendersDirectly(plan: GraphPlan) = !useHdr && diagnostics.directRenderingEnabled && plan.canRenderDirectly()
            return forecast(
                size, diagnostics.maxGraphBytes, times[candidate],
                plan = {
                    val target = resolveTargetSize(it.width, it.height, targetSize)
                    ShaderGraphPlanner.plan(document, it.width, it.height, target.width, target.height, caps, candidate.paramValues)
                },
                memory = {
                    val prepared = prepareGraph(
                        it, document, caps, TextureLimits.probe(),
                        diagnostics.passMergingEnabled, diagnostics.lumaPackingEnabled, ::rendersDirectly,
                    )
                    val plan = prepared.plan
                    plan.estimateMemory(plan.targetSlots(), document, prepared.bound, rendersDirectly(plan)).totalBytes
                },
            )
        }

        private fun remember(candidate: ShaderCandidate, result: Measurement, size: Size) {
            if (result is Measurement.Timed) times[candidate] = result to size
        }

        /** Also everything that is known to need about as long. */
        private fun leaveOut(active: ShaderCandidate, size: Size) {
            overloaded += active
            val limit = (known(active, size) as? Measurement.Timed ?: return).gpuTimeNs * 0.9
            overloaded += candidates.filter { other -> (known(other, size) as? Measurement.Timed)?.let { it.gpuTimeNs >= limit } == true }
        }

        private fun isOverloaded(now: Long): Boolean {
            monitor.frame(now)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && now - thermalCheck >= 1_000_000_000) {
                thermalCheck = now
                monitor.thermal(power != null && power.currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE, now)
            }
            return monitor.overloaded(now)
        }
    }

    /** Null when the time stays unknown. */
    private class Forecast(val result: Measurement?)

    public companion object {
        private const val TAG = "UserShader"

        /** No measurement of a first start begins later than this. */
        private const val MEASURE_NS = 3_000_000_000

        private fun store(context: Context) = ShaderProfileStore(File(context.codeCacheDir, "usershader-profiles/times"))

        /** Forgets all measurements of this app, also of shaders that failed. */
        public fun clearProfiles(context: Context): Unit = store(context).clear()
    }
}
