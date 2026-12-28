@file:OptIn(UnstableApi::class)

package com.rinwave.media3.usershader.internal.runtime

import android.opengl.GLES30
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.GlObjectsProvider
import androidx.media3.common.GlTextureInfo
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BaseGlShaderProgram
import com.rinwave.media3.usershader.ComputePrecision
import com.rinwave.media3.usershader.DynamicShaderParameters
import com.rinwave.media3.usershader.FramePacing
import com.rinwave.media3.usershader.RuntimeShaderPass
import com.rinwave.media3.usershader.ShaderDiagnostics
import com.rinwave.media3.usershader.ShaderDocument
import com.rinwave.media3.usershader.ShaderFrameCounts
import com.rinwave.media3.usershader.ShaderGraphRuntimeStats
import com.rinwave.media3.usershader.ShaderProgramCache
import com.rinwave.media3.usershader.ShaderScaler
import com.rinwave.media3.usershader.ShaderTimingSamples
import com.rinwave.media3.usershader.UserShaderException
import com.rinwave.media3.usershader.internal.gl.ResourceScope
import com.rinwave.media3.usershader.internal.gl.StageSource
import com.rinwave.media3.usershader.internal.gl.checkContextAlive
import com.rinwave.media3.usershader.internal.gl.loadOrCompile
import com.rinwave.media3.usershader.internal.gl.proveContextAlive
import com.rinwave.media3.usershader.internal.gl.stages
import com.rinwave.media3.usershader.internal.graph.GraphPlan
import com.rinwave.media3.usershader.internal.graph.RuntimeCapabilities
import com.rinwave.media3.usershader.internal.graph.ShaderGraphPlanner
import com.rinwave.media3.usershader.internal.graph.TextureLimits
import com.rinwave.media3.usershader.internal.graph.canRenderDirectly
import com.rinwave.media3.usershader.internal.graph.estimateTraffic
import com.rinwave.media3.usershader.internal.graph.prepareGraph
import com.rinwave.media3.usershader.internal.profiling.FramePipeline
import com.rinwave.media3.usershader.internal.profiling.GraphTimer
import com.rinwave.media3.usershader.internal.profiling.HostPassProfiler
import com.rinwave.media3.usershader.internal.profiling.ShaderTrace
import com.rinwave.media3.usershader.internal.profiling.TimingCycle
import com.rinwave.media3.usershader.internal.profiling.section

/**
 * Without a known target, OUTPUT is assumed N× the input so the `//!WHEN`
 * upscale gates trigger.
 */
internal const val OUTPUT_GATE_SCALE = 4

/** The `OUTPUT` size the planner gates against: [target], or the 4× fallback. */
internal fun resolveTargetSize(inputWidth: Int, inputHeight: Int, target: Size?): Size =
    target ?: Size(inputWidth * OUTPUT_GATE_SCALE, inputHeight * OUTPUT_GATE_SCALE)

/**
 * A mini render-graph runtime for mpv user-shaders on top of a single
 * [BaseGlShaderProgram]. Media3 sees one effect; the whole multi-pass graph
 * (conv chains, depth-to-space, residual) runs inside `drawFrame` over its own
 * FP16 FBOs.
 *
 * Passes arrive already concatenated from the `.glsl` files of the chain. The
 * resolution of each intermediate texture is computed by [ShaderGraphPlanner];
 * the result of the `MAIN` stage is presented into the Media3 output texture.
 *
 * FP16 is a hard requirement (CNN feature maps go beyond [0,1] and go negative).
 * If color-renderable FP16 is unavailable, the plan fails ([UserShaderException])
 * or the shader does not build ([GlUtil.GlException]) — the runtime degrades to
 * a simple passthrough (the frame without upscaling) instead of breaking the pipeline.
 */
