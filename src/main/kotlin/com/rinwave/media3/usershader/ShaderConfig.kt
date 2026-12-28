package com.rinwave.media3.usershader

import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi

/**
 * How shaders run: the output size, limits, optimizations and measurements. Immutable, so it can be
 * stored and shared by [UserShaderGlEffect], [UserShaderImageProcessor] and [AdaptiveShaderEffect].
 * Create it with [shaderConfig] or a [Builder].
 *
 * An effect copies the values when it is created. Its own properties of the same name start with
 * them. To change a setting during playback, create a new effect.
 *
 * Images have no frame rate or output pool, so [UserShaderImageProcessor] ignores [framePacing],
 * [outputBufferCount] and [directRenderingEnabled]. [AdaptiveShaderEffect] rejects what it does not
 * support, see there.
 */
@UnstableApi
public class ShaderConfig private constructor(builder: Builder) {
    /** The size the picture is finally shown at, as in [UserShaderGlEffect]. Null means unknown. */
    public val targetSize: Size? = builder.targetSize

    /** Resizes the picture to [targetSize], which it needs. See [UserShaderGlEffect.scaler]. */
    public val scaler: ShaderScaler? = builder.scaler

    /** Stores compiled programs for the next start. */
    public val programCache: ShaderProgramCache? = builder.programCache

    /** See [UserShaderGlEffect.computePrecision]. */
    public val computePrecision: ComputePrecision = builder.computePrecision

    /** See [UserShaderGlEffect.framePacing]. */
    public val framePacing: FramePacing = builder.framePacing

    /** See [UserShaderGlEffect.outputBufferCount]. */
    public val outputBufferCount: Int = builder.outputBufferCount

    /** See [ShaderDiagnostics.maxGraphBytes]. */
    public val maxGraphBytes: Long = builder.maxGraphBytes

    /** See [ShaderDiagnostics.passMergingEnabled]. */
    public val passMergingEnabled: Boolean = builder.passMergingEnabled

    /** See [ShaderDiagnostics.lumaPackingEnabled]. */
    public val lumaPackingEnabled: Boolean = builder.lumaPackingEnabled

    /** See [ShaderDiagnostics.narrowTargetsEnabled]. */
    public val narrowTargetsEnabled: Boolean = builder.narrowTargetsEnabled

    /** See [ShaderDiagnostics.directRenderingEnabled]. */
    public val directRenderingEnabled: Boolean = builder.directRenderingEnabled

    /** See [ShaderDiagnostics.profilingEnabled]. */
    public val profilingEnabled: Boolean = builder.profilingEnabled

    /** See [ShaderDiagnostics.passProfilingEnabled]. */
    public val passProfilingEnabled: Boolean = builder.passProfilingEnabled

    /** See [ShaderDiagnostics.hostProfilingEnabled]. */
    public val hostProfilingEnabled: Boolean = builder.hostProfilingEnabled

    /** See [ShaderDiagnostics.pipelineProfilingEnabled]. */
    public val pipelineProfilingEnabled: Boolean = builder.pipelineProfilingEnabled

    /** See [ShaderDiagnostics.tracingEnabled]. */
    public val tracingEnabled: Boolean = builder.tracingEnabled

    init {
        require(targetSize == null || (targetSize.width > 0 && targetSize.height > 0)) {
            "targetSize must be positive, was $targetSize"
        }
        require(scaler == null || targetSize != null) { "a scaler needs a targetSize" }
        require(outputBufferCount in 1..3) { "outputBufferCount must be 1, 2 or 3" }
        require(maxGraphBytes >= 0) { "maxGraphBytes must not be negative, was $maxGraphBytes" }
    }

