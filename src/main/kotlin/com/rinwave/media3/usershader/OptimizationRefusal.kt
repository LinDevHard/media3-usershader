package com.rinwave.media3.usershader

/** What the library may do to a graph besides running it as written. */
public enum class ShaderOptimization {
    /** [ShaderDiagnostics.lumaPackingEnabled] */
    LUMA_PACKING,

    /** [ShaderDiagnostics.passMergingEnabled] */
    PASS_MERGING,

    /** [ShaderDiagnostics.narrowTargetsEnabled] */
    NARROW_TARGETS,

    /** [UserShaderGlEffect.computePrecision] */
    COMPUTE_PRECISION,

    /** [UserShaderGlEffect.programCache] */
    PROGRAM_CACHE,
}

/** Why a requested [optimization] was not applied, or not to every pass. */
public data class OptimizationRefusal(
    public val optimization: ShaderOptimization,
    /** The description of the pass that it concerns. Null when it concerns the whole graph. */
    public val pass: String?,
    /** For logs and bug reports. The wording may change between versions. */
    public val reason: String,
)

/** Gets the pass that prevents an optimization, if it is a single one, and the reason. */
internal typealias OnRefused = (pass: PlannedPass?, reason: String) -> Unit
