package com.rinwave.media3.usershader.internal.parser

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
