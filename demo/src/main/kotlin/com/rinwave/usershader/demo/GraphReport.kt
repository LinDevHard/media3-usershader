package com.rinwave.usershader.demo

import com.rinwave.media3.usershader.*
import java.util.Locale

/** What the current graph does and costs, as text for the panel. */
internal fun graphReport(
    graph: ShaderGraphRuntimeStats?,
    memory: ShaderMemoryEstimate?,
    method: GpuTimingMethod?,
    gpuTimeNs: Long?,
    samples: ShaderTimingSamples,
    passes: List<ShaderPassTiming>,
    pipeline: FramePipelineStats? = null,
): String {
    if (graph == null) return "Waiting for the first frame"
    val memoryLine = memory?.let { "Memory: ${"%.1f".format(Locale.ROOT, it.totalBytes / 1048576.0)} MiB (estimate)" }
    val size = "${graph.outputWidth}×${graph.outputHeight}"
    graph.degradedReason?.let {
        return listOfNotNull("Original video, the shader does not run", "Reason: ${it.trim()}", memoryLine).joinToString("\n")
    }
    if (graph.passes.isEmpty()) {
        return "No active passes: the conditions of this shader do not hold for this video\nOutput $size"
    }
    val source = if (method == GpuTimingMethod.FENCE) "from fences" else "from a timer query"
    val slowest = passes.filter { it.gpuTimeNs != null }.sortedByDescending { it.gpuTimeNs }.take(3)
    return listOfNotNull(
        "${graph.passes.size} active ${if (graph.passes.size == 1) "pass" else "passes"}, output $size",
        memoryLine,
        when {
            method == null -> "GPU: no reliable timing on this device"
            gpuTimeNs == null -> "GPU: waiting for the first sample, $source"
            else -> "GPU: ${ms(gpuTimeNs)} per frame, $source"
        },
        if (method == null) null else samples.run { "Samples: $completed done ($delayed late), $dropped skipped, $disjoint invalid" },
        pipeline?.let { pipelineReport(it) },
        if (slowest.isEmpty()) null else slowest.joinToString(prefix = "Slowest: ") {
            "${it.pass.description.ifBlank { "unnamed" }} ${ms(checkNotNull(it.gpuTimeNs))}"
        },
    ).joinToString("\n")
}

private fun ms(ns: Long) = "%.1f ms".format(Locale.ROOT, ns / 1e6)

private fun pipelineReport(stats: FramePipelineStats): String = with(stats) {
    fun FrameDurations?.pair() = if (this == null) "—" else
        "%.1f/%.1f".format(Locale.ROOT, p50Ns / 1e6, p95Ns / 1e6)
    listOfNotNull(
        "Pipeline p50/p95 (ms) · $frames frames · $outputsInFlight in flight",
        "Input ${inputInterval.pair()} · Setup ${queueToDraw.pair()}",
        "Draw ${drawWall.pair()} · Present ${presentWall.pair()}",
        "Output hold ${outputHold.pair()} · Input gap ${inputGap.pair()}",
        if (gpuQueueLatency != null) "GPU queue ${gpuQueueLatency.pair()} · Idle est. ${gpuIdleEstimate.pair()}" else null,
        if (graphGpu != null || presentGpu != null) "GPU graph ${graphGpu.pair()} · Present ${presentGpu.pair()}" else null,
    ).joinToString("\n")
}
