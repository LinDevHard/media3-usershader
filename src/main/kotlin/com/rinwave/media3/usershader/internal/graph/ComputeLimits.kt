package com.rinwave.media3.usershader.internal.graph

import android.opengl.GLES31
import com.rinwave.media3.usershader.ShaderDocument
import com.rinwave.media3.usershader.UserShaderException
import com.rinwave.media3.usershader.internal.glsl.BufferLayout
import com.rinwave.media3.usershader.internal.glsl.ShaderBindings

// Positive block sizes are enforced by the parser. Avoid adding two potentially large dimensions.
internal fun groupCount(pixels: Int, block: Int): Int = 1 + (pixels - 1) / block

/** Queried once per graph, only when it has an active ES 3.1 compute pass. */
internal class ComputeLimits(
    private val maxX: Int,
    private val maxY: Int,
    private val maxInvocations: Int,
    private val groupsX: Int,
    private val groupsY: Int,
) {
    fun check(pass: PlannedPass) {
        val layout = pass.pass.compute ?: return
        val threads = layout.threadsWidth.toLong() * layout.threadsHeight
        if (layout.threadsWidth > maxX || layout.threadsHeight > maxY || threads > maxInvocations) {
            throw UserShaderException(
                "//!COMPUTE '${pass.pass.desc}': workgroup ${layout.threadsWidth}x${layout.threadsHeight} " +
                    "exceeds device limits ${maxX}x$maxY, $maxInvocations invocations",
            )
        }
        if (groupCount(pass.outWidth, layout.blockWidth) > groupsX ||
            groupCount(pass.outHeight, layout.blockHeight) > groupsY
        ) {
            throw UserShaderException("//!COMPUTE '${pass.pass.desc}': dispatch exceeds ${groupsX}x$groupsY groups")
        }
    }

    companion object {
        fun probe(): ComputeLimits {
            val result = IntArray(1)
            fun axis(limit: Int, index: Int): Int {
                GLES31.glGetIntegeri_v(limit, index, result, 0)
                return result[0]
            }
            GLES31.glGetIntegerv(GLES31.GL_MAX_COMPUTE_WORK_GROUP_INVOCATIONS, result, 0)
            val invocations = result[0]
            return ComputeLimits(
                axis(GLES31.GL_MAX_COMPUTE_WORK_GROUP_SIZE, 0),
                axis(GLES31.GL_MAX_COMPUTE_WORK_GROUP_SIZE, 1),
                invocations,
                axis(GLES31.GL_MAX_COMPUTE_WORK_GROUP_COUNT, 0),
                axis(GLES31.GL_MAX_COMPUTE_WORK_GROUP_COUNT, 1),
            )
        }
    }
}

internal fun GraphPlan.checkComputeResources(document: ShaderDocument) {
    if (passes.none { it.pass.compute != null }) return
    val limits = ComputeLimits.probe()
    val values = LongArray(1)
    val cache = mutableMapOf<Int, Long>()
    fun checkLimit(key: Int, value: Int, label: String) {
        val limit = cache.getOrPut(key) {
            GLES31.glGetInteger64v(key, values, 0)
            values[0]
        }
        if (value > limit) throw UserShaderException("//!COMPUTE $label requires $value, device limit is $limit")
    }
    val buffers = document.buffers.associateBy { it.name }
    val images = document.textures.filter { it.storage }.map { it.name }.toSet()
    for (step in passes) {
        if (step.pass.compute == null) continue
        limits.check(step)
        var imageCount = 1 // out_image
        var samplers = 0
        var uniformBlocks = 0
        var storageBlocks = 0
        for (name in step.pass.binds.distinct()) {
            val buffer = buffers[name]
            when {
                name in images -> {
                    imageCount++
                    checkLimit(GLES31.GL_MAX_IMAGE_UNITS, ShaderBindings.imageUnit(document, name) + 1, name)
                }
                buffer == null -> samplers++
                buffer.storage -> {
                    storageBlocks++
                    checkLimit(GLES31.GL_MAX_SHADER_STORAGE_BLOCK_SIZE, BufferLayout.sizeOf(buffer), "$name bytes")
                    checkLimit(GLES31.GL_MAX_SHADER_STORAGE_BUFFER_BINDINGS, ShaderBindings.ssboBinding(document, name) + 1, name)
                }
                else -> {
                    uniformBlocks++
                    checkLimit(GLES31.GL_MAX_UNIFORM_BLOCK_SIZE, BufferLayout.sizeOf(buffer), "$name bytes")
                    checkLimit(GLES31.GL_MAX_UNIFORM_BUFFER_BINDINGS, ShaderBindings.uboBinding(document, name) + 1, name)
                }
            }
        }
        checkLimit(GLES31.GL_MAX_COMPUTE_IMAGE_UNIFORMS, imageCount, "images")
        checkLimit(GLES31.GL_MAX_COMPUTE_TEXTURE_IMAGE_UNITS, samplers, "samplers")
        checkLimit(GLES31.GL_MAX_COMPUTE_UNIFORM_BLOCKS, uniformBlocks, "uniform blocks")
        checkLimit(GLES31.GL_MAX_COMPUTE_SHADER_STORAGE_BLOCKS, storageBlocks, "storage blocks")
    }
}
