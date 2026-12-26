package com.rinwave.media3.usershader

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

/** Track each write separately, including overwrites of the same SAVE name. */
internal fun GraphPlan.targetSlots(): IntArray {
    val lastUse = IntArray(passes.size) { it }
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
    }
    (writers[presentSlot] ?: writers[ShaderStages.MAIN])?.let { lastUse[it] = passes.size }

    // A read and write in the same draw must never alias. A pass that may leave
    // pixels unwritten needs a dedicated target across frames.
    val slots = IntArray(passes.size)
    val retired = List(passes.size + 1) { mutableListOf<Int>() }
    val free = mutableMapOf<Pair<Int, Int>, ArrayDeque<Int>>()
    for ((index, step) in passes.withIndex()) {
        for (prior in retired[index]) {
            val old = passes[prior]
            free.getOrPut(old.outWidth to old.outHeight) { ArrayDeque() }.addLast(slots[prior])
        }
        val reusable = step.pass.writesEveryPixel()
        slots[index] = if (reusable) {
            if (lastUse[index] < passes.size) retired[lastUse[index] + 1].add(index)
            free[step.outWidth to step.outHeight]?.removeLastOrNull() ?: index
        } else index
    }
    return slots
}

/** Only the last writer of the displayed frame can replace the opaque presenter. */
internal fun GraphPlan.canRenderDirectly(): Boolean {
    val last = passes.lastOrNull() ?: return false
    return offsetX == 0f && offsetY == 0f &&
        last.outWidth == outputWidth && last.outHeight == outputHeight &&
        last.pass.compute == null && last.pass.writesEveryPixel() &&
        ShaderGraphPlanner.canonicalStage(last.pass.save, last.stage) == presentSlot
}

private fun UserShaderPass.writesEveryPixel(): Boolean =
    if (compute == null) "discard" !in body else ComputeCoverage.isComplete(body, compute)
