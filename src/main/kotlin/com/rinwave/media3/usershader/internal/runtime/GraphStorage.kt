@file:OptIn(UnstableApi::class)

package com.rinwave.media3.usershader.internal.runtime

import android.opengl.GLES30
import android.opengl.GLES31
import androidx.annotation.OptIn
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.UnstableApi
import com.rinwave.media3.usershader.ShaderDocument
import com.rinwave.media3.usershader.internal.gl.ResourceScope
import com.rinwave.media3.usershader.internal.gl.ShaderTextureFormats
import com.rinwave.media3.usershader.internal.glsl.BufferLayout
import com.rinwave.media3.usershader.internal.glsl.ShaderBindings
import com.rinwave.media3.usershader.internal.graph.boundNames
import com.rinwave.media3.usershader.internal.parser.ShaderTexture
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** A texture that passes read. Only the input of the graph changes its ID. */
internal class TexRef(
    var texId: Int,
    val width: Int,
    val height: Int,
    val target: Int = GLES30.GL_TEXTURE_2D,
)

/** A texture that a pass writes, with its framebuffer. */
internal data class Target(val texId: Int, val fbo: Int, val width: Int, val height: Int)

internal data class BoundBuffer(val target: Int, val binding: Int, val id: Int)

/** The GL objects of one graph besides its programs. [scope] owns them from their creation on. */
internal class GraphStorage(
    private val graph: CompiledGraph,
    private val document: ShaderDocument,
    private val scope: ResourceScope,
) {
    private val allocated = mutableMapOf<Int, Target>()
    private val bound = graph.plan.boundNames()

    /** One per pass, without the last one of a direct graph. */
    val targets: List<Target> = List(graph.programs.size - if (graph.direct) 1 else 0) { target(it, it) }

    /** What passes with two outputs also write, by the index of the pass. */
    val seconds: Map<Int, Target> = targets.indices.filter { graph.plan.passes[it].second != null }
        .associateWith { target(graph.programs.size + it, it) }

    val luts: Map<String, TexRef> = uploadLutTextures()
    val images: Map<String, TexRef> = createStorageImages()
    val buffers: List<BoundBuffer> = createBuffers()

    val narrowCount: Int
        get() = graph.layout.narrowCount(targets.indices + seconds.keys.map { graph.programs.size + it })

    private fun target(write: Int, index: Int): Target {
        val pass = graph.plan.passes[index]
        return allocated.getOrPut(graph.layout.slots[write]) {
            createFp16Target(pass.outWidth, pass.outHeight, graph.layout.channels[write])
        }
    }

    /** [first] with a framebuffer that also writes [second]. */
    fun pair(first: Target, second: Target): Target {
        val fbo = IntArray(1)
        GLES30.glGenFramebuffers(1, fbo, 0)
        scope.own(fbo[0]) { GLES30.glDeleteFramebuffers(1, intArrayOf(it), 0) }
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

    /** Uploads the `//!TEXTURE` blocks referenced by the planned passes as static LUTs. */
    private fun uploadLutTextures(): Map<String, TexRef> {
        return document.textures
            .filter { !it.storage && it.name in bound }
            .associate { it.name to uploadLut(it) }
    }

    /** Creates the bound `//!TEXTURE … STORAGE` images (persist across frames). */
    private fun createStorageImages(): Map<String, TexRef> {
        return document.textures.filter { it.storage && it.name in bound }.associate { texture ->
            val format = ShaderTextureFormats.validate(texture)
            val height = texture.height ?: 1
            val tex = IntArray(1)
            GLES30.glGenTextures(1, tex, 0)
            scope.own(tex[0]) { GLES30.glDeleteTextures(1, intArrayOf(it), 0) }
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
            scope.own(id[0]) { GLES30.glDeleteBuffers(1, intArrayOf(it), 0) }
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
        scope.own(tex[0]) { GLES30.glDeleteTextures(1, intArrayOf(it), 0) }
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
        scope.own(texture[0]) { GLES30.glDeleteTextures(1, intArrayOf(it), 0) }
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
        scope.own(fbo[0]) { GLES30.glDeleteFramebuffers(1, intArrayOf(it), 0) }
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
        const val DEFAULT_UNPACK_ALIGNMENT = 4
    }
}
