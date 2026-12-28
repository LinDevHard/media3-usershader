package com.rinwave.media3.usershader

/** A shader chain failed to parse/plan/build; the runtime degrades to passthrough. */
public open class UserShaderException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/**
 * The GPU reset and took this GL context with it, usually because one pass ran for too long.
 * The player or [UserShaderImageProcessor] cannot draw any more, even with other effects.
 * Release it, create a new one and choose a lighter shader. A player reports this exception as
 * a cause of its `PlaybackException`.
 */
public class GpuContextLostException internal constructor(message: String) : UserShaderException(message)

/**
 * Everything parsed out of one (or several merged) mpv user-shader `.glsl` files:
 * the hook passes plus the auxiliary `//!TEXTURE`, `//!BUFFER` and `//!PARAM` blocks.
 */
@ConsistentCopyVisibility
public data class ShaderDocument internal constructor(
    internal val passes: List<UserShaderPass>,
    internal val textures: List<ShaderTexture>,
    internal val buffers: List<ShaderBuffer>,
    /** Tunable `//!PARAM` blocks of every merged file, in order. */
    public val params: List<ShaderParam>,
) {
    internal val dynamicNames: Set<String> by lazy { findDynamicNames() }

    /** Number of hook passes; an empty document makes [UserShaderGlEffect] a no-op. */
    public val passCount: Int get() = passes.size

    public val isEmpty: Boolean get() = passes.isEmpty()

    /**
     * A copy of this document with fixed values for its own `//!PARAM` blocks, by name. Other files
     * of a [merge] keep theirs, even under the same name. A later call replaces earlier values.
     *
     * The values stay fixed: neither the `paramValues` of an effect nor its live `parameters` change
     * them. Set a value there instead if it has to change during playback.
     *
     * @throws IllegalArgumentException if a name is not in [params] or a value is not finite
     */
    public fun withParameters(values: Map<String, Float>): ShaderDocument {
        for ((name, value) in values) {
            require(params.any { it.name == name }) {
                "Unknown shader parameter: $name, declared: ${params.map { it.name }.distinct()}"
            }
            require(value.isFinite()) { "Non-finite shader parameter: $name" }
        }
        return copy(
            passes = passes.map { pass ->
                val own = (pass.parameters ?: params).mapTo(mutableSetOf()) { it.name }
                pass.copy(parameterValues = pass.parameterValues + values.filterKeys { it in own })
            },
        )
    }

    /** [withParameters] for a few values: `sharpen.withParameters("SHARPENING" to 0.6f)`. */
    public fun withParameters(vararg values: Pair<String, Float>): ShaderDocument = withParameters(values.toMap())

    public companion object {
        public val EMPTY: ShaderDocument = ShaderDocument(emptyList(), emptyList(), emptyList(), emptyList())

        internal fun of(passes: List<UserShaderPass>): ShaderDocument =
            ShaderDocument(passes, emptyList(), emptyList(), emptyList())

        /**
         * Concatenates several files of a chain into one document, preserving order.
         * Use [withParameters] to set the parameters of one file.
         */
        public fun merge(vararg documents: ShaderDocument): ShaderDocument = merge(documents.asList())

        /**
         * Concatenates several files of a chain into one document, preserving order.
         * [parameterValues] holds per-file `//!PARAM` overrides, index-aligned with [documents].
         * Unknown names and surplus maps are ignored. [withParameters] rejects them.
         */
        public fun merge(
            documents: List<ShaderDocument>,
            parameterValues: List<Map<String, Float>> = emptyList(),
        ): ShaderDocument = ShaderDocument(
            passes = documents.flatMapIndexed { index, document ->
                document.passes.map { pass ->
                    pass.copy(
                        parameters = pass.parameters ?: document.params,
                        parameterValues = parameterValues.getOrElse(index) { emptyMap() } + pass.parameterValues,
                    )
                }
            },
            textures = documents.flatMap { it.textures },
            buffers = documents.flatMap { it.buffers },
            params = documents.flatMap { it.params },
        )
    }
}

/**
 * A `//!TEXTURE <name>` block — a custom texture with optional embedded contents
 * (`//!SIZE/FORMAT/FILTER/BORDER/STORAGE` directives; the block body is the texel
 * data as one hex string, absent for `STORAGE` images).
 */
