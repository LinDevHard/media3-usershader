package com.rinwave.media3.usershader

import android.opengl.GLES30.*
import com.rinwave.media3.usershader.internal.gl.CacheLookup
import com.rinwave.media3.usershader.internal.optimization.LoweredPass
import com.rinwave.media3.usershader.internal.profiling.FramePipeline
import com.rinwave.media3.usershader.internal.profiling.HostPassProfiler

/** Planned graph storage, excluding external input/output, driver overhead and CPU copies. */
public data class ShaderMemoryEstimate(
    public val targetBytes: Long,
    public val textureBytes: Long,
    public val bufferBytes: Long,
) {
    public val totalBytes: Long = targetBytes + textureBytes + bufferBytes
}

/**
 * Where [ShaderDiagnostics.gpuTimeNs] comes from.
 *
 * New values may come in a minor version, so give a `when` an `else`.
 */
public enum class GpuTimingMethod {
    /**
     * Kernel timestamps of two fences around the graph (Android 13+). Elapsed time of all
     * fragment and compute passes, including gaps while the GPU waits or serves another app.
     */
    FENCE,

    /** `GL_EXT_disjoint_timer_query`. Some drivers may count only part of the work. */
    TIMER_QUERY,
}

/**
 * GPU time of one pass, by the method in [ShaderDiagnostics.gpuTimingMethod].
 *
 * @property gpuTimeNs median of the latest [samples], or null before the first one
 * @property samples how many samples the median uses, 9 at most
 */
public data class ShaderPassTiming(
    public val pass: RuntimeShaderPass,
    public val gpuTimeNs: Long?,
    public val samples: Int,
)

/**
 * What became of the timing samples since the last configuration. Every timed frame ends up in
 * [completed], [dropped] or [disjoint]; the newest ones may still be on their way.
 *
 * @property completed samples that gave a time
 * @property delayed the part of [completed] that was not ready when the next frame started
 * @property dropped frames without a sample, because earlier ones were still pending or the timer was not available
 * @property disjoint samples without a usable time, for example because the GPU changed its clock
 */
public data class ShaderTimingSamples(
    public val completed: Long = 0,
    public val delayed: Long = 0,
    public val dropped: Long = 0,
    public val disjoint: Long = 0,
)

/**
 * What happened to the input frames since the last configuration. Unlike
 * [ShaderDiagnostics.skippedByPacing], a flush or a repeated clip does not reset the counts.
 *
 * @property received frames that Media3 passed to the shader
 * @property skipped the part of [received] that [FramePacing] left out on purpose
 * @property processed frames that the shader drew, passthrough on fallback included
 */
public data class ShaderFrameCounts(
    public val received: Long = 0,
    public val skipped: Long = 0,
    public val processed: Long = 0,
)

/** Diagnostics for the most recent configuration. Set options before preparing the player. */
public class ShaderDiagnostics internal constructor() {
    /** Hard cap on estimated graph bytes. An over-budget graph falls back to passthrough. */
    @Volatile public var maxGraphBytes: Long = Long.MAX_VALUE
        set(value) {
            require(value >= 0)
            field = value
        }

    /**
     * The graph that the other results describe. The GL thread clears it before it changes them for a
     * new configuration, and sets a new instance after that.
     */
    @Volatile internal var graph: ShaderGraphRuntimeStats? = null

    /**
     * All results of the running graph at once. Null before the first configuration and while the graph
     * is being built. Never waits for the GL thread, but call it once per screen update rather than per
     * frame. Like [effectiveComputePrecision], the first call after a start from a [ShaderProgramCache]
     * analyses the source.
     */
    public fun snapshot(): ShaderDiagnosticsSnapshot? {
        while (true) {
            val graph = graph ?: return null
            val snapshot = ShaderDiagnosticsSnapshot(
                graph = graph,
                memory = plannedMemory,
                traffic = traffic,
                timing = ShaderTimingSnapshot(gpuTimingMethod, gpuTimeNs, passTimings, timingSamples),
                optimizations = ShaderOptimizationSnapshot(
                    directRenderingActive, lumaPackingActive, mergedPassCount, narrowTargetCount,
                    effectiveComputePrecision, optimizationRefusals,
                ),
                programCacheHits = programCacheHits,
                programCacheMisses = programCacheMisses,
                frames = frameCounts,
                frameStride = frameStride,
                framePipeline = framePipeline,
                hostTimings = hostTimings,
            )
            // Otherwise the values may come from two graphs.
            if (this.graph === graph) return snapshot
        }
    }

