package com.rinwave.media3.usershader

/**
 * Float precision of the convolutions in `//!COMPUTE` passes. Coordinates, sizes, indices,
 * colour conversions and everything the library cannot classify are `highp` in every mode.
 *
 * New values may come in a minor version, so give a `when` an `else`.
 */
public enum class ComputePrecision {
    /** Everything in `highp`, as mpv computes. */
    HIGH,

    /** Feature maps are `mediump` in workgroup memory only. All arithmetic stays `highp`. */
    MIXED_STORAGE,

    /**
     * Whole convolutions in `mediump`: feature maps, products with the weights and sums.
     * Rounding errors add up. A pass where one of them needs `highp` gets [MIXED_STORAGE].
     */
    MIXED,
}
