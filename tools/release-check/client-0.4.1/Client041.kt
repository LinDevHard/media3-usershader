package com.rinwave.releasecheck.client041

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.GlEffect
import com.rinwave.media3.usershader.AdaptiveShaderEffect
import com.rinwave.media3.usershader.CandidateReport
import com.rinwave.media3.usershader.CandidateStatus
import com.rinwave.media3.usershader.ComputePrecision
import com.rinwave.media3.usershader.FramePacing
import com.rinwave.media3.usershader.GpuTimingMethod
import com.rinwave.media3.usershader.OptimizationRefusal
import com.rinwave.media3.usershader.SelectionReason
import com.rinwave.media3.usershader.ShaderCandidate
import com.rinwave.media3.usershader.ShaderCheck
import com.rinwave.media3.usershader.ShaderDiagnostics
import com.rinwave.media3.usershader.ShaderDocument
import com.rinwave.media3.usershader.ShaderOptimization
import com.rinwave.media3.usershader.ShaderPressure
import com.rinwave.media3.usershader.ShaderProgramCache
import com.rinwave.media3.usershader.ShaderQuality
import com.rinwave.media3.usershader.ShaderScaler
import com.rinwave.media3.usershader.ShaderSelection
import com.rinwave.media3.usershader.UserShaderGlEffect
import com.rinwave.media3.usershader.UserShaderImageProcessor
import com.rinwave.media3.usershader.UserShaderParser
import com.rinwave.media3.usershader.UserShaderValidator

/**
 * An app written for 0.4.1, with what that API added since 0.2.0. It is always compiled against 0.4.1, and its
 * source also against the candidate. Do not edit it for a new release: a change needed here breaks real apps too.
 *
 * Every `when` over an enum has an `else`, as docs/migration.md asks for: enums may grow in a minor version.
 * Every `when` over a sealed type is exhaustive, because a new subtype counts as a break.
 */
@UnstableApi
object Client041 {
    private const val INVERT = """
//!HOOK MAIN
//!BIND HOOKED
//!DESC invert
vec4 hook() { return vec4(1.0 - HOOKED_tex(HOOKED_pos).rgb, 1.0); }
"""

    fun run(context: Context) {
        val document = UserShaderParser.parse(INVERT)
        enums()
        reports(document)
        settings(context, document)
        image(document)
        adaptive(context, document)
    }

    private fun describe(reason: SelectionReason): String = when (reason) {
        SelectionReason.START -> "start"
        SelectionReason.SIZE_CHANGED -> "resize"
        SelectionReason.SUSTAINED_LOAD -> "overload"
        SelectionReason.REJECTED -> "rejected"
        else -> "other: $reason"
    }

    private fun describe(status: CandidateStatus): String = when (status) {
        CandidateStatus.SELECTED -> "selected"
        CandidateStatus.NOT_NEEDED -> "not needed"
        CandidateStatus.TOO_SLOW -> "too slow"
        CandidateStatus.OVER_MEMORY -> "over memory"
        CandidateStatus.UNSUPPORTED -> "unsupported"
        CandidateStatus.INACTIVE -> "inactive"
        CandidateStatus.NOT_MEASURED -> "not measured"
        CandidateStatus.OVERLOADED -> "overloaded"
        else -> "other: $status"
    }

    private fun describe(optimization: ShaderOptimization): String = when (optimization) {
        ShaderOptimization.LUMA_PACKING -> "luma packing"
        ShaderOptimization.PASS_MERGING -> "pass merging"
        ShaderOptimization.COMPUTE_PRECISION -> "compute precision"
        ShaderOptimization.PROGRAM_CACHE -> "program cache"
        else -> "other: $optimization"
    }

    private fun describe(pacing: FramePacing): String = when (pacing) {
        FramePacing.Original -> "original"
        is FramePacing.Fixed -> "every ${pacing.stride}"
        is FramePacing.Adaptive -> "up to ${pacing.maxStride} at ${pacing.sourceFps * pacing.playbackSpeed}"
    }

    private fun describe(scaler: ShaderScaler): String = when (scaler) {
        ShaderScaler.Bilinear -> "bilinear"
        ShaderScaler.Bicubic -> "bicubic"
        ShaderScaler.Lanczos -> "lanczos"
        is ShaderScaler.Sgsr -> "sgsr ${scaler.sharpness}"
        is ShaderScaler.Custom -> scaler.glsl
    }

    /** At run time these are the values of the candidate, so a new one must reach an `else`. */
    private fun enums() {
        val texts = SelectionReason.entries.map(::describe) + CandidateStatus.entries.map(::describe) +
            ShaderOptimization.entries.map(::describe)
        check(texts.none { it.isEmpty() })
        check(describe(SelectionReason.valueOf("SUSTAINED_LOAD")) == "overload")
        check(ShaderQuality.entries.containsAll(listOf(ShaderQuality.PERFORMANCE, ShaderQuality.BALANCED, ShaderQuality.QUALITY)))
        check(GpuTimingMethod.entries.containsAll(listOf(GpuTimingMethod.FENCE, GpuTimingMethod.TIMER_QUERY)))
        check(ShaderPressure.GPU_GRAPH in ShaderPressure.entries)
    }

