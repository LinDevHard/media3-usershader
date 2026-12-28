@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.rinwave.media3.usershader

import android.opengl.GLES30.*
import androidx.media3.common.util.Size
import com.rinwave.media3.usershader.internal.gl.OffscreenEgl
import com.rinwave.media3.usershader.internal.graph.RuntimeCapabilities
import com.rinwave.media3.usershader.internal.runtime.UserShaderProgram
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Copies into the output by default, because the direct path rounds differently on Adreno. */
internal class GraphRun(
document: ShaderDocument, width: Int, height: Int, direct: Boolean = false,
    target: Size = Size(width * 2, height * 2), scaler: ShaderScaler? = null,
    precision: ComputePrecision = ComputePrecision.HIGH, capabilities: () -> RuntimeCapabilities = RuntimeCapabilities::probe,
    options: ShaderDiagnostics.() -> Unit,
) : AutoCloseable {
    var passes = emptyList<String>()
    var reason: String? = null
    val diagnostics = ShaderDiagnostics().apply(options)
    private val program = UserShaderProgram(
        document, target, diagnostics = diagnostics, allowDirect = direct,
        precision = precision, scaler = { scaler }, probe = capabilities,
    ) { stats ->
        passes = stats.passes.map { it.description }
        reason = stats.degradedReason
    }
    private val start = System.nanoTime()
    val size = program.configure(width, height)
    val buildMs = (System.nanoTime() - start) / 1e6
    val mebibytes get() = (diagnostics.plannedMemory?.totalBytes ?: 0) shr 20
    private val texture = IntArray(1)
    private val framebuffer = IntArray(1)

    init {
        glGenTextures(1, texture, 0)
        glBindTexture(GL_TEXTURE_2D, texture[0])
        glTexStorage2D(GL_TEXTURE_2D, 1, GL_RGBA16F, size.width, size.height)
        glGenFramebuffers(1, framebuffer, 0)
        glBindFramebuffer(GL_FRAMEBUFFER, framebuffer[0])
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, texture[0], 0)
    }

    fun draw(input: Int) {
        glBindFramebuffer(GL_FRAMEBUFFER, framebuffer[0])
        program.drawFrame(input, 0)
    }

    fun pixels(): FloatArray {
        glBindFramebuffer(GL_FRAMEBUFFER, framebuffer[0])
        val pixels = ByteBuffer.allocateDirect(size.width * size.height * 16).order(ByteOrder.nativeOrder())
        glReadPixels(0, 0, size.width, size.height, GL_RGBA, GL_FLOAT, pixels)
        return FloatArray(size.width * size.height * 4).also { pixels.asFloatBuffer().get(it) }
    }

    override fun close() {
        program.release()
        glDeleteTextures(1, texture, 0)
        glDeleteFramebuffers(1, framebuffer, 0)
    }
}

internal fun onGl(block: () -> Unit) {
    val egl = checkNotNull(OffscreenEgl.create())
    try {
        check(egl.makeCurrent())
        block()
    } finally {
        egl.releaseCurrent()
        egl.destroy()
    }
}

internal fun gradient(width: Int, height: Int): Int {
    val pixels = ByteBuffer.allocateDirect(width * height * 4)
    for (y in 0 until height) for (x in 0 until width) {
        pixels.put((x * 255 / width).toByte()).put((y * 255 / height).toByte())
        pixels.put((if ((x / 9 + y / 7) % 2 == 0) 230 else 20).toByte()).put(255.toByte())
    }
    pixels.position(0)
    val texture = IntArray(1)
    glGenTextures(1, texture, 0)
    glBindTexture(GL_TEXTURE_2D, texture[0])
    glTexStorage2D(GL_TEXTURE_2D, 1, GL_RGBA8, width, height)
    glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, width, height, GL_RGBA, GL_UNSIGNED_BYTE, pixels)
    for (filter in listOf(GL_TEXTURE_MIN_FILTER, GL_TEXTURE_MAG_FILTER)) glTexParameteri(GL_TEXTURE_2D, filter, GL_LINEAR)
    for (wrap in listOf(GL_TEXTURE_WRAP_S, GL_TEXTURE_WRAP_T)) glTexParameteri(GL_TEXTURE_2D, wrap, GL_CLAMP_TO_EDGE)
    return texture[0]
}
