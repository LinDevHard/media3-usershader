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
 * the diagnostics and the callback it gets.
 */
internal fun measureShader(
    input: Size,
    program: (ShaderDiagnostics, (ShaderGraphRuntimeStats) -> Unit) -> UserShaderProgram,
    configure: ShaderDiagnostics.() -> Unit,
): Measurement {
    val egl = OffscreenEgl.create() ?: return Measurement.Unsupported("no OpenGL ES 3 context")
    try {
        if (!egl.makeCurrent()) return Measurement.Unsupported("the offscreen context cannot be used")
        return draw(input, program, ShaderDiagnostics().apply(configure).apply { profilingEnabled = true })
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
    diagnostics: ShaderDiagnostics,
): Measurement {
    lateinit var stats: ShaderGraphRuntimeStats
    val gpu = mutableListOf<Long>()
    diagnostics.onGraphSample = { gpu += it }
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
        glClearColor(0.3f, 0.5f, 0.8f, 1f)
        glClear(GL_COLOR_BUFFER_BIT)
    }
    GlUtil.checkGlError()

    val wall = mutableListOf<Long>()
    val start = System.nanoTime()
    while (!isMeasured(wall.size, System.nanoTime() - start)) {
        val begin = System.nanoTime()
        glBindFramebuffer(GL_FRAMEBUFFER, framebuffers[1])
        program.drawFrame(source, wall.size * 41_667L)
        glFinish()
        wall += System.nanoTime() - begin
    }
    program.pollGpuTimeNs()
    GlUtil.checkGlError()
    program.release()
    return Measurement.Timed(typicalTime(if (gpu.size * 2 >= wall.size) gpu else wall), memory)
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

/** Up to 30 frames in half a second. A slow shader gets eight, and a hopeless one stops after a second. */
internal fun isMeasured(frames: Int, elapsedNs: Long): Boolean = when {
    frames == 0 -> false
    elapsedNs >= 1_000_000_000 -> true
    elapsedNs >= 500_000_000 -> frames >= 8
    else -> frames >= 30
}

/** The median of the second half: during the first one the GPU raises its clock. */
internal fun typicalTime(times: List<Long>): Long = times.drop(times.size / 2).sorted().let { it[it.size / 2] }