internal data class ShaderTexture(
    val name: String,
    val width: Int,
    val height: Int?,
    val depth: Int?,
    /** Raw format token from the shader (`rgba16f`, `rg16hf`, `r32f`, …). */
    val format: String,
    /** `//!FILTER LINEAR` (default is `NEAREST`). */
    val filterLinear: Boolean,
    /** Raw `//!BORDER` token: `CLAMP` (default), `REPEAT` or `MIRROR`. */
    val border: String,
    /** `//!STORAGE` — bound as a read-write storage image instead of a sampler. */
    val storage: Boolean,
    /** Texel data decoded from the hex body; null for storage images. */
    val data: ByteArray?,
) {
    /** Three `//!SIZE` values declare a `sampler3D`, even with a single slice. */
    val isVolume: Boolean get() = depth != null

    /** Null when the count does not fit in a Long. */
    val texelCount: Long?
        get() {
            val layer = width.toLong() * (height ?: 1)
            val slices = depth ?: 1
            return if (layer > Long.MAX_VALUE / slices) null else layer * slices
        }

    override fun equals(other: Any?): Boolean = other is ShaderTexture && other.name == name
    override fun hashCode(): Int = name.hashCode()
}

/** One `//!VAR <type> <name>` declaration inside a `//!BUFFER` block. */
internal data class BufferVar(val type: String, val name: String)

/** A `//!BUFFER <name>` block — a uniform (or, with `//!STORAGE`, shader-storage) buffer. */
internal data class ShaderBuffer(
    val name: String,
    val vars: List<BufferVar>,
    val storage: Boolean,
    /** Initial contents from the hex body; null leaves the buffer zeroed. */
    val data: ByteArray? = null,
) {
    override fun equals(other: Any?): Boolean = other is ShaderBuffer && other.name == name
    override fun hashCode(): Int = name.hashCode()
}

/**
 * A `//!PARAM <name>` block — a tunable parameter usable in GLSL bodies and in RPN
 * expressions. The block body holds the default value, or one option name per
 * line for `TYPE ENUM`: the value is the option's index and the default is 0.
 */
public data class ShaderParam(
    public val name: String,
    public val desc: String,
    /** Scalar GLSL type token: `float`, `int` or `uint`; empty for pure `DEFINE` params. */
    public val type: String,
    /** `TYPE DEFINE` — injected as a preprocessor define instead of a variable. */
    public val define: Boolean,
    public val dynamic: Boolean,
    public val constant: Boolean,
    public val enum: Boolean,
    public val minimum: Float?,
    public val maximum: Float?,
    /** The raw default value (block body). */
    public val default: String,
) {
    /** Numeric default for RPN evaluation (0 when the default is not a number). */
    public val defaultValue: Float get() = default.toFloatOrNull() ?: 0f

    /**
     * Option names of a `TYPE ENUM` parameter. The value of an option is its index. Empty for other
     * types, and when the block holds a single number, which is a plain default value.
     */
    public val optionNames: List<String> get() = if (enum) enumOptions(default) else emptyList()

    /** The value the runtime uses: the override clamped to `//!MINIMUM`/`//!MAXIMUM`, or the default. */
    public fun effective(override: Float?): Float = override
        ?.coerceIn(minimum ?: Float.NEGATIVE_INFINITY, maximum ?: Float.POSITIVE_INFINITY)
        ?: defaultValue
}

internal fun enumOptions(body: String): List<String> =
    if (body.toFloatOrNull() != null) emptyList() else body.lines().map { it.trim() }.filter { it.isNotEmpty() }

/** `//!OFFSET <x y | ALIGN>` — output position shift relative to the hooked stage. */
internal data class PassOffset(val x: Float, val y: Float, val align: Boolean) {
    val isZero: Boolean get() = !align && x == 0f && y == 0f
}

/** `//!COMPUTE <bw> <bh> [<tw> <th>]` — compute-shader block and workgroup sizes. */
internal data class ComputeLayout(
    val blockWidth: Int,
    val blockHeight: Int,
    val threadsWidth: Int,
    val threadsHeight: Int,
)