    /** Request asynchronous GPU timings at the next configuration. */
    @Volatile public var profilingEnabled: Boolean = false

    /** Emit Android system trace sections, including shader descriptions. Set before creating the GL program. */
    @Volatile public var tracingEnabled: Boolean = false

    /** Measure host CPU and elapsed pass times independently of GPU timers. Set before configuration. */
    @Volatile public var hostProfilingEnabled: Boolean = false

    @Volatile internal var hostPasses: List<HostPassProfiler> = emptyList()

    /** Read on demand. Empty when disabled or no passes are active. */
    public val hostTimings: List<ShaderHostTiming> get() = hostPasses.map { it.snapshot() }

    /** Enable Media3 frame flow and rotating GPU graph/present samples at configure time. */
    @Volatile public var pipelineProfilingEnabled: Boolean = false

    @Volatile internal var pipeline: FramePipeline? = null

    /** Read on demand, e.g. once per second. Null when disabled. */
    public val framePipeline: FramePipelineStats? get() = pipeline?.snapshot()

    /** Current input stride and intentional skips since configure or flush. */
    @Volatile public var frameStride: Int = 1
        internal set
    @Volatile public var skippedByPacing: Long = 0
        internal set

    /** Tells intentional skips from frames that never reached the shader. */
    @Volatile public var frameCounts: ShaderFrameCounts = ShaderFrameCounts()
        internal set

    /** Allow eligible SDR video graphs to write directly to the current Media3 framebuffer. */
    @Volatile public var directRenderingEnabled: Boolean = true

    /** True when this configuration omits the intermediate target and presentation draw. */
    @Volatile public var directRenderingActive: Boolean = false
        internal set

    /**
     * Draw neighbouring fragment passes at once where their source allows it. This saves reads and
     * writes of intermediate textures. The graph and its timings then list such passes as one, with
     * ` + ` between the descriptions. Off by default, because rounding differs slightly on Adreno.
     * Takes effect at the next configuration.
     */
    @Volatile public var passMergingEnabled: Boolean = false

    /**
     * Store four luma pixels in one texel where a doubler such as CuNNy or RAVU-Lite computes them together and
     * the graph needs no more memory for it. The picture stays the same. The last pass of the
     * shader then reports half the width and height. Takes effect at the next configuration.
     */
    @Volatile public var lumaPackingEnabled: Boolean = true

    /** True when the running graph stores four luma pixels in one texel, see [lumaPackingEnabled]. */
    @Volatile public var lumaPackingActive: Boolean = false
        internal set

    /**
     * Store only the channels that the shader uses in the targets of fragment passes, `R16F` or `RG16F` instead of
     * `RGBA16F`. A target stays wide unless the source proves that nothing reads the other channels.
     * Takes effect at the next configuration.
     */
    @Volatile public var narrowTargetsEnabled: Boolean = true

    /** Off only in tests, which compare the picture with one where every pass has a texture of its own. */
    @Volatile internal var targetReuseEnabled: Boolean = true

    /** How many textures of the running graph hold one or two channels, see [narrowTargetsEnabled]. */
    @Volatile public var narrowTargetCount: Int = 0
        internal set

    /** How many draws [passMergingEnabled] saves in the running graph: 8 when 17 passes run as 9. */
    @Volatile public var mergedPassCount: Int = 0
        internal set

    @Volatile internal var loweredPasses: Lazy<List<LoweredPass>> = lazyOf(emptyList())

    /**
     * The lowest precision that any compute pass of the running graph got. [optimizationRefusals]
     * lists the passes that got less than requested. This is what the library asks for in the
     * source: a driver may still compute `mediump` in `highp`.
     *
     * Read on demand: the first read after a start from a [ShaderProgramCache] analyses the source.
     */
    public val effectiveComputePrecision: ComputePrecision
        get() = loweredPasses.value.maxOfOrNull { it.precision } ?: ComputePrecision.HIGH

    /** How many programs the latest configuration took from a [ShaderProgramCache]. */
    @Volatile public var programCacheHits: Int = 0
        internal set

    /**
     * How many programs it had to compile although a [ShaderProgramCache] was set. Includes
     * programs that the driver then rejected. Without a cache both counts are zero.
     */
    @Volatile public var programCacheMisses: Int = 0
        internal set

