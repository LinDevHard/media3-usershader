package com.rinwave.media3.usershader.internal.graph

import com.rinwave.media3.usershader.UserShaderException
import com.rinwave.media3.usershader.internal.optimization.ComputeCoverage
import com.rinwave.media3.usershader.internal.parser.ShaderTexture
import com.rinwave.media3.usershader.internal.parser.UserShaderPass

/** Validate the entire graph before allocating any of its GL objects. */
internal fun GraphPlan.checkTextureSizes(limit: Int, textures: List<ShaderTexture>, volumeLimit: Int = limit) {
    fun checkSize(name: String, width: Int, height: Int) {
        if (width !in 1..limit || height !in 1..limit) {
            throw UserShaderException("$name: ${width}x$height exceeds GL_MAX_TEXTURE_SIZE ($limit)")
        }
    }
    checkSize("output", outputWidth, outputHeight)
    for (pass in passes) checkSize(pass.pass.desc, pass.outWidth, pass.outHeight)
    for (texture in textures) {
        val depth = texture.depth
        if (depth == null) {
            checkSize(texture.name, texture.width, texture.height ?: 1)
        } else if (maxOf(texture.width, texture.height ?: 1, depth) > volumeLimit) {
            throw UserShaderException(
                "${texture.name}: ${texture.width}x${texture.height}x$depth exceeds GL_MAX_3D_TEXTURE_SIZE ($volumeLimit)",
            )
        }
    }
}

/**
 * Track each write separately, including overwrites of the same SAVE name. The second output of
 * pass `i` is entry `passes.size + i`; without second outputs there is one entry per pass.
 * Only writes with the same number of [channels] share a texture. [complete] tells which passes write every pixel.
 */
internal fun GraphPlan.targetSlots(channels: IntArray = wideChannels(), complete: List<Boolean> = completeWrites()): IntArray {
    val count = passes.size
    val lastUse = IntArray(2 * count) { it % count }
    val writers = mutableMapOf<String, Int>()
    for ((index, step) in passes.withIndex()) {
        // Mirror runGraph's identity scale before the first post-scale hook.
        if (step.stage == ShaderStages.POST && ShaderStages.POST !in writers) {
            writers[ShaderStages.MAIN]?.let { writers[ShaderStages.POST] = it }
        }
        for (bind in step.pass.binds) {
            writers[ShaderGraphPlanner.canonicalStage(bind, step.stage)]?.let { lastUse[it] = index }
        }
        writers[ShaderGraphPlanner.canonicalStage(step.pass.save, step.stage)] = index
        step.second?.let { writers[ShaderGraphPlanner.canonicalStage(it.save, step.stage)] = count + index }
    }
    (writers[presentSlot] ?: writers[ShaderStages.MAIN])?.let { lastUse[it] = count }

    // A read and write in the same draw must never alias. A pass that may leave
    // pixels unwritten needs a dedicated target across frames.
    val slots = IntArray(if (passes.any { it.second != null }) 2 * count else count)
    val retired = List(count + 1) { mutableListOf<Int>() }
    val free = mutableMapOf<Triple<Int, Int, Int>, ArrayDeque<Int>>()
    for ((index, step) in passes.withIndex()) {
        for (prior in retired[index]) {
            val old = passes[prior % count]
            free.getOrPut(Triple(old.outWidth, old.outHeight, channels[prior])) { ArrayDeque() }.addLast(slots[prior])
        }
        val reusable = complete[index]
        for (write in listOfNotNull(index, step.second?.let { count + index })) {
            slots[write] = if (reusable) {
                if (lastUse[write] < count) retired[lastUse[write] + 1].add(write)
                free[Triple(step.outWidth, step.outHeight, channels[write])]?.removeLastOrNull() ?: write
            } else write
        }
    }
    return slots
}

/** Only the last writer of the displayed frame can replace the opaque presenter. */
internal fun GraphPlan.canRenderDirectly(): Boolean {
    val last = passes.lastOrNull() ?: return false
    return offsetX == 0f && offsetY == 0f && last.second == null &&
        last.outWidth == outputWidth && last.outHeight == outputHeight &&
        last.pass.compute == null && last.pass.writesEveryPixel() &&
        ShaderGraphPlanner.canonicalStage(last.pass.save, last.stage) == presentSlot
}

internal fun GraphPlan.completeWrites(): List<Boolean> = passes.map { it.pass.writesEveryPixel() }

internal fun UserShaderPass.writesEveryPixel(): Boolean =
    if (compute == null) "discard" !in body else ComputeCoverage.isComplete(body, compute)
