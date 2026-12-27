package com.rinwave.media3.usershader

/** One shader that [AdaptiveShaderEffect] may choose. [name] is only for reports. */
public class ShaderCandidate(
    public val name: String,
    internal val document: ShaderDocument,
    internal val paramValues: Map<String, Float> = emptyMap(),
    /** The same shader may be listed twice with different precisions. */
    public val computePrecision: ComputePrecision = ComputePrecision.HIGH,
) {
    /** Live changes, as in [UserShaderGlEffect.parameters]. */
    public val parameters: DynamicShaderParameters = DynamicShaderParameters(document)

    /** Everything about the shader that decides its cost. */
    internal val fingerprint: List<String> by lazy {
        listOf(
            document.passes.toString(),
            // The arrays print as addresses, so they are hashed apart.
            document.textures.joinToString { "${it.copy(data = null)} ${it.data?.contentHashCode()}" },
            document.buffers.joinToString { "${it.copy(data = null)} ${it.data?.contentHashCode()}" },
            document.params.toString(),
            paramValues.toSortedMap().toString(),
            computePrecision.name,
        )
    }

    override fun toString(): String = name
}

/** How much of the time between two frames a shader may take when it is measured cold. */
public enum class ShaderQuality(internal val frameShare: Double) {
    /** 40 %. Leaves the most room for other GPU work and heat. */
    PERFORMANCE(0.4),

    /** 60 % */
    BALANCED(0.6),

    /** 80 %. A GPU that heats up may soon need a lighter shader. */
    QUALITY(0.8),
}

public enum class CandidateStatus {
    /** Runs now. */
    SELECTED,

    /** Not looked at, because a better candidate fits. */
    NOT_NEEDED,
    TOO_SLOW,
    OVER_MEMORY,

    /** The GPU or its driver cannot run it, or did not survive it. */
    UNSUPPORTED,

    /** None of its passes run at this size, for example an upscaler without a larger target. */
    INACTIVE,

    /** No time is known and there was no opportunity to measure. */
    NOT_MEASURED,

    /** Left out until the next start, because the GPU could not keep up with it or with a faster one. */
    OVERLOADED,
}

/**
 * @property gpuTimeNs measured time of one frame, or an estimate from another size after the video size changed
 * @property memoryBytes planned memory as in [ShaderMemoryEstimate.totalBytes]
 */
public data class CandidateReport(
    public val candidate: ShaderCandidate,
    public val status: CandidateStatus,
    public val gpuTimeNs: Long? = null,
    public val memoryBytes: Long? = null,
    /** For logs. The wording may change between versions. */
    public val detail: String? = null,
)

public enum class SelectionReason {
    START,
    SIZE_CHANGED,

    /** The GPU was too slow or the device too hot for a while. */
    SUSTAINED_LOAD,

    /** The previous choice did not build. */
    REJECTED,
}

/** What [AdaptiveShaderEffect] decided. Without a [candidate] the original frames are shown. */
public data class ShaderSelection(
    public val candidate: ShaderCandidate?,
    public val reason: SelectionReason,
    public val inputWidth: Int,
    public val inputHeight: Int,
    /** One entry per candidate, in the given order. */
    public val candidates: List<CandidateReport>,
)

/** What one look at a candidate gave. */
internal sealed interface Measurement {
    data class Timed(val gpuTimeNs: Long, val memoryBytes: Long) : Measurement
    data class OverMemory(val memoryBytes: Long) : Measurement
    data class Unsupported(val reason: String, val final: Boolean = false) : Measurement
    data object Inactive : Measurement
}

/**
 * Takes the first candidate that fits. Without one, takes the last that has no known time, because
 * the order suggests that it is the lightest.
 *
 * [known] gives what is known already, and [measure] may give null when there is no time for it.
 */
internal fun selectCandidate(
    candidates: List<ShaderCandidate>,
    limitNs: Long,
    maxBytes: Long,
    overloaded: Set<ShaderCandidate> = emptySet(),
    known: (ShaderCandidate) -> Measurement?,
    measure: (ShaderCandidate) -> Measurement? = { null },
): List<CandidateReport> {
    var found = false
    val reports = candidates.map { candidate ->
        when {
            found -> CandidateReport(candidate, CandidateStatus.NOT_NEEDED)
            candidate in overloaded -> CandidateReport(candidate, CandidateStatus.OVERLOADED)
            else -> report(candidate, known(candidate) ?: measure(candidate), limitNs, maxBytes)
                .also { found = it.status == CandidateStatus.SELECTED }
        }
    }
    val guess = if (found) -1 else reports.indexOfLast { it.status == CandidateStatus.NOT_MEASURED }
    return reports.mapIndexed { index, report ->
        if (index == guess) report.copy(status = CandidateStatus.SELECTED, detail = "not measured") else report
    }
}

private fun report(candidate: ShaderCandidate, result: Measurement?, limitNs: Long, maxBytes: Long): CandidateReport =
    when (result) {
        null -> CandidateReport(candidate, CandidateStatus.NOT_MEASURED)
        is Measurement.Unsupported -> CandidateReport(candidate, CandidateStatus.UNSUPPORTED, detail = result.reason)
        is Measurement.OverMemory -> CandidateReport(candidate, CandidateStatus.OVER_MEMORY, memoryBytes = result.memoryBytes)
        Measurement.Inactive -> CandidateReport(candidate, CandidateStatus.INACTIVE)
        is Measurement.Timed -> CandidateReport(
            candidate,
            when {
                result.memoryBytes > maxBytes -> CandidateStatus.OVER_MEMORY
                result.gpuTimeNs > limitNs -> CandidateStatus.TOO_SLOW
                else -> CandidateStatus.SELECTED
            },
            result.gpuTimeNs, result.memoryBytes,
        )
    }
