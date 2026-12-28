package com.rinwave.media3.usershader.internal.runtime

import android.graphics.Bitmap
import android.opengl.GLES30.*
import android.opengl.GLUtils
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import com.rinwave.media3.usershader.ShaderGraphRuntimeStats
import com.rinwave.media3.usershader.UserShaderException
import com.rinwave.media3.usershader.UserShaderImageProcessor
import com.rinwave.media3.usershader.UserShaderImageResult
import com.rinwave.media3.usershader.internal.gl.checkContextAlive
import com.rinwave.media3.usershader.internal.gl.throwContextLost
import java.nio.ByteBuffer
import java.nio.ByteOrder

private const val BYTES_PER_PIXEL = 4

/** The textures, framebuffer and buffer of [UserShaderImageProcessor], kept while the sizes stay the same. */
@UnstableApi
internal class ImageResources {
    private val textures = IntArray(2)
    private val framebuffer = IntArray(1)
    private var inputSize: Size? = null
    private var outputSize: Size? = null
    private var pixels: ByteBuffer? = null

    val inputTexture get() = textures[0]

    /** [source] must be ARGB_8888. */
    fun upload(source: Bitmap) {
        create()
        val size = Size(source.width, source.height)
        glBindTexture(GL_TEXTURE_2D, textures[0])
        if (inputSize == size) {
            GLUtils.texSubImage2D(GL_TEXTURE_2D, 0, 0, 0, source)
        } else {
            inputSize = null
            GLUtils.texImage2D(GL_TEXTURE_2D, 0, source, 0)
            inputSize = size
        }
    }

    fun bindOutput(size: Size) {
        create()
        glBindFramebuffer(GL_FRAMEBUFFER, framebuffer[0])
        if (outputSize == size) return
        outputSize = null
        pixels = null
        glBindTexture(GL_TEXTURE_2D, textures[1])
        UserShaderImageProcessor.allocateReadbackStorage(size.width, size.height)
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, textures[1], 0)
        if (glCheckFramebufferStatus(GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) {
            throw UserShaderException("output framebuffer is incomplete")
        }
        outputSize = size
    }

    /** Waits for the GPU. The buffer is overwritten by the next call. */
    fun readPixels(): ByteBuffer {
        val size = checkNotNull(outputSize)
        val buffer = pixels ?: ByteBuffer.allocateDirect(size.width * size.height * BYTES_PER_PIXEL)
            .order(ByteOrder.nativeOrder()).also { pixels = it }
        buffer.clear()
        glPixelStorei(GL_PACK_ALIGNMENT, 1)
        glReadPixels(0, 0, size.width, size.height, GL_RGBA, GL_UNSIGNED_BYTE, buffer)
        return buffer
    }

    fun release() {
        glDeleteFramebuffers(1, framebuffer, 0)
        glDeleteTextures(2, textures, 0)
        pixels = null
    }

    private fun create() {
        if (textures[0] != 0) return
        glGenTextures(2, textures, 0)
        glGenFramebuffers(1, framebuffer, 0)
        for (texture in textures) {
            glBindTexture(GL_TEXTURE_2D, texture)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
        }
    }
}

/** A result on its way from the GPU into a pixel buffer object, so that nobody waits for it yet. */
@UnstableApi
internal class PendingImage {
    private val buffer = IntArray(1)
    private var capacity = 0
    private var fence = 0L
    private var size = Size(0, 0)
    private lateinit var stats: ShaderGraphRuntimeStats

    /** Queues the copy of the bound framebuffer. */
    fun start(size: Size, stats: ShaderGraphRuntimeStats) {
        this.size = size
        this.stats = stats
        val bytes = size.width * size.height * BYTES_PER_PIXEL
        if (buffer[0] == 0) glGenBuffers(1, buffer, 0)
        glBindBuffer(GL_PIXEL_PACK_BUFFER, buffer[0])
        if (capacity != bytes) {
            glBufferData(GL_PIXEL_PACK_BUFFER, bytes, null, GL_STREAM_READ)
            capacity = bytes
        }
        // Results are opaque, so an alpha that is still zero later means that the GPU did not do the copy.
        glBufferSubData(GL_PIXEL_PACK_BUFFER, 0, BYTES_PER_PIXEL, ByteBuffer.allocateDirect(BYTES_PER_PIXEL))
        glPixelStorei(GL_PACK_ALIGNMENT, 1)
        glReadPixels(0, 0, size.width, size.height, GL_RGBA, GL_UNSIGNED_BYTE, 0)
        glBindBuffer(GL_PIXEL_PACK_BUFFER, 0)
        fence = glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE, 0)
        if (fence == 0L) throwContextLost()
    }

    /** Waits for this image only, not for work that was queued after it. */
    fun finish(): UserShaderImageResult {
        val status = glClientWaitSync(fence, GL_SYNC_FLUSH_COMMANDS_BIT, GL_TIMEOUT_IGNORED)
        glDeleteSync(fence)
        fence = 0L
        if (status == GL_WAIT_FAILED) throwContextLost()
        glBindBuffer(GL_PIXEL_PACK_BUFFER, buffer[0])
        try {
            val pixels = glMapBufferRange(GL_PIXEL_PACK_BUFFER, 0, capacity, GL_MAP_READ_BIT) as ByteBuffer?
            if (pixels == null) {
                checkContextAlive()
                throw UserShaderException("reading the result failed: GL error ${glGetError()}")
            }
            val copied = pixels.get(3).toInt() != 0
            val result = result(pixels, size, stats)
            // False when the contents were lost, for example in a GPU reset.
            val intact = glUnmapBuffer(GL_PIXEL_PACK_BUFFER)
            if (!copied || !intact) throwContextLost()
            checkContextAlive()
            return result
        } finally {
            glBindBuffer(GL_PIXEL_PACK_BUFFER, 0)
        }
    }

    fun release() {
        if (fence != 0L) glDeleteSync(fence)
        fence = 0L
        glDeleteBuffers(1, buffer, 0)
    }
}

/**
 * Texture row 0 is the bitmap's top row and stays row 0 through the graph, so the
 * rows of [pixels] are already in bitmap order.
 */
@UnstableApi
internal fun result(pixels: ByteBuffer, size: Size, stats: ShaderGraphRuntimeStats) = UserShaderImageResult(
    Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888).apply { copyPixelsFromBuffer(pixels.rewind()) },
    stats,
)
