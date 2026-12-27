package com.rinwave.media3.usershader

/**
 * One shader that [AdaptiveShaderEffect] may choose, in the precisions that you accept for it.
 * [name] is only for reports.
 *
 * @param allowedPrecisions what may be tried, from the best picture to the least exact. The first that
 *   fits runs. Lower precision is not always faster, and the picture depends on the shader and the GPU
 */
public class ShaderCandidate(
    public val name: String,
    internal val document: ShaderDocument,
    allowedPrecisions: List<ComputePrecision>,
    internal val paramValues: Map<String, Float> = emptyMap(),
) {
    /** With a single precision. */
    public constructor(
        name: String,
        document: ShaderDocument,
        paramValues: Map<String, Float> = emptyMap(),
        computePrecision: ComputePrecision = ComputePrecision.HIGH,
    ) : this(name, document, listOf(computePrecision), paramValues)

    public val allowedPrecisions: List<ComputePrecision> = allowedPrecisions.distinct()

    init {
        require(allowedPrecisions.isNotEmpty()) { "allowedPrecisions must not be empty" }
    }

    /** The first of [allowedPrecisions]. [ShaderSelection.computePrecision] tells which one runs. */
    public val computePrecision: ComputePrecision get() = allowedPrecisions.first()

    /** Live changes, as in [UserShaderGlEffect.parameters]. They apply to every precision. */
    public val parameters: DynamicShaderParameters = DynamicShaderParameters(document)

    /** Everything about the shader that decides its cost, except the precision. */
    private val contents: List<String> by lazy {
        listOf(
            document.passes.toString(),
            // The arrays print as addresses, so they are hashed apart.
            document.textures.joinToString { "${it.copy(data = null)} ${it.data?.contentHashCode()}" },
            document.buffers.joinToString { "${it.copy(data = null)} ${it.data?.contentHashCode()}" },
            document.params.toString(),
            paramValues.toSortedMap().toString(),
        )
    }

    internal fun fingerprint(precision: ComputePrecision): List<String> = contents + precision.name

    /** One per precision that makes a difference: most shaders have nothing to lower. */
    internal val variants: List<ShaderVariant> by lazy {
        val distinct = if (this.allowedPrecisions.size == 1) this.allowedPrecisions else this.allowedPrecisions.distinctBy(::reached)
        distinct.map { ShaderVariant(this, it) }
    }

    /** What every compute pass gets when [requested] is asked for. Compiles nothing. */
    private fun reached(requested: ComputePrecision): List<ComputePrecision> = document.passes.mapNotNull { pass ->
        val layout = pass.compute ?: return@mapNotNull null
        try {
            val source = ShaderPreamble.computeSource(pass, layout, pass.hooks.first(), document, paramValues)
            ConvolutionPrecision.lower(ShaderPreamble.adapt(source), requested).precision
        } catch (_: UserShaderException) {
            // Such a pass does not run in any precision, unless its //!WHEN leaves it out.
            null
        }
    }

    override fun toString(): String = name
}

/** A candidate in one of its precisions. This is what gets measured and chosen. */
internal data class ShaderVariant(val candidate: ShaderCandidate, val precision: ComputePrecision) {
    override fun toString(): String = if (candidate.allowedPrecisions.size == 1) candidate.name else "${candidate.name} $precision"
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

    /**
     * Left out, because the GPU could not keep up with it or with a faster one. Until the next start,
     * or until [AdaptiveShaderEffect.qualityRecoveryEnabled] allows another try.
     */
    OVERLOADED,
}

/**
 * @property gpuTimeNs measured time of one frame, or an estimate from another size after the video size changed
 * @property memoryBytes planned memory as in [ShaderMemoryEstimate.totalBytes]
 */
public class CandidateReport internal constructor(
    public val candidate: ShaderCandidate,
    public val status: CandidateStatus,
    public val gpuTimeNs: Long?,
    public val memoryBytes: Long?,
    /** For logs. The wording may change between versions. */
    public val detail: String?,
    /** The precision that this entry is about, one of [ShaderCandidate.allowedPrecisions]. */
    public val computePrecision: ComputePrecision,
) {
    /** For the first of the allowed precisions. */
    public constructor(
        candidate: ShaderCandidate,
        status: CandidateStatus,
        gpuTimeNs: Long? = null,
        memoryBytes: Long? = null,
        detail: String? = null,
    ) : this(candidate, status, gpuTimeNs, memoryBytes, detail, candidate.computePrecision)

    // Written out, because one more property in a data class would replace the constructor and copy() of 0.4.0.
    public operator fun component1(): ShaderCandidate = candidate
    public operator fun component2(): CandidateStatus = status
    public operator fun component3(): Long? = gpuTimeNs
    public operator fun component4(): Long? = memoryBytes
    public operator fun component5(): String? = detail

    /** Keeps [computePrecision], unless the candidate is another one. */
    public fun copy(
        candidate: ShaderCandidate = this.candidate,
        status: CandidateStatus = this.status,
        gpuTimeNs: Long? = this.gpuTimeNs,
        memoryBytes: Long? = this.memoryBytes,
        detail: String? = this.detail,
    ): CandidateReport = CandidateReport(
        candidate, status, gpuTimeNs, memoryBytes, detail,
        if (candidate === this.candidate) computePrecision else candidate.computePrecision,
    )

    private val values get() = listOf(candidate, status, gpuTimeNs, memoryBytes, detail, computePrecision)

    override fun equals(other: Any?): Boolean = other is CandidateReport && values == other.values
    override fun hashCode(): Int = values.hashCode()
    override fun toString(): String =
        "CandidateReport(candidate=$candidate, status=$status, gpuTimeNs=$gpuTimeNs, memoryBytes=$memoryBytes, " +
            "detail=$detail, computePrecision=$computePrecision)"
}

public enum class SelectionReason {
    START,
    SIZE_CHANGED,

    /** The GPU was too slow or the device too hot for a while. */
    SUSTAINED_LOAD,

    /** The previous choice did not build. */
    REJECTED,

    /** A heavier shader returns after an overload, see [AdaptiveShaderEffect.qualityRecoveryEnabled]. */
    RECOVERED,
}

/** What [AdaptiveShaderEffect] decided. Without a [candidate] the original frames are shown. */
public data class ShaderSelection(
    public val candidate: ShaderCandidate?,
    public val reason: SelectionReason,
    public val inputWidth: Int,
    public val inputHeight: Int,
    /**
     * The candidates in the given order. One with several [ShaderCandidate.allowedPrecisions] has an entry for
     * each, except for those that would run the same programs as an earlier one.
     */
    public val candidates: List<CandidateReport>,
) {
    /** The requested precision of [candidate], or null without one. [ShaderDiagnostics.effectiveComputePrecision] tells what it reached. */
    public val computePrecision: ComputePrecision?
        get() = candidates.find { it.status == CandidateStatus.SELECTED }?.computePrecision
}

/** What one look at a candidate gave. */
internal sealed interface Measurement {
    data class Timed(val gpuTimeNs: Long, val memoryBytes: Long) : Measurement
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
