@file:OptIn(UnstableApi::class)

package com.rinwave.media3.usershader.internal.adaptive

import android.opengl.GLES30.*
import android.os.Build
import androidx.annotation.OptIn
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import com.rinwave.media3.usershader.GpuContextLostException
import com.rinwave.media3.usershader.ShaderDiagnostics
import com.rinwave.media3.usershader.ShaderGraphRuntimeStats
import com.rinwave.media3.usershader.UserShaderException
import com.rinwave.media3.usershader.internal.gl.OffscreenEgl
import com.rinwave.media3.usershader.internal.runtime.UserShaderProgram

/** What compiled programs and measured times depend on. Null without a usable context. */
internal val measuredDriver: String? by lazy {
    val egl = OffscreenEgl.create() ?: return@lazy null
    try {
        if (egl.makeCurrent()) driverIdentity() else null
    } finally {
        egl.destroy()
    }
}

/** Reads the current context. */
internal fun driverIdentity(): String = listOf(GL_VENDOR, GL_RENDERER, GL_VERSION)
    .joinToString("\n", postfix = "\n${Build.FINGERPRINT}") { glGetString(it).orEmpty() }

/**
 * Draws a few frames in a GL context of its own, which may be called on Media3's GL thread: the
 * caller's context is current again afterwards. [program] creates the program to measure from
 * the diagnostics and the callback it gets. The result is the time of the slowest of [inputs].
 */
internal fun measureShader(
    input: Size,
    program: (ShaderDiagnostics, (ShaderGraphRuntimeStats) -> Unit) -> UserShaderProgram,
    inputs: () -> List<MeasuredInput> = ::sampleInputs,
    configure: ShaderDiagnostics.() -> Unit,
): Measurement {
    val egl = OffscreenEgl.create() ?: return Measurement.Unsupported("no OpenGL ES 3 context")
    try {
        if (!egl.makeCurrent()) return Measurement.Unsupported("the offscreen context cannot be used")
        return draw(input, program, inputs, ShaderDiagnostics().apply(configure).apply { profilingEnabled = true })
    } catch (e: GpuContextLostException) {
        return Measurement.Unsupported(e.message.orEmpty(), final = true)
    } catch (e: UserShaderException) {
        return Measurement.Unsupported(e.message.orEmpty())
    } catch (e: GlUtil.GlException) {
        return Measurement.Unsupported(e.message.orEmpty())
    } catch (e: VideoFrameProcessingException) {
        return Measurement.Unsupported(e.message.orEmpty(), final = e.cause is GpuContextLostException)
    } finally {
        // Also frees what a failure left behind.
        egl.destroy()
    }
}