@UnstableApi
internal class UserShaderProgram(
    private val document: ShaderDocument,
    /** Display/target size for `OUTPUT` and `target_size`; null → [OUTPUT_GATE_SCALE]× the input. */
    private val targetSize: Size? = null,
    private val paramValues: Map<String, Float> = emptyMap(),
    private val comparison: (() -> Float)? = null,
    private val parameters: DynamicShaderParameters = DynamicShaderParameters(document),
    private val diagnostics: ShaderDiagnostics = ShaderDiagnostics(),
    private val allowDirect: Boolean = false,
    private val pacing: FramePacing = FramePacing.Original,
    private val precision: ComputePrecision = ComputePrecision.HIGH,
    private val outputBufferCount: Int = 1,
    private val programCache: () -> ShaderProgramCache? = { null },
    /** Resizes to [targetSize], so it needs one. */
    private val scaler: () -> ShaderScaler? = { null },
    /** Tests turn the workarounds for one GPU on or off on another. */
    private val probe: () -> RuntimeCapabilities = RuntimeCapabilities::probe,
    private val trace: ShaderTrace? = if (diagnostics.tracingEnabled) ShaderTrace() else null,
    private val onConfigured: (ShaderGraphRuntimeStats) -> Unit = {},
) : BaseGlShaderProgram(HIGH_PRECISION, outputBufferCount) {

    private val graphResources = ResourceScope()
    private val presenterResources = ResourceScope()

    private var plan: GraphPlan = GraphPlan(emptyList(), 0, 0, emptyList())
    private val outputFbo = IntArray(1)
    private lateinit var input: TexRef
    /** Null while the original is shown because the graph could not be built. */
    private var executor: GraphExecutor? = null
    /** Null when the graph draws directly. */
    private var presenter: FramePresenter? = null

    private var inputWidth = 0
    private var inputHeight = 0
    private var degraded = false
    private var degradedReason: String? = null
    private var timer: GraphTimer? = null
    private val pacer = if (pacing == FramePacing.Original) null else FramePacer(pacing)
    private var queuedAt = 0L
    /** Media3 queued this frame and will release its output, unlike a direct [drawFrame] call. */
    private var queued = false
    private var pipeline: FramePipeline? = null
    private var timing: TimingCycle? = null
    private var frameIndex = 0
    /** No frame of this graph has been drawn yet. */
    private var unproven = true

    override fun configure(inputWidth: Int, inputHeight: Int): Size = trace.section("UserShader.configure") {
        diagnostics.graph = null
        trace?.release()
        resetPacing()
        this.inputWidth = inputWidth
        this.inputHeight = inputHeight
        releaseGraph()
        unproven = true

        pipeline = if (diagnostics.pipelineProfilingEnabled) FramePipeline() else null
        diagnostics.pipeline = pipeline
        diagnostics.directRenderingActive = false
        diagnostics.traffic = null
        diagnostics.resetPlanning()
        // Media3 configures inside the first queue call, so that frame has already been received.
        diagnostics.frameCounts = ShaderFrameCounts(received = if (queued) 1 else 0)
        diagnostics.plannedMemory = null
        diagnostics.gpuTimeNs = null
        diagnostics.gpuTimingMethod = null
        diagnostics.startPasses(emptyList())
        diagnostics.timingSamples = ShaderTimingSamples()
        presenterResources.release()
        presenter = null
        input = TexRef(0, inputWidth, inputHeight)
        try {
            build()
            degraded = false
            degradedReason = null
        } catch (e: GlUtil.GlException) {
            degradeToPassthrough(e)
        } catch (e: UserShaderException) {
            degradeToPassthrough(e)
        }

        val direct = executor?.direct == true
        if (!direct) {
            presenter = FramePresenter(
                ::program, presenterResources, comparison, executor?.presented ?: input,
                if (degraded) 0f else plan.offsetX,
                if (degraded) 0f else plan.offsetY,
            )
        }
        diagnostics.directRenderingActive = direct
        reportConfiguration(inputWidth, inputHeight)
    }

    /** Plans, compiles and allocates the graph for the current input size. */
    private fun build() {
        val caps = probe()
        val target = resolveTargetSize(inputWidth, inputHeight, targetSize)
        plan = ShaderGraphPlanner.plan(
            document,
            inputWidth,
            inputHeight,
            target.width,
            target.height,
            caps,
            paramValues,
            scaler().takeIf { targetSize != null },
        )
        plan.skipped.forEach { Log.i(TAG, "pass '$it' skipped: its hooks never fire in this pipeline") }
        fun rendersDirectly(plan: GraphPlan) =
            allowDirect && comparison == null && diagnostics.directRenderingEnabled && plan.canRenderDirectly()
        val narrowing = caps.narrowTargets && diagnostics.narrowTargetsEnabled
        val prepared = prepareGraph(
            plan, document, caps, TextureLimits.probe(),
            diagnostics.passMergingEnabled, diagnostics.lumaPackingEnabled, narrowing, ::rendersDirectly,
        )
        val compiler = GraphCompiler(document, paramValues, precision, caps, diagnostics, graphResources, ::program)
        val graph = compiler.compile(prepared, narrowing, ::rendersDirectly)
        plan = graph.plan
        val storage = GraphStorage(graph, document, graphResources)
        val hosts = if (diagnostics.hostProfilingEnabled) runtimePasses().map { HostPassProfiler(it) } else emptyList()
        diagnostics.hostPasses = hosts
        executor = GraphExecutor(
            graph, storage, document, input,
            // The assumed 4x gate would be a made-up size, so without a target report what the graph produces.
            targetSize ?: Size(plan.outputWidth, plan.outputHeight),
            parameters, paramValues, hosts, trace,
        )
        startTiming(graph.direct)
        diagnostics.lumaPackingActive = graph.lumaPacked
        diagnostics.mergedPassCount = plan.passes.sumOf { (it.parts.size - 1).coerceAtLeast(0) }
        diagnostics.narrowTargetCount = storage.narrowCount
        diagnostics.traffic = plan.estimateTraffic(graph.direct, graph.layout.channels)
        diagnostics.refusals += graph.refusals
        diagnostics.loweredPasses = compiler.loweredPasses(graph)
    }

    private fun startTiming(direct: Boolean) {
        val eachPass = diagnostics.passProfilingEnabled
        if (!diagnostics.profilingEnabled && !eachPass && pipeline == null && pacing !is FramePacing.Adaptive) return
        timer = GraphTimer.create(diagnostics, hasCompute = plan.passes.any { it.pass.compute != null }, pacer = pacer)
        timing = timer?.let {
            TimingCycle(it, if (eachPass) plan.passes.size else 0,
                present = pipeline != null && !direct, pipeline = pipeline != null)
        }
        diagnostics.gpuTimingMethod = timer?.method
        if (eachPass && timer != null) diagnostics.startPasses(runtimePasses())
    }

    private fun program(stages: List<StageSource>): Int =
        loadOrCompile(stages, programCache(), onLookup = diagnostics::countProgram)

    private fun reportConfiguration(inputWidth: Int, inputHeight: Int): Size {
        val outputWidth = if (degraded) inputWidth else plan.outputWidth
        val outputHeight = if (degraded) inputHeight else plan.outputHeight
        val stats = ShaderGraphRuntimeStats(
            outputWidth = outputWidth,
            outputHeight = outputHeight,
            passes = if (degraded) emptyList() else runtimePasses(),
            degradedReason = degradedReason,
        )
        diagnostics.graph = stats
        onConfigured(stats)
        // On degradation we return the source size (no upscale is applied).
        return Size(outputWidth, outputHeight)
    }

    private fun runtimePasses() = plan.passes.map { RuntimeShaderPass(it.pass.desc, it.outWidth, it.outHeight) }

    /** No FP16 targets / an unsupported feature / a broken shader — play the frame as-is. */
    private fun degradeToPassthrough(cause: Exception) {
        Log.w(TAG, "shader graph was not built, passthrough: ${cause.message}")
        degraded = true
        degradedReason = cause.message ?: cause.javaClass.simpleName
        releaseGraph()
    }

    internal fun pollGpuTimeNs(): Long? = timer?.poll()

    override fun queueInputFrame(provider: GlObjectsProvider, inputTexture: GlTextureInfo, presentationTimeUs: Long) {
        diagnostics.frameCounts = diagnostics.frameCounts.run { copy(received = received + 1) }
        if (pacer != null && !degraded && inputTexture.width == inputWidth && inputTexture.height == inputHeight) {
            diagnostics.frameStride = pacer.stride
            if (!pacer.accept(presentationTimeUs)) {
                diagnostics.skippedByPacing = pacer.skipped
                diagnostics.frameCounts = diagnostics.frameCounts.run { copy(skipped = skipped + 1) }
                getInputListener().onInputFrameProcessed(inputTexture)
                getInputListener().onReadyToAcceptInputFrame()
                return
            }
        }
        // BaseGlShaderProgram configures lazily inside the first queue call.
        queued = true
        if (pipeline != null || diagnostics.pipelineProfilingEnabled) queuedAt = System.nanoTime()
        try {
            trace.section("UserShader.queueInput") {
                super.queueInputFrame(provider, inputTexture, presentationTimeUs)
            }
        } finally {
            queued = false
        }
    }

    override fun releaseOutputFrame(outputTexture: GlTextureInfo) {
        pipeline?.release(outputTexture.fboId, System.nanoTime())
        trace?.release(outputTexture.fboId)
        trace.section("UserShader.releaseOutput") { super.releaseOutputFrame(outputTexture) }
    }

    private fun resetPacing() {
        pacer?.reset()
        diagnostics.frameStride = pacer?.stride ?: 1
        diagnostics.skippedByPacing = 0
    }

    override fun signalEndOfCurrentInputStream() {
        resetPacing()
        timer?.discontinuity()
        super.signalEndOfCurrentInputStream()
    }

    override fun flush() {
        resetPacing()
        trace?.release()
        timer?.discontinuity()
        pipeline?.resetFlow()
        diagnostics.hostPasses.forEach { it.reset() }
        super.flush()
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) = trace.section("UserShader.drawFrame") {
        if (queued && pacer != null) pacer.started(presentationTimeUs)
        drawGraph(inputTexId, presentationTimeUs)
        if (queued) {
            trace?.submitted(outputFbo[0])
            diagnostics.frameCounts = diagnostics.frameCounts.run { copy(processed = processed + 1) }
        }
    }

    private fun drawGraph(inputTexId: Int, presentationTimeUs: Long) {
        val flow = if (queued) pipeline else null
        val start = if (flow != null) System.nanoTime() else 0L
        var presentStart = 0L
        var presentEnd = 0L
        try {
            timing?.beginFrame()
            input.texId = inputTexId
            GLES30.glGetIntegerv(GLES30.GL_FRAMEBUFFER_BINDING, outputFbo, 0)
            executor?.draw(outputFbo[0], frameIndex, timing)
            presenter?.let {
                timing?.beginPresent()
                if (flow != null) presentStart = System.nanoTime()
                trace.section("UserShader.present") { it.draw(inputTexId, outputFbo[0]) }
                if (flow != null) presentEnd = System.nanoTime()
                timing?.endPresent()
            }
            // A pass costs the same on every frame, so the first one tells whether the GPU survives it.
            if (unproven && !degraded) trace.section("UserShader.firstFrameCheck") { proveContextAlive() }
            else checkContextAlive()
            unproven = false
            if (!degraded) frameIndex++
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e, presentationTimeUs)
        } catch (e: UserShaderException) {
            throw VideoFrameProcessingException(e, presentationTimeUs)
        } finally {
            timing?.endFrame()
        }
        flow?.submitted(queuedAt, start, presentStart, presentEnd, System.nanoTime(), outputFbo[0], direct = presenter == null)
    }

    override fun release() {
        try {
            trace?.release()
            super.release()
        } finally {
            releaseGraph()
            presenterResources.release()
        }
    }

    private fun releaseGraph() {
        timer?.release()
        timer = null
        timing = null
        graphResources.release()
        executor = null
        diagnostics.hostPasses = emptyList()
    }

    private companion object {
        /** Grep tag for on-device diagnostics: `adb logcat | grep UserShader`. */
        const val TAG = "UserShader"
        const val HIGH_PRECISION = true
    }
}
