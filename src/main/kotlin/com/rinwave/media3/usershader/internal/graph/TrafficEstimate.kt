package com.rinwave.media3.usershader.internal.graph

import com.rinwave.media3.usershader.ShaderTrafficEstimate

/** Count a full read per distinct producer per consumer, even when storage is reused. */
internal fun GraphPlan.estimateTraffic(direct: Boolean = false, channels: IntArray = wideChannels()): ShaderTrafficEstimate {
    val writers = mutableMapOf<String, Int>()
    val bytes = LongArray(2 * passes.size)
    var reads = 0L
    for ((index, step) in passes.withIndex()) {
        if (step.stage == ShaderStages.POST && ShaderStages.POST !in writers) {
            writers[ShaderStages.MAIN]?.let { writers[ShaderStages.POST] = it }
        }
        val inputs = step.pass.binds.mapNotNull { writers[ShaderGraphPlanner.canonicalStage(it, step.stage)] }
        reads += inputs.distinct().sumOf { bytes[it] }
        if (direct && index == passes.lastIndex) return ShaderTrafficEstimate(reads, bytes.sum(), 0L)
        bytes[index] = 2L * channels[index] * step.outWidth * step.outHeight
        writers[ShaderGraphPlanner.canonicalStage(step.pass.save, step.stage)] = index
        step.second?.let {
            bytes[passes.size + index] = 2L * channels[passes.size + index] * step.outWidth * step.outHeight
            writers[ShaderGraphPlanner.canonicalStage(it.save, step.stage)] = passes.size + index
        }
    }
    val presented = writers[presentSlot] ?: writers[ShaderStages.MAIN]
    return ShaderTrafficEstimate(reads, bytes.sum(), presented?.let { bytes[it] } ?: 0L)
}
