package com.rinwave.media3.usershader.internal.adaptive

import com.rinwave.media3.usershader.CandidateReport
import com.rinwave.media3.usershader.CandidateStatus
import com.rinwave.media3.usershader.ComputePrecision
import com.rinwave.media3.usershader.ShaderCandidate

/** A candidate in one of its precisions. This is what gets measured and chosen. */
internal data class ShaderVariant(val candidate: ShaderCandidate, val precision: ComputePrecision) {
    override fun toString(): String = if (candidate.allowedPrecisions.size == 1) candidate.name else "${candidate.name} $precision"
}

/** What one look at a candidate gave. */
internal sealed interface Measurement {
    /** [byInput] holds the time for each picture right after a measurement. It is not saved. */
    data class Timed(val gpuTimeNs: Long, val memoryBytes: Long, val byInput: Map<String, Long> = emptyMap()) : Measurement
    data class OverMemory(val memoryBytes: Long) : Measurement
    data class Unsupported(val reason: String, val final: Boolean = false) : Measurement
    data object Inactive : Measurement
}

/**
 * Takes the first variant that fits. Without one, takes the last that has no known time, because
 * the order suggests that it is the lightest.
 *
 * [known] gives what is known already, and [measure] may give null when there is no time for it.
 */
internal fun selectCandidate(
    variants: List<ShaderVariant>,
    limitNs: Long,
    maxBytes: Long,
    overloaded: Set<ShaderVariant> = emptySet(),
    known: (ShaderVariant) -> Measurement?,
    measure: (ShaderVariant) -> Measurement? = { null },
): List<CandidateReport> {
    var found = false
    val reports = variants.map { variant ->
        when {
            found -> variant.report(CandidateStatus.NOT_NEEDED)
            variant in overloaded -> variant.report(CandidateStatus.OVERLOADED)
            else -> report(variant, known(variant) ?: measure(variant), limitNs, maxBytes)
                .also { found = it.status == CandidateStatus.SELECTED }
        }
    }
    val guess = if (found) -1 else reports.indexOfLast { it.status == CandidateStatus.NOT_MEASURED }
    return reports.mapIndexed { index, report ->
        if (index == guess) report.copy(status = CandidateStatus.SELECTED, detail = "not measured") else report
    }
}

private fun ShaderVariant.report(status: CandidateStatus, gpuTimeNs: Long? = null, memoryBytes: Long? = null, detail: String? = null) =
    CandidateReport(candidate, status, gpuTimeNs, memoryBytes, detail, precision)

private fun report(variant: ShaderVariant, result: Measurement?, limitNs: Long, maxBytes: Long): CandidateReport =
    when (result) {
        null -> variant.report(CandidateStatus.NOT_MEASURED)
        is Measurement.Unsupported -> variant.report(CandidateStatus.UNSUPPORTED, detail = result.reason)
        is Measurement.OverMemory -> variant.report(CandidateStatus.OVER_MEMORY, memoryBytes = result.memoryBytes)
        Measurement.Inactive -> variant.report(CandidateStatus.INACTIVE)
        is Measurement.Timed -> variant.report(
            when {
                result.memoryBytes > maxBytes -> CandidateStatus.OVER_MEMORY
                result.gpuTimeNs > limitNs -> CandidateStatus.TOO_SLOW
                else -> CandidateStatus.SELECTED
            },
            result.gpuTimeNs, result.memoryBytes,
        )
    }