    @Volatile internal var refusals: List<OptimizationRefusal> = emptyList()

    /**
     * Why requested optimizations were not applied, or not everywhere. Empty for what is turned
     * off. After a fallback see [ShaderGraphRuntimeStats.degradedReason] instead.
     * Read on demand, like [effectiveComputePrecision].
     */
    public val optimizationRefusals: List<OptimizationRefusal>
        get() = refusals + loweredPasses.value.mapNotNull { pass ->
            pass.refusal?.let { OptimizationRefusal(ShaderOptimization.COMPUTE_PRECISION, pass.description, it) }
        }

    internal fun resetPlanning() {
        lumaPackingActive = false
        mergedPassCount = 0
        narrowTargetCount = 0
        loweredPasses = lazyOf(emptyList())
        programCacheHits = 0
        programCacheMisses = 0
        refusals = emptyList()
    }

    internal fun countProgram(lookup: CacheLookup) {
        if (lookup == CacheLookup.HIT) programCacheHits++ else programCacheMisses++
        val refusal = lookup.refusal?.let { OptimizationRefusal(ShaderOptimization.PROGRAM_CACHE, null, it) } ?: return
        if (refusal !in refusals) refusals += refusal
    }

    /** Logical intermediate traffic of the running graph. Null before configuration or on fallback. */
    @Volatile public var traffic: ShaderTrafficEstimate? = null
        internal set

    /** Includes the rejected plan when the budget is exceeded. */
    @Volatile public var plannedMemory: ShaderMemoryEstimate? = null
        internal set

    /**
     * Last completed sample including presentation, null before a valid result or if unsupported.
     * See [gpuTimingMethod]: fences give elapsed time, a timer query gives GPU work alone.
     * Reading it once per frame repeats some samples and misses others when the GPU is behind.
     * For percentiles use [FramePipelineStats.graphGpu], which counts every sample once.
     */
    @Volatile public var gpuTimeNs: Long? = null
        internal set

    /** How the current graph is timed. Null while profiling is off or when no method is reliable here. */
    @Volatile public var gpuTimingMethod: GpuTimingMethod? = null
        internal set

    /** Also time every pass, see [passTimings]. Takes effect at the next configuration. */
    @Volatile public var passProfilingEnabled: Boolean = false

    /**
     * One entry per pass, in the order of [ShaderGraphRuntimeStats.passes], while
     * [passProfilingEnabled] is on and this device can time the graph. Otherwise empty.
     */
    @Volatile public var passTimings: List<ShaderPassTiming> = emptyList()
        internal set

    /** Counts samples of the whole graph and of single passes. All zero while profiling is off. */
    @Volatile public var timingSamples: ShaderTimingSamples = ShaderTimingSamples()
        internal set

    /** Gets every completed sample of the whole graph exactly once, on the GL thread. */
    @Volatile internal var onGraphSample: ((Long) -> Unit)? = null

    private var passSamples: List<ArrayDeque<Long>> = emptyList()

    internal fun countCompleted(delayed: Boolean) {
        timingSamples = timingSamples.run { copy(completed = completed + 1, delayed = this.delayed + if (delayed) 1 else 0) }
    }

    internal fun countDropped() {
        timingSamples = timingSamples.run { copy(dropped = dropped + 1) }
    }

    internal fun countDisjoint(samples: Int = 1) {
        timingSamples = timingSamples.run { copy(disjoint = disjoint + samples) }
    }

    internal fun startPasses(passes: List<RuntimeShaderPass>) {
        passSamples = passes.map { ArrayDeque(PASS_SAMPLES) }
        passTimings = passes.map { ShaderPassTiming(it, null, 0) }
    }

    internal fun addPassSample(index: Int, timeNs: Long) {
        val samples = passSamples.getOrNull(index) ?: return
        if (samples.size == PASS_SAMPLES) samples.removeFirst()
        samples.addLast(timeNs)
        val median = samples.sorted()[(samples.size - 1) / 2]
        passTimings = passTimings.toMutableList().also { it[index] = it[index].copy(gpuTimeNs = median, samples = samples.size) }
    }

    internal fun checkBudget(memory: ShaderMemoryEstimate) {
        plannedMemory = memory
        val budget = maxGraphBytes
        if (memory.totalBytes > budget) {
            throw UserShaderException("Graph requires ${memory.totalBytes} bytes, budget is $budget bytes")
        }
    }

    private companion object {
        const val PASS_SAMPLES = 9
    }
}
