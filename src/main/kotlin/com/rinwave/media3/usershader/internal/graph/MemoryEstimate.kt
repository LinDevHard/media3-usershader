package com.rinwave.media3.usershader.internal.graph

import android.opengl.GLES30.*
import com.rinwave.media3.usershader.ShaderDocument
import com.rinwave.media3.usershader.ShaderMemoryEstimate
import com.rinwave.media3.usershader.internal.gl.ShaderTextureFormats
import com.rinwave.media3.usershader.internal.glsl.BufferLayout

internal fun GraphPlan.estimateMemory(
    slots: IntArray,
    document: ShaderDocument,
    bound: Set<String>,
    direct: Boolean = false,
    channels: IntArray = wideChannels(),
): ShaderMemoryEstimate {
    val seen = mutableSetOf<Int>()
    var targets = 0L
    for ((index, step) in passes.withIndex()) {
        if (direct && index == passes.lastIndex) break
        for (write in listOfNotNull(index, step.second?.let { passes.size + index })) {
            if (seen.add(slots[write])) targets += 2L * channels[write] * step.outWidth * step.outHeight
        }
    }
    var textures = 0L
    for (texture in document.textures) {
        if (texture.name !in bound) continue
        val format = ShaderTextureFormats.validate(texture)
        // Classic 16f LUTs are uploaded as floats but occupy half-floats on the GPU.
        val bytes = when (format.internalFormat) {
            GL_R16F -> 2
            GL_RG16F -> 4
            GL_RGBA16F -> 8
            else -> format.bytesPerTexel
        }
        textures += checkNotNull(texture.texelCount) * bytes
    }
    val buffers = document.buffers.filter { it.name in bound }.sumOf { BufferLayout.sizeOf(it).toLong() }
    return ShaderMemoryEstimate(targets, textures, buffers)
}