private fun draw(
    input: Size,
    create: (ShaderDiagnostics, (ShaderGraphRuntimeStats) -> Unit) -> UserShaderProgram,
    inputs: () -> List<MeasuredInput>,
    diagnostics: ShaderDiagnostics,
): Measurement {
    lateinit var stats: ShaderGraphRuntimeStats
    val program = create(diagnostics) { stats = it }
    val output = program.configure(input.width, input.height)
    val memory = diagnostics.plannedMemory?.totalBytes ?: 0
    if (memory > diagnostics.maxGraphBytes) return Measurement.OverMemory(memory)
    stats.degradedReason?.let { return Measurement.Unsupported(it) }
    if (stats.passes.isEmpty()) return Measurement.Inactive

    val source = texture(GL_RGBA8, input)
    // Media3 gives the last pass a target of this format.
    val target = texture(GL_RGBA16F, output)
    val framebuffers = IntArray(2)
    glGenFramebuffers(2, framebuffers, 0)
    for ((framebuffer, texture) in framebuffers.zip(listOf(source, target))) {
        glBindFramebuffer(GL_FRAMEBUFFER, framebuffer)
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, texture, 0)
    }
    GlUtil.checkGlError()

    val pictures = inputs()
    fun show(picture: MeasuredInput) {
        glBindFramebuffer(GL_FRAMEBUFFER, framebuffers[0])
        glViewport(0, 0, input.width, input.height)
        picture.draw()
        glFinish()
        GlUtil.checkGlError()
    }
    var frames = 0
    fun frame(): FrameTime {
        val begin = System.nanoTime()
        glBindFramebuffer(GL_FRAMEBUFFER, framebuffers[1])
        program.drawFrame(source, frames++ * 41_667L)
        glFinish()
        val wall = System.nanoTime() - begin
        return FrameTime(program.pollGpuTimeNs(), wall)
    }

    val start = System.nanoTime()
    show(pictures.first())
    val warmUp = mutableListOf<FrameTime>()
    while (!isWarm(warmUp.size, System.nanoTime() - start)) warmUp += frame()
    fun measure(picture: MeasuredInput): List<FrameTime> {
        show(picture)
        val begin = System.nanoTime()
        val own = mutableListOf<FrameTime>()
        while (!isMeasured(own.size, System.nanoTime() - begin)) own += frame()
        return own
    }
    val times = LinkedHashMap<String, List<FrameTime>>()
    for (picture in pictures) {
        if (isHopeless(System.nanoTime() - start)) break
        times[picture.name] = measure(picture)
    }
    if (times.isEmpty()) times[pictures.first().name] = warmUp.takeLast(1)
    // The slowest picture decides, so a disturbance during its few frames must not.
    val slowest = typicalTimes(times).maxBy { (_, time) -> time }.key
    val again = if (isHopeless(System.nanoTime() - start)) emptyMap() else mapOf(slowest to measure(pictures.first { it.name == slowest }))
    val typical = typicalTimes(times, again)
    GlUtil.checkGlError()
    program.release()
    return Measurement.Timed(typical.values.max(), memory, typical)
}

private fun texture(format: Int, size: Size): Int {
    val id = IntArray(1)
    glGenTextures(1, id, 0)
    glBindTexture(GL_TEXTURE_2D, id[0])
    glTexStorage2D(GL_TEXTURE_2D, 1, format, size.width, size.height)
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
    return id[0]
}

/** [gpu] is null when no sample arrived for the frame. */
internal class FrameTime(val gpu: Long?, val wall: Long)

/** While it warms up, the GPU raises its clock. */
internal fun isWarm(frames: Int, elapsedNs: Long): Boolean = when {
    frames == 0 -> false
    isHopeless(elapsedNs) -> true
    elapsedNs >= 250_000_000 -> frames >= 4
    else -> frames >= 15
}

/** Whether one picture has been drawn often enough: eight times, or twice with a slow shader. */
internal fun isMeasured(frames: Int, elapsedNs: Long): Boolean =
    frames >= 8 || frames >= 2 && elapsedNs >= 100_000_000

/** No further picture is measured after this time. The shader is far too slow for video anyway. */
internal fun isHopeless(elapsedNs: Long): Boolean = elapsedNs >= 1_500_000_000

/**
 * The median for each picture, of two frames the shorter time. A picture that is also in [again] was measured
 * twice, and its shorter median counts. GPU and wall times are never compared with each other: the wall times
 * count for all pictures and both runs when half of the GPU samples of one run are missing.
 */
internal fun typicalTimes(
    times: Map<String, List<FrameTime>>,
    again: Map<String, List<FrameTime>> = emptyMap(),
): Map<String, Long> {
    val complete = (times.values + again.values).all { frames ->
        val samples = frames.count { it.gpu != null }
        samples > 0 && samples * 2 >= frames.size
    }
    fun median(frames: List<FrameTime>): Long =
        frames.mapNotNull { if (complete) it.gpu else it.wall }.sorted().let { it[(it.size - 1) / 2] }
    return times.mapValues { (name, frames) -> listOfNotNull(frames, again[name]).minOf(::median) }
}