    /** A builder that starts with these values. */
    public fun buildUpon(): Builder = Builder().also {
        it.targetSize = targetSize
        it.scaler = scaler
        it.programCache = programCache
        it.computePrecision = computePrecision
        it.framePacing = framePacing
        it.outputBufferCount = outputBufferCount
        it.maxGraphBytes = maxGraphBytes
        it.passMergingEnabled = passMergingEnabled
        it.lumaPackingEnabled = lumaPackingEnabled
        it.narrowTargetsEnabled = narrowTargetsEnabled
        it.directRenderingEnabled = directRenderingEnabled
        it.profilingEnabled = profilingEnabled
        it.passProfilingEnabled = passProfilingEnabled
        it.hostProfilingEnabled = hostProfilingEnabled
        it.pipelineProfilingEnabled = pipelineProfilingEnabled
        it.tracingEnabled = tracingEnabled
    }

    private val values: Map<String, Any?>
        get() = linkedMapOf(
            "targetSize" to targetSize,
            "scaler" to scaler,
            "programCache" to programCache,
            "computePrecision" to computePrecision,
            "framePacing" to framePacing,
            "outputBufferCount" to outputBufferCount,
            "maxGraphBytes" to maxGraphBytes,
            "passMergingEnabled" to passMergingEnabled,
            "lumaPackingEnabled" to lumaPackingEnabled,
            "narrowTargetsEnabled" to narrowTargetsEnabled,
            "directRenderingEnabled" to directRenderingEnabled,
            "profilingEnabled" to profilingEnabled,
            "passProfilingEnabled" to passProfilingEnabled,
            "hostProfilingEnabled" to hostProfilingEnabled,
            "pipelineProfilingEnabled" to pipelineProfilingEnabled,
            "tracingEnabled" to tracingEnabled,
        )

    override fun equals(other: Any?): Boolean = other is ShaderConfig && other.values == values
    override fun hashCode(): Int = values.hashCode()
    override fun toString(): String = "ShaderConfig$values"

    /** Starts with the defaults. The properties are described in [ShaderConfig]. */
    public class Builder {
        public var targetSize: Size? = null
        public var scaler: ShaderScaler? = null
        public var programCache: ShaderProgramCache? = null
        public var computePrecision: ComputePrecision = ComputePrecision.HIGH
        public var framePacing: FramePacing = FramePacing.Original
        public var outputBufferCount: Int = 1
        public var maxGraphBytes: Long = Long.MAX_VALUE
        public var passMergingEnabled: Boolean = false
        public var lumaPackingEnabled: Boolean = true
        public var narrowTargetsEnabled: Boolean = true
        public var directRenderingEnabled: Boolean = true
        public var profilingEnabled: Boolean = false
        public var passProfilingEnabled: Boolean = false
        public var hostProfilingEnabled: Boolean = false
        public var pipelineProfilingEnabled: Boolean = false
        public var tracingEnabled: Boolean = false

        /** @throws IllegalArgumentException if a value is out of range, or a scaler has no target size */
        public fun build(): ShaderConfig = ShaderConfig(this)
    }
}

/** `shaderConfig { targetSize = Size(2560, 1440) }` */
@UnstableApi
@JvmSynthetic
public fun shaderConfig(
    // Lint overlooks the annotation of the function for this receiver, and @SuppressLint too.
    //noinspection UnsafeOptInUsageError
    configure: ShaderConfig.Builder.() -> Unit,
): ShaderConfig =
    ShaderConfig.Builder().apply(configure).build()

/** Diagnostics whose options start with the values of [config]. */
@UnstableApi
internal fun shaderDiagnostics(config: ShaderConfig) = ShaderDiagnostics().apply {
    maxGraphBytes = config.maxGraphBytes
    passMergingEnabled = config.passMergingEnabled
    lumaPackingEnabled = config.lumaPackingEnabled
    narrowTargetsEnabled = config.narrowTargetsEnabled
    directRenderingEnabled = config.directRenderingEnabled
    profilingEnabled = config.profilingEnabled
    passProfilingEnabled = config.passProfilingEnabled
    hostProfilingEnabled = config.hostProfilingEnabled
    pipelineProfilingEnabled = config.pipelineProfilingEnabled
    tracingEnabled = config.tracingEnabled
}
