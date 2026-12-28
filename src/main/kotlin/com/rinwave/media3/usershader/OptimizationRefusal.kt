package com.rinwave.media3.usershader

/**
 * What the library may do to a graph besides running it as written.
 *
 * New values may come in a minor version, so give a `when` an `else`. 0.5.0 added [NARROW_TARGETS].
 */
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
