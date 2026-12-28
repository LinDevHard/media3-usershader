@file:OptIn(UnstableApi::class)

package com.rinwave.media3.usershader.internal.runtime

import android.opengl.GLES20
import android.opengl.GLES30
import android.opengl.GLES31
import androidx.annotation.OptIn
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import com.rinwave.media3.usershader.DynamicShaderParameters
import com.rinwave.media3.usershader.ShaderDocument
import com.rinwave.media3.usershader.UserShaderException
import com.rinwave.media3.usershader.internal.gl.ShaderTextureFormats
import com.rinwave.media3.usershader.internal.glsl.ShaderBindings
import com.rinwave.media3.usershader.internal.glsl.ShaderPreamble
import com.rinwave.media3.usershader.internal.graph.PlannedPass
import com.rinwave.media3.usershader.internal.graph.ShaderGraphPlanner
import com.rinwave.media3.usershader.internal.graph.ShaderStages
import com.rinwave.media3.usershader.internal.graph.groupCount
import com.rinwave.media3.usershader.internal.parser.UserShaderPass
import com.rinwave.media3.usershader.internal.parser.scalarType
import com.rinwave.media3.usershader.internal.profiling.HostPassProfiler
import com.rinwave.media3.usershader.internal.profiling.ShaderTrace
import com.rinwave.media3.usershader.internal.profiling.TimingCycle
import com.rinwave.media3.usershader.internal.profiling.measure
import com.rinwave.media3.usershader.internal.profiling.section
import kotlin.random.Random

/** Draws the passes of one graph. All bindings are resolved here once, so a frame only repeats the calls. */
internal class GraphExecutor(
    private val graph: CompiledGraph,
    private val storage: GraphStorage,
    private val document: ShaderDocument,
    /** Gets the ID of its texture before each frame. */
    private val input: TexRef,
    /** For the `target_size` uniform. */
    private val targetSize: Size,
    private val parameters: DynamicShaderParameters,
    private val paramValues: Map<String, Float>,
    /** One per pass, or none. */
    private val hosts: List<HostPassProfiler>,
    private val trace: ShaderTrace?,
) {
    /** The last pass draws into the framebuffer of Media3, so nothing is left to present. */
    val direct: Boolean get() = graph.direct
    private val plan = graph.plan
    private val bufferNames = document.buffers.map { it.name }.toSet()
    private val storageNames = document.textures.filter { it.storage }.map { it.name }.toSet()
    private val current = storage.luts.toMutableMap()
    private var frameValues: Map<String, Float> = emptyMap()
    private var frameIndex = 0
    private var framebuffer = 0
    private val draws: Array<() -> Unit> = prepareDraws()

    /** Holds the finished frame, unless the graph draws directly. */
    val presented: TexRef = current[plan.presentSlot] ?: current.getValue(MAIN)

    init {
        GlUtil.checkGlError()
    }

    /** [framebuffer] is the one of Media3, for a direct graph. */
    fun draw(framebuffer: Int, frameIndex: Int, timing: TimingCycle?) {
        this.framebuffer = framebuffer
        this.frameIndex = frameIndex
        val buffers = storage.buffers
        for (i in buffers.indices) {
            val buffer = buffers[i]
            GLES30.glBindBufferBase(buffer.target, buffer.binding, buffer.id)
        }
        frameValues = parameters.snapshot
        for (i in draws.indices) if (timing == null) draws[i]() else timing.pass(i, draws[i])
    }

    /**
     * Resolve each SAVE version once. Only the input texture ID changes between frames.
     * Each draw captures its own references before a subsequent SAVE replaces a name.
     */
    private fun prepareDraws(): Array<() -> Unit> {
        current[MAIN] = input
        return Array(graph.programs.size) { index ->
            val step = plan.passes[index]
            if (step.stage == ShaderStages.POST) current.putIfAbsent(ShaderStages.POST, current.getValue(MAIN))
            val second = storage.seconds[index]
            val target = storage.targets.getOrNull(index)?.let { if (second == null) it else storage.pair(it, second) }
            val host = hosts.getOrNull(index)
            val raw = preparePass(step, graph.programs[index], target, current, host)
            val draw = host?.wrap(raw) ?: raw
            val saved = ShaderGraphPlanner.canonicalStage(step.pass.save, step.stage)
            if (target != null) current[saved] = TexRef(target.texId, target.width, target.height)
            if (second != null) {
                val name = ShaderGraphPlanner.canonicalStage(checkNotNull(step.second).save, step.stage)
                current[name] = TexRef(second.texId, second.width, second.height)
            }
            if (trace == null) draw else {
                val label = ShaderTrace.passName(index, graph.programs[index] is PassProgram.Compute, step.pass.desc)
                val traced: () -> Unit = { trace.section(label) { draw() } }
                traced
            }
        }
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
        setVec2IfActive(id, ShaderPreamble.UNIFORM_INPUT_SIZE, input.width.toFloat(), input.height.toFloat())
        setVec2IfActive(
            id, ShaderPreamble.UNIFORM_TARGET_SIZE,
            targetSize.width.toFloat(), targetSize.height.toFloat(),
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
                    GlUtil.focusFramebufferUsingCurrentContext(target?.fbo ?: framebuffer, step.outWidth, step.outHeight)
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
            val ref = if (name in storageNames) storage.images.getValue(name) else resolveBind(step, bind, current)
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

    private companion object {
        const val MAIN = "MAIN"
    }
}