    private fun reports(document: ShaderDocument) {
        val positional = ShaderCandidate("a", document, emptyMap(), ComputePrecision.MIXED)
        val named = ShaderCandidate(name = "b", document = document, paramValues = emptyMap(), computePrecision = ComputePrecision.HIGH)
        check(positional.computePrecision == ComputePrecision.MIXED && named.name == "b" && ShaderCandidate("c", document).name == "c")
        val report = CandidateReport(candidate = named, status = CandidateStatus.SELECTED, gpuTimeNs = 1, memoryBytes = 2, detail = "x")
        val (candidate, status, time, memory, detail) = report
        check(candidate === named && status == CandidateStatus.SELECTED && time == 1L && memory == 2L && detail == "x")
        check(report == report.copy() && report.copy(status = CandidateStatus.TOO_SLOW, gpuTimeNs = null).gpuTimeNs == null)
        check(CandidateReport(named, CandidateStatus.INACTIVE).detail == null)
        val selection = ShaderSelection(
            candidate = named, reason = SelectionReason.START, inputWidth = 16, inputHeight = 8, candidates = listOf(report),
        )
        val (chosen, reason, width, height, all) = selection.copy(reason = SelectionReason.REJECTED)
        check(chosen === named && reason == SelectionReason.REJECTED && width == 16 && height == 8 && all == listOf(report))
    }

    private fun settings(context: Context, document: ShaderDocument) {
        check(UserShaderValidator.checkOnDevice(source = INVERT, paramValues = emptyMap()) == ShaderCheck.Ok)
        val effect = UserShaderGlEffect(document, paramValues = emptyMap(), targetSize = Size(16, 8), onConfigured = {})
        for (pacing in listOf(FramePacing.Original, FramePacing.Fixed(stride = 2), FramePacing.Adaptive(sourceFps = 24.0, playbackSpeed = 1.0, maxStride = 2))) {
            effect.framePacing = pacing
            check(describe(effect.framePacing).isNotEmpty())
        }
        val scalers = listOf(
            ShaderScaler.Bilinear, ShaderScaler.Bicubic, ShaderScaler.Lanczos, ShaderScaler.Sgsr(sharpness = 2f),
            ShaderScaler.Custom(glsl = "vec4 hook() { return MAIN_tex(MAIN_pos); }"),
        )
        for (scaler in scalers) {
            effect.scaler = scaler
            check(describe(scaler).isNotEmpty())
        }
        effect.outputBufferCount = 2
        effect.computePrecision = ComputePrecision.MIXED_STORAGE
        effect.programCache = ShaderProgramCache(context, maxBytes = 1L shl 20)
        val diagnostics: ShaderDiagnostics = effect.diagnostics
        diagnostics.passMergingEnabled = true
        diagnostics.lumaPackingEnabled = false
        diagnostics.passProfilingEnabled = true
        val refusals: List<OptimizationRefusal> = diagnostics.optimizationRefusals
        check(refusals.isEmpty() && diagnostics.passTimings.isEmpty() && diagnostics.timingSamples.completed == 0L)
        check(diagnostics.frameCounts.received == 0L && !diagnostics.lumaPackingActive && diagnostics.mergedPassCount == 0)
        check(diagnostics.effectiveComputePrecision == ComputePrecision.HIGH && diagnostics.gpuTimingMethod == null)
        check(diagnostics.programCacheHits == 0 && diagnostics.programCacheMisses == 0)
    }

    private fun image(document: ShaderDocument) {
        val input = Bitmap.createBitmap(16, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        UserShaderImageProcessor(document, targetSize = Size(32, 16)).use { processor ->
            processor.scaler = ShaderScaler.Bilinear
            val sizes = mutableListOf<Pair<Int, Int>>()
            processor.processAll(listOf(input, input)) { result -> sizes += result.bitmap.width to result.bitmap.height }
            check(sizes == listOf(32 to 16, 32 to 16)) { "$sizes" }
        }
    }

    private fun adaptive(context: Context, document: ShaderDocument) {
        val candidates = listOf(ShaderCandidate("first", document), ShaderCandidate("second", document))
        val effect = AdaptiveShaderEffect(
            candidates = candidates,
            targetFps = 1,
            quality = ShaderQuality.QUALITY,
            maxMemoryMb = 64,
            targetSize = Size(16, 8),
            onSelected = { selection -> check(describe(selection.reason).isNotEmpty()) },
        )
        val plain: GlEffect = AdaptiveShaderEffect(candidates, 24)
        check(!plain.isNoOp(16, 8) && effect.selection == null)
        effect.outputBufferCount = 1
        effect.programCache = null
        effect.diagnostics.maxGraphBytes = 64L shl 20
        val selection: ShaderSelection = effect.prepare(context, inputWidth = 16, inputHeight = 8)
        check(selection.candidate === candidates[0] && describe(selection.reason) == "start") { "$selection" }
        val reports = selection.candidates.groupBy { it.candidate }
        check(reports.keys == candidates.toSet() && selection.candidates.all { describe(it.status).isNotEmpty() })
        AdaptiveShaderEffect.clearProfiles(context)
    }
}
