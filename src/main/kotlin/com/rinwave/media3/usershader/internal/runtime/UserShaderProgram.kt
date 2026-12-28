@file:OptIn(UnstableApi::class)

package com.rinwave.media3.usershader.internal.runtime

import android.opengl.GLES20
import android.opengl.GLES30
import android.opengl.GLES31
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
import com.rinwave.media3.usershader.OptimizationRefusal
import com.rinwave.media3.usershader.RuntimeShaderPass
import com.rinwave.media3.usershader.ShaderDiagnostics
import com.rinwave.media3.usershader.ShaderDocument
import com.rinwave.media3.usershader.ShaderFrameCounts
import com.rinwave.media3.usershader.ShaderGraphRuntimeStats
import com.rinwave.media3.usershader.ShaderOptimization
import com.rinwave.media3.usershader.ShaderProgramCache
import com.rinwave.media3.usershader.ShaderScaler
import com.rinwave.media3.usershader.ShaderTimingSamples
import com.rinwave.media3.usershader.UserShaderException
import com.rinwave.media3.usershader.internal.gl.FragmentProgram
import com.rinwave.media3.usershader.internal.gl.ResourceScope
import com.rinwave.media3.usershader.internal.gl.ShaderTextureFormats
import com.rinwave.media3.usershader.internal.gl.StageSource
import com.rinwave.media3.usershader.internal.gl.checkContextAlive
import com.rinwave.media3.usershader.internal.gl.loadOrCompile
import com.rinwave.media3.usershader.internal.gl.proveContextAlive
import com.rinwave.media3.usershader.internal.gl.stages
import com.rinwave.media3.usershader.internal.glsl.BufferLayout
import com.rinwave.media3.usershader.internal.glsl.ShaderBindings
import com.rinwave.media3.usershader.internal.glsl.ShaderPreamble
import com.rinwave.media3.usershader.internal.graph.GraphPlan
import com.rinwave.media3.usershader.internal.graph.OnRefused
import com.rinwave.media3.usershader.internal.graph.PlannedPass
import com.rinwave.media3.usershader.internal.graph.RuntimeCapabilities
import com.rinwave.media3.usershader.internal.graph.ShaderGraphPlanner
import com.rinwave.media3.usershader.internal.graph.ShaderStages
import com.rinwave.media3.usershader.internal.graph.TargetLayout
import com.rinwave.media3.usershader.internal.graph.TextureLimits
import com.rinwave.media3.usershader.internal.graph.boundNames
import com.rinwave.media3.usershader.internal.graph.canRenderDirectly
import com.rinwave.media3.usershader.internal.graph.estimateMemory
import com.rinwave.media3.usershader.internal.graph.estimateTraffic
import com.rinwave.media3.usershader.internal.graph.groupCount
import com.rinwave.media3.usershader.internal.graph.prepareGraph
import com.rinwave.media3.usershader.internal.graph.targetLayout
import com.rinwave.media3.usershader.internal.optimization.LoweredPass
import com.rinwave.media3.usershader.internal.optimization.LoweredSource
import com.rinwave.media3.usershader.internal.optimization.split
import com.rinwave.media3.usershader.internal.parser.ComputeLayout
import com.rinwave.media3.usershader.internal.parser.ShaderTexture
import com.rinwave.media3.usershader.internal.parser.UserShaderPass
import com.rinwave.media3.usershader.internal.parser.scalarType
import com.rinwave.media3.usershader.internal.profiling.FramePipeline
import com.rinwave.media3.usershader.internal.profiling.GraphTimer
import com.rinwave.media3.usershader.internal.profiling.HostPassProfiler
import com.rinwave.media3.usershader.internal.profiling.ShaderTrace
import com.rinwave.media3.usershader.internal.profiling.TimingCycle
import com.rinwave.media3.usershader.internal.profiling.measure
import com.rinwave.media3.usershader.internal.profiling.section
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.random.Random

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
    private val trace: ShaderTrace? = if (diagnostics.tracingEnabled) ShaderTrace() else null,
    private val onConfigured: (ShaderGraphRuntimeStats) -> Unit = {},
) : BaseGlShaderProgram(HIGH_PRECISION, outputBufferCount) {

    private class TexRef(
        var texId: Int,
        val width: Int,
        val height: Int,
        val target: Int = GLES30.GL_TEXTURE_2D,
    )
    private data class Target(val texId: Int, val fbo: Int, val width: Int, val height: Int)

    /** A compiled pass: an ordinary fragment program or a compute program. */
    private sealed interface PassProgram {
        class Fragment(val program: FragmentProgram) : PassProgram
        class Compute(val programId: Int, val layout: ComputeLayout, val lowered: Lazy<LoweredSource>?) : PassProgram
    }

    private data class BoundBuffer(val target: Int, val binding: Int, val id: Int)

    private val graphResources = ResourceScope()
    private val presenterResources = ResourceScope()

    private var plan: GraphPlan = GraphPlan(emptyList(), 0, 0, emptyList())
    private val outputFbo = IntArray(1)
    private lateinit var input: TexRef
    private lateinit var presented: TexRef
    private var frameValues: Map<String, Float> = emptyMap()
    private var draws: Array<() -> Unit> = emptyArray()
    private var storageImages: Map<String, TexRef> = emptyMap()
    private var bufferObjects: List<BoundBuffer> = emptyList()
    private val bufferNames = document.buffers.map { it.name }.toSet()
    private val storageNames = document.textures.filter { it.storage }.map { it.name }.toSet()
    private var splitLocation = -1
    private lateinit var presentProgram: FragmentProgram

    private var inputWidth = 0
    private var inputHeight = 0
    private var targetWidth = 0
    private var targetHeight = 0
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
    private var direct = false
    /** No frame of this graph has been drawn yet. */
    private var unproven = true

    override fun configure(inputWidth: Int, inputHeight: Int): Size = trace.section("UserShader.configure") {
        diagnostics.graph = null
        trace?.release()
        resetPacing()
        this.inputWidth = inputWidth
        this.inputHeight = inputHeight
        val target = resolveTargetSize(inputWidth, inputHeight, targetSize)
        targetWidth = target.width
        targetHeight = target.height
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
        input = TexRef(0, inputWidth, inputHeight)
        presented = input
        try {
            val caps = RuntimeCapabilities.probe()
            plan = ShaderGraphPlanner.plan(
                document,
                inputWidth,
                inputHeight,
                targetWidth,
                targetHeight,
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
            val bound = prepared.bound
            val refusals = prepared.refusals.toMutableList()
            val separate = prepared.separate.toMutableList()
            val packedSeparate = prepared.packedSeparate.toMutableList()
            fun refuse(optimization: ShaderOptimization, into: MutableList<OptimizationRefusal> = refusals): OnRefused =
                { step, reason -> into += OptimizationRefusal(optimization, step?.pass?.desc, reason) }
            plan = prepared.plan
            var unpacked = prepared.unpacked
            var layout: TargetLayout
            if (diagnostics.narrowTargetsEnabled && !caps.narrowTargets) {
                refuse(ShaderOptimization.NARROW_TARGETS)(null, "the GPU cannot render to R16F and RG16F textures")
            }
            var programs: List<PassProgram>
            val compiled = mutableMapOf<Pair<PlannedPass, Boolean>, PassProgram>()
            while (true) {
                direct = rendersDirectly(plan)
                layout = plan.targetLayout(document, narrowing, direct)
                diagnostics.checkBudget(plan.estimateMemory(layout.slots, document, bound, direct, layout.channels))
                try {
                    programs = plan.passes.mapIndexed { index, planned ->
                        val isFinal = direct && index == plan.passes.lastIndex
                        compiled.getOrPut(planned to isFinal) { compile(planned, caps, isFinal) }
                    }
                    break
                } catch (rejected: MergeRejectedException) {
                    Log.i(TAG, "'${rejected.step.pass.desc}' stays separate: ${rejected.cause?.message}")
                    refuse(ShaderOptimization.PASS_MERGING, if (unpacked != null) packedSeparate else separate)(
                        rejected.step, "the driver rejected the merged pass: ${rejected.cause?.message}",
                    )
                    plan = plan.split(rejected.step)
                } catch (rejected: UserShaderException) {
                    plan = unpacked ?: throw rejected
                    unpacked = null
                    refuse(ShaderOptimization.LUMA_PACKING)(null, "the driver rejected the packed graph: ${rejected.message}")
                    Log.i(TAG, "luma stays unpacked: ${rejected.message}")
                }
            }
            val allocated = mutableMapOf<Int, Target>()
            fun target(write: Int, pass: PlannedPass) =
                allocated.getOrPut(layout.slots[write]) { createFp16Target(pass.outWidth, pass.outHeight, layout.channels[write]) }
            val targets = List(programs.size - if (direct) 1 else 0) { index -> target(index, plan.passes[index]) }
            val seconds = targets.indices.filter { plan.passes[it].second != null }
                .associateWith { target(programs.size + it, plan.passes[it]) }
            val lutTextures = uploadLutTextures()
            storageImages = createStorageImages()
            bufferObjects = createBuffers()
            prepareDraws(programs, targets, seconds, lutTextures)
            val eachPass = diagnostics.passProfilingEnabled
            if (diagnostics.profilingEnabled || eachPass || pipeline != null || pacing is FramePacing.Adaptive) {
                timer = GraphTimer.create(diagnostics, hasCompute = plan.passes.any { it.pass.compute != null }, pacer = pacer)
                timing = timer?.let {
                    TimingCycle(it, if (eachPass) plan.passes.size else 0,
                        present = pipeline != null && !direct, pipeline = pipeline != null)
                }
                diagnostics.gpuTimingMethod = timer?.method
                if (eachPass && timer != null) diagnostics.startPasses(runtimePasses())
            }
            degraded = false
            degradedReason = null
            diagnostics.lumaPackingActive = unpacked != null
            diagnostics.mergedPassCount = plan.passes.sumOf { (it.parts.size - 1).coerceAtLeast(0) }
            diagnostics.narrowTargetCount = layout.narrowCount(targets.indices + seconds.keys.map { programs.size + it })
            diagnostics.traffic = plan.estimateTraffic(direct, layout.channels)
            diagnostics.refusals += refusals + if (unpacked != null) packedSeparate else separate
            diagnostics.loweredPasses = loweredPasses(programs)
        } catch (e: GlUtil.GlException) {
            degradeToPassthrough(e)
        } catch (e: UserShaderException) {
            degradeToPassthrough(e)
        }

        if (!direct) configurePresenter()
        diagnostics.directRenderingActive = direct
        reportConfiguration(inputWidth, inputHeight)
    }

    /** The driver accepts the passes of [step] one by one, but maybe not together. */
    private class MergeRejectedException(val step: PlannedPass, cause: UserShaderException) : Exception(cause)

    private fun compile(step: PlannedPass, caps: RuntimeCapabilities, isFinal: Boolean): PassProgram {
        val stages = step.stages(document, caps, paramValues, isFinal = isFinal, precision = precision)
        val compute = step.pass.compute
        if (compute != null) {
            val id = try {
                program(stages)
            } catch (failure: UserShaderException) {
                throw UserShaderException("compute pass '${step.pass.desc}': ${failure.message}", failure)
            }
            return PassProgram.Compute(graphResources.own(id) { GLES31.glDeleteProgram(it) }, compute, stages.single().lowered)
        }
        return try {
            PassProgram.Fragment(FragmentProgram(program(stages), graphResources))
        } catch (failure: UserShaderException) {
            throw if (step.parts.isEmpty()) failure else MergeRejectedException(step, failure)
        }
    }

    /** On demand, because a graph from the cache has not looked at the source yet. */
    private fun loweredPasses(programs: List<PassProgram>): Lazy<List<LoweredPass>> {
        if (precision == ComputePrecision.HIGH) return lazyOf(emptyList())
        val sources = plan.passes.zip(programs).mapNotNull { (step, program) ->
            (program as? PassProgram.Compute)?.lowered?.let { step.pass.desc to it }
        }
        return lazy { sources.map { (name, source) -> source.value.let { LoweredPass(name, it.precision, it.refusal) } } }
    }

    private fun program(stages: List<StageSource>): Int =
        loadOrCompile(stages, programCache(), onLookup = diagnostics::countProgram)

    private fun configurePresenter() {
        val stages = listOf(
            StageSource(GLES20.GL_VERTEX_SHADER, ShaderPreamble.VERTEX_SHADER),
            StageSource(GLES20.GL_FRAGMENT_SHADER, if (comparison == null) PRESENT_FRAGMENT else COMPARE_FRAGMENT),
        )
        presentProgram = FragmentProgram(program(stages), presenterResources)
        if (degraded) presented = input
        GLES20.glUseProgram(presentProgram.id)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(presentProgram.id, PRESENT_SAMPLER), 0)
        if (comparison != null) {
            GLES20.glUniform1i(GLES20.glGetUniformLocation(presentProgram.id, "uOriginal"), 1)
            splitLocation = GLES20.glGetUniformLocation(presentProgram.id, "uSplit")
        }
        setVec2IfActive(
            presentProgram.id, PRESENT_OFFSET,
            if (degraded) 0f else plan.offsetX,
            if (degraded) 0f else plan.offsetY,
        )
    }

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
        direct = false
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
            for (i in bufferObjects.indices) {
                val buffer = bufferObjects[i]
                GLES30.glBindBufferBase(buffer.target, buffer.binding, buffer.id)
            }
            frameValues = parameters.snapshot
            val timing = timing
            for (i in draws.indices) if (timing == null) draws[i]() else timing.pass(i, draws[i])
            if (!direct) {
                timing?.beginPresent()
                if (flow != null) presentStart = System.nanoTime()
                trace.section("UserShader.present") {
                    GlUtil.focusFramebufferUsingCurrentContext(outputFbo[0], presented.width, presented.height)
                    GLES20.glUseProgram(presentProgram.id)
                    if (comparison != null) {
                        val split = comparison()
                        GLES20.glUniform1f(splitLocation, if (split.isFinite()) split.coerceIn(0f, 1f) else 0.5f)
                        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
                        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, inputTexId)
                    }
                    GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
                    GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, presented.texId)
                    presentProgram.draw()
                }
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
        flow?.submitted(queuedAt, start, presentStart, presentEnd, System.nanoTime(), outputFbo[0], direct)
    }

    /**
     * Resolve each SAVE version once. Only the input texture ID changes between frames.
     * Each draw captures its own references before a subsequent SAVE replaces a name.
     */
    private fun prepareDraws(
        programs: List<PassProgram>,
        targets: List<Target>,
        seconds: Map<Int, Target>,
        luts: Map<String, TexRef>,
    ) {
        val current = luts.toMutableMap()
        current[MAIN] = input
        val hosts = if (diagnostics.hostProfilingEnabled) runtimePasses().map { HostPassProfiler(it) } else emptyList()
        diagnostics.hostPasses = hosts
        draws = Array(programs.size) { index ->
            val step = plan.passes[index]
            if (step.stage == ShaderStages.POST) current.putIfAbsent(ShaderStages.POST, current.getValue(MAIN))
            val second = seconds[index]
            val target = targets.getOrNull(index)?.let { if (second == null) it else pair(it, second) }
            val host = hosts.getOrNull(index)
            val raw = preparePass(step, programs[index], target, current, host)
            val draw = host?.wrap(raw) ?: raw
            val saved = ShaderGraphPlanner.canonicalStage(step.pass.save, step.stage)
            if (target != null) current[saved] = TexRef(target.texId, target.width, target.height)
            if (second != null) {
                val name = ShaderGraphPlanner.canonicalStage(checkNotNull(step.second).save, step.stage)
                current[name] = TexRef(second.texId, second.width, second.height)
            }
            if (trace == null) draw else {
                val label = ShaderTrace.passName(index, programs[index] is PassProgram.Compute, step.pass.desc)
                val traced: () -> Unit = { trace.section(label) { draw() } }
                traced
            }
        }
        presented = current[plan.presentSlot] ?: current.getValue(MAIN)
        GlUtil.checkGlError()
    }

    /** [first] with a framebuffer that also writes [second]. */
    private fun pair(first: Target, second: Target): Target {
        val fbo = IntArray(1)
        GLES30.glGenFramebuffers(1, fbo, 0)
        graphResources.own(fbo[0]) { GLES30.glDeleteFramebuffers(1, intArrayOf(it), 0) }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo[0])
        val points = intArrayOf(GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_COLOR_ATTACHMENT0 + 1)
        for ((point, target) in points.zip(listOf(first, second))) {
            GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, point, GLES30.GL_TEXTURE_2D, target.texId, 0)
        }
        GLES30.glDrawBuffers(2, points, 0)
        val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        if (status != GLES30.GL_FRAMEBUFFER_COMPLETE) throw GlUtil.GlException("two FP16 targets are incomplete (status=$status)")
        return first.copy(fbo = fbo[0])
    }

    private fun prepareParameters(id: Int, pass: UserShaderPass): Array<() -> Unit> {
        val uploads = mutableListOf<() -> Unit>()
        for (param in pass.parameters ?: document.params) {
            val name = param.name
            if (name !in parameters.names || name in pass.parameterValues) continue
            val location = GLES20.glGetUniformLocation(id, name)
            if (location < 0) continue
            val initial = paramValues[name]
            val type = param.scalarType
            uploads.add {
                val value = param.effective(frameValues[name] ?: initial)
                when (type) {
                    "int" -> GLES20.glUniform1i(location, value.toInt())
                    "uint" -> GLES30.glUniform1ui(location, value.toUInt().toInt())
                    else -> GLES20.glUniform1f(location, value)
                }
            }
        }
        return uploads.toTypedArray()
    }

    private fun preparePass(
        step: PlannedPass,
        program: PassProgram,
        target: Target?,
        current: Map<String, TexRef>,
        host: HostPassProfiler?,
    ): () -> Unit {
        val id = when (program) {
            is PassProgram.Fragment -> program.program.id
            is PassProgram.Compute -> program.programId
        }
        GLES20.glUseProgram(id)
        val dynamic = prepareParameters(id, step.pass)
        var applied: Map<String, Float>? = null
        val bindings = prepareBindings(id, step, current)
        val frame = GLES20.glGetUniformLocation(id, ShaderPreamble.UNIFORM_FRAME)
        val random = GLES20.glGetUniformLocation(id, ShaderPreamble.UNIFORM_RANDOM)
        setVec2IfActive(id, ShaderPreamble.UNIFORM_INPUT_SIZE, inputWidth.toFloat(), inputHeight.toFloat())
        setVec2IfActive(
            id, ShaderPreamble.UNIFORM_TARGET_SIZE,
            targetSizeUniformWidth().toFloat(), targetSizeUniformHeight().toFloat(),
        )
        setVec2IfActive(id, ShaderPreamble.UNIFORM_TEX_OFFSET, 0f, 0f)
        return {
            GLES20.glUseProgram(id)
            if (applied !== frameValues) {
                for (upload in dynamic) upload()
                applied = frameValues
            }
            for (bind in bindings) bind()
            if (frame >= 0) GLES20.glUniform1i(frame, frameIndex)
            if (random >= 0) GLES20.glUniform1f(random, Random.nextFloat())
            when (program) {
                is PassProgram.Fragment -> {
                    GlUtil.focusFramebufferUsingCurrentContext(target?.fbo ?: outputFbo[0], step.outWidth, step.outHeight)
                    program.program.draw()
                }
                is PassProgram.Compute -> runComputePass(program, checkNotNull(target), host)
            }
        }
    }

    /** Uniform values persist on the linked program. Texture/image bindings are shared GL state. */
    private fun prepareBindings(id: Int, step: PlannedPass, current: Map<String, TexRef>): Array<() -> Unit> {
        val bindings = mutableListOf<() -> Unit>()
        var nextUnit = 0
        for (bind in step.pass.binds.distinct()) {
            val name = ShaderGraphPlanner.canonicalStage(bind, step.stage)
            if (name in bufferNames) continue
            val ref = if (name in storageNames) storageImages.getValue(name) else resolveBind(step, bind, current)
            if (name in storageNames) {
                bindings.add(storageBinding(step, name, ref))
            } else {
                val location = GLES20.glGetUniformLocation(id, ShaderPreamble.samplerUniform(bind))
                if (location >= 0) {
                    val unit = nextUnit++
                    GLES20.glUniform1i(location, unit)
                    bindings.add {
                        GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + unit)
                        GLES20.glBindTexture(ref.target, ref.texId)
                    }
                }
            }
            setVec2IfActive(id, ShaderPreamble.sizeUniform(bind), ref.width.toFloat(), ref.height.toFloat())
            setVec2IfActive(id, ShaderPreamble.pointUniform(bind), 1f / ref.width, 1f / ref.height)
        }
        return bindings.toTypedArray()
    }

    private fun runComputePass(program: PassProgram.Compute, target: Target, host: HostPassProfiler?) {
        GLES31.glBindImageTexture(
            0, target.texId, 0, false, 0, GLES31.GL_WRITE_ONLY, GLES30.GL_RGBA16F,
        )
        val groupsX = groupCount(target.width, program.layout.blockWidth)
        val groupsY = groupCount(target.height, program.layout.blockHeight)
        host.measure(HostPassProfiler.Call.DISPATCH) {
            trace.section("UserShader.dispatch") { GLES31.glDispatchCompute(groupsX, groupsY, 1) }
        }
        // The written image is sampled by the next pass (or presented).
        host.measure(HostPassProfiler.Call.BARRIER) {
            trace.section("UserShader.memoryBarrier") {
                GLES31.glMemoryBarrier(
                    GLES31.GL_TEXTURE_FETCH_BARRIER_BIT or
                        GLES31.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT or
                        GLES31.GL_FRAMEBUFFER_BARRIER_BIT or GLES31.GL_SHADER_STORAGE_BARRIER_BIT,
                )
            }
        }
        // Adreno resets the GPU when one submission takes about 2 s. A flush per pass keeps
        // the passes of a heavy graph in separate submissions.
        host.measure(HostPassProfiler.Call.FLUSH) {
            trace.section("UserShader.glFlush") { GLES31.glFlush() }
        }
        GLES31.glActiveTexture(GLES31.GL_TEXTURE0)
        GlUtil.checkGlError()
    }

    /** Binds a `//!TEXTURE … STORAGE` image with the access mode its body uses. */
    private fun storageBinding(planned: PlannedPass, name: String, ref: TexRef): () -> Unit {
        val access = when (ShaderBindings.imageAccess(planned.pass.body, name)) {
            ShaderBindings.ImageAccess.READ -> GLES31.GL_READ_ONLY
            ShaderBindings.ImageAccess.WRITE -> GLES31.GL_WRITE_ONLY
            ShaderBindings.ImageAccess.READ_WRITE -> GLES31.GL_READ_WRITE
        }
        val unit = ShaderBindings.imageUnit(document, name)
        val format = storageFormat(name)
        return { GLES31.glBindImageTexture(unit, ref.texId, 0, false, 0, access, format) }
    }

    /** GL internal format of a storage image, mirroring the preamble's layout qualifier. */
    private fun storageFormat(name: String): Int {
        val texture = document.textures.first { it.name == name }
        return checkNotNull(ShaderTextureFormats.parse(texture.format)).internalFormat
    }

    private fun resolveBind(planned: PlannedPass, bind: String, current: Map<String, TexRef>): TexRef =
        current[ShaderGraphPlanner.canonicalStage(bind, planned.stage)]
            ?: throw UserShaderException("'${planned.pass.desc}' binds a missing texture '$bind'")

    private fun setVec2IfActive(programId: Int, name: String, x: Float, y: Float) {
        val location = GLES20.glGetUniformLocation(programId, name)
        if (location >= 0) GLES20.glUniform2f(location, x, y)
    }

    // `target_size` is the real target when the caller knows it; otherwise the
    // assumed 4× gate would be a made-up size, so report what the graph produces.
    private fun targetSizeUniformWidth(): Int = if (targetSize != null) targetWidth else plan.outputWidth
    private fun targetSizeUniformHeight(): Int = if (targetSize != null) targetHeight else plan.outputHeight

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
        draws = emptyArray()
        diagnostics.hostPasses = emptyList()
        storageImages = emptyMap()
        bufferObjects = emptyList()
    }

    /** Uploads the `//!TEXTURE` blocks referenced by the planned passes as static LUTs. */
    private fun uploadLutTextures(): Map<String, TexRef> {
        val bound = plan.boundNames()
        return document.textures
            .filter { !it.storage && it.name in bound }
            .associate { it.name to uploadLut(it) }
    }

    /** Creates the bound `//!TEXTURE … STORAGE` images (persist across frames). */
    private fun createStorageImages(): Map<String, TexRef> {
        val bound = plan.boundNames()
        return document.textures.filter { it.storage && it.name in bound }.associate { texture ->
            val format = ShaderTextureFormats.validate(texture)
            val height = texture.height ?: 1
            val tex = IntArray(1)
            GLES30.glGenTextures(1, tex, 0)
            graphResources.own(tex[0]) { GLES30.glDeleteTextures(1, intArrayOf(it), 0) }
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex[0])
            GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, format.internalFormat, texture.width, height)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
            GlUtil.checkGlError()
            texture.name to TexRef(tex[0], texture.width, height)
        }
    }

    /** Allocates `//!BUFFER` blocks with their initial data, or zeroed, bound to their layout points. */
    private fun createBuffers(): List<BoundBuffer> {
        val bound = plan.boundNames()
        return document.buffers.filter { it.name in bound }.map { buffer ->
            val size = BufferLayout.sizeOf(buffer)
            val target = if (buffer.storage) GLES31.GL_SHADER_STORAGE_BUFFER else GLES30.GL_UNIFORM_BUFFER
            val binding = if (buffer.storage) {
                ShaderBindings.ssboBinding(document, buffer.name)
            } else {
                ShaderBindings.uboBinding(document, buffer.name)
            }
            val id = IntArray(1)
            GLES30.glGenBuffers(1, id, 0)
            graphResources.own(id[0]) { GLES30.glDeleteBuffers(1, intArrayOf(it), 0) }
            GLES30.glBindBuffer(target, id[0])
            val contents = ByteBuffer.allocateDirect(size)
            buffer.data?.let { contents.put(it).position(0) }
            GLES30.glBufferData(target, size, contents, GLES30.GL_DYNAMIC_COPY)
            GlUtil.checkGlError()
            BoundBuffer(target, binding, id[0])
        }
    }

    private fun uploadLut(texture: ShaderTexture): TexRef {
        val format = ShaderTextureFormats.validate(texture)
        val data = checkNotNull(texture.data)
        val height = texture.height ?: 1
        val buffer = ByteBuffer.allocateDirect(data.size).order(ByteOrder.nativeOrder())
        buffer.put(data).position(0)

        val target = if (texture.isVolume) GLES30.GL_TEXTURE_3D else GLES30.GL_TEXTURE_2D
        val tex = IntArray(1)
        GLES30.glGenTextures(1, tex, 0)
        graphResources.own(tex[0]) { GLES30.glDeleteTextures(1, intArrayOf(it), 0) }
        GLES30.glBindTexture(target, tex[0])
        // Texel rows are tightly packed regardless of format width.
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        val depth = texture.depth
        if (depth == null) {
            GLES30.glTexImage2D(
                target, 0, format.internalFormat, texture.width, height, 0,
                format.format, format.type, buffer,
            )
        } else {
            GLES30.glTexImage3D(
                target, 0, format.internalFormat, texture.width, height, depth, 0,
                format.format, format.type, buffer,
            )
        }
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, DEFAULT_UNPACK_ALIGNMENT)
        val filter = if (texture.filterLinear) GLES30.GL_LINEAR else GLES30.GL_NEAREST
        GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_MIN_FILTER, filter)
        GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_MAG_FILTER, filter)
        val wrap = ShaderTextureFormats.wrapMode(texture.border)
        GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_WRAP_S, wrap)
        GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_WRAP_T, wrap)
        if (texture.isVolume) GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_WRAP_R, wrap)
        GlUtil.checkGlError()
        return TexRef(tex[0], texture.width, height, target)
    }

    private fun createFp16Target(width: Int, height: Int, channels: Int): Target {
        val texture = IntArray(1)
        GLES30.glGenTextures(1, texture, 0)
        graphResources.own(texture[0]) { GLES30.glDeleteTextures(1, intArrayOf(it), 0) }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture[0])
        // Immutable storage: image load/store (compute out_image) requires it.
        val format = when (channels) {
            1 -> GLES30.GL_R16F
            2 -> GLES30.GL_RG16F
            else -> GLES30.GL_RGBA16F
        }
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, format, width, height)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        val fbo = IntArray(1)
        GLES30.glGenFramebuffers(1, fbo, 0)
        graphResources.own(fbo[0]) { GLES30.glDeleteFramebuffers(1, intArrayOf(it), 0) }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo[0])
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, texture[0], 0,
        )
        val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        if (status != GLES30.GL_FRAMEBUFFER_COMPLETE) {
            throw GlUtil.GlException(
                "FP16 FBO with $channels channels is incomplete (status=$status)",
            )
        }
        return Target(texture[0], fbo[0], width, height)
    }

    private companion object {
        /** Grep tag for on-device diagnostics: `adb logcat | grep UserShader`. */
        const val TAG = "UserShader"
        const val HIGH_PRECISION = true
        const val MAIN = "MAIN"
        const val PRESENT_SAMPLER = "uTex"
        const val PRESENT_OFFSET = "uOffset"

        const val DEFAULT_UNPACK_ALIGNMENT = 4

        /**
         * Undoes `//!OFFSET`, given in pixels, with a bicubic filter. A bilinear read half a pixel
         * away averages neighbours and blurs the picture. The two middle weights of each axis are
         * positive, so one bilinear read covers both and nine reads cover the 4x4 texels.
         *
         * Without a shift the frame has the size of the output, so its pixels are fetched. A filtered
         * read at their centres mixes in the neighbours on Adreno 730.
         */
        const val PRESENT_SAMPLE = """
uniform sampler2D uTex;
uniform vec2 uOffset;
vec3 presented(vec2 uv) {
  if (uOffset == vec2(0.0)) return texelFetch(uTex, ivec2(gl_FragCoord.xy), 0).rgb;
  vec2 size = vec2(textureSize(uTex, 0));
  vec2 texel = floor(uv * size) + floor(uOffset) + 0.5;
  vec2 t = fract(uOffset);
  vec2 before = -0.75 * t * (1.0 - t) * (1.0 - t);
  vec2 first = (1.25 * t - 2.25) * t * t + 1.0;
  vec2 after = -0.75 * t * t * (1.0 - t);
  vec2 middle = 1.0 - before - after;
  vec2 a = (texel - 1.0) / size;
  vec2 b = (texel + (middle - first) / middle) / size;
  vec2 c = (texel + 2.0) / size;
  return
    before.y * (before.x * texture(uTex, a).rgb + middle.x * texture(uTex, vec2(b.x, a.y)).rgb +
      after.x * texture(uTex, vec2(c.x, a.y)).rgb) +
    middle.y * (before.x * texture(uTex, vec2(a.x, b.y)).rgb + middle.x * texture(uTex, b).rgb +
      after.x * texture(uTex, vec2(c.x, b.y)).rgb) +
    after.y * (before.x * texture(uTex, vec2(a.x, c.y)).rgb + middle.x * texture(uTex, vec2(b.x, c.y)).rgb +
      after.x * texture(uTex, c).rgb);
}
"""

        const val COMPARE_FRAGMENT = """#version 300 es
precision highp float;
$PRESENT_SAMPLE
uniform sampler2D uOriginal;
uniform float uSplit;
in vec2 v_texcoord;
out vec4 frag_out;
void main() {
  vec3 original = texture(uOriginal, v_texcoord).rgb;
  vec3 processed = presented(v_texcoord);
  frag_out = vec4(mix(original, processed, step(uSplit, v_texcoord.x)), 1.0);
}
"""

        const val PRESENT_FRAGMENT = """#version 300 es
precision highp float;
$PRESENT_SAMPLE
in vec2 v_texcoord;
out vec4 frag_out;
void main() {
  frag_out = vec4(presented(v_texcoord), 1.0);
}
"""
    }
}
