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
    hosts: List<ShaderHostTiming> = emptyList(),
    traffic: ShaderTrafficEstimate? = null,
    targetFps: Double? = null,
    direct: Boolean = false,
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
        if (direct) "Direct output · no presentation pass" else null,
        traffic?.let {
            val volume = "Intermediate traffic ≈ %.1f MiB/frame".format(Locale.ROOT, it.bytesPerFrame / 1048576.0)
            if (targetFps == null) volume else volume +
                " · %.2f GiB/s at %.2f fps".format(Locale.ROOT, it.gibPerSecond(targetFps), targetFps)
        },
        if (pipeline != null && targetFps != null) budgetReport(pipeline.analyze(targetFps)) else null,
        when {
            method == null -> "GPU: no reliable timing on this device"
            gpuTimeNs == null -> "GPU: waiting for the first sample, $source"
            else -> "GPU: ${ms(gpuTimeNs)} per frame, $source"
        },
        if (method == null) null else samples.run { "Samples: $completed done ($delayed late), $dropped skipped, $disjoint invalid" },
        pipeline?.let { pipelineReport(it) },
        hosts.withIndex().filter { it.value.wall != null }.maxByOrNull { it.value.wall!!.p95Ns }
            ?.let { (i, host) -> hostReport(i, host) },
        if (slowest.isEmpty()) null else slowest.joinToString(prefix = "Slowest: ") {
            "${it.pass.description.ifBlank { "unnamed" }} ${ms(checkNotNull(it.gpuTimeNs))}"
        },
    ).joinToString("\n")
}

private fun ms(ns: Long) = "%.1f ms".format(Locale.ROOT, ns / 1e6)

private fun budgetReport(report: ShaderPerformanceReport): String = with(report) {
    val budget = "Budget %.2f ms".format(Locale.ROOT, frameBudgetNs / 1e6)
    when {
        measured.isEmpty() -> "$budget · Collecting samples"
        overBudget.isEmpty() -> "$budget · No p95 alerts across ${measured.size} measured stages"
        else -> "$budget · Check " + overBudget.joinToString { it.name.lowercase().replace('_', ' ') }
    }
}

private fun hostReport(index: Int, host: ShaderHostTiming): String = with(host) {
    fun FrameDurations?.us() = this?.let { "%.1f".format(Locale.ROOT, it.p95Ns / 1000.0) } ?: "—"
    val name = pass.description.ifBlank { "unnamed" }
    val summary = "Host p95 (µs) [$index] $name · CPU ${threadCpu.us()} · Wall ${wall.us()}"
    if (dispatch == null) summary else summary +
        "\nGL p95 (µs) · Dispatch ${dispatch.us()} · Barrier ${barrier.us()} · Flush ${flush.us()}"
}

private fun pipelineReport(stats: FramePipelineStats): String = with(stats) {
    fun FrameDurations?.pair() = if (this == null) "—" else
        "%.1f/%.1f".format(Locale.ROOT, p50Ns / 1e6, p95Ns / 1e6)
    listOfNotNull(
        "Pipeline p50/p95 (ms) · $frames frames · $outputsInFlight in flight (peak $peakOutputsInFlight)",
        "Input ${inputInterval.pair()} · Setup ${queueToDraw.pair()}",
        "Draw ${drawWall.pair()} · Present ${presentWall.pair()}",
        "Output hold ${outputHold.pair()} · Input gap ${inputGap.pair()}",
        if (gpuQueueLatency != null) "GPU queue ${gpuQueueLatency.pair()} · Idle est. ${gpuIdleEstimate.pair()}" else null,
        gpuChangePercent?.let {
            "GPU median vs warm baseline %+.1f%%".format(Locale.ROOT, it)
        },
        if (graphGpu != null || presentGpu != null) "GPU graph ${graphGpu.pair()} · Present ${presentGpu.pair()}" else null,
    ).joinToString("\n")
}
