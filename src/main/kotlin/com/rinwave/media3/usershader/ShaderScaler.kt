package com.rinwave.media3.usershader

/**
 * Resizes the frame to the target size between the `PREKERNEL` and `POSTKERNEL` hooks, as the scaler
 * of mpv does. Hooks from `POSTKERNEL` on then run at the target size, and the output has that size.
 *
 * It works on the values as they are, without linear light. A frame that already has the target size
 * is left alone.
 */
public sealed interface ShaderScaler {
    /** One linear read. The fastest, soft when it enlarges, and it skips pixels below half the size. */
    public data object Bilinear : ShaderScaler

    /** Catmull-Rom, sharper than [Bilinear]. Averages all pixels when it shrinks the frame. */
    public data object Bicubic : ShaderScaler

    /** Lanczos with three lobes. The sharpest filter here, with slight ringing. Averages all pixels when it shrinks the frame. */
    public data object Lanczos : ShaderScaler

    /**
     * Snapdragon Game Super Resolution 1, which follows edges and sharpens. Made for SDR and for
     * enlarging up to about 2x. A frame that has to shrink in either direction uses [Bicubic].
     *
     * @property sharpness from 1 to 8, as `EdgeSharpness` in the original
     */
    public data class Sgsr(public val sharpness: Float = 2f) : ShaderScaler {
        init {
            require(sharpness in 1f..8f) { "sharpness must be between 1 and 8, was $sharpness" }
        }
    }

    /**
     * Your own filter. [glsl] defines `vec4 hook()`, which returns the colour of one output pixel and
     * reads the frame through the symbols of a pass that binds `MAIN`: `MAIN_tex(MAIN_pos)`,
     * `MAIN_texOff`, `MAIN_size`, `MAIN_pt`, `target_size` and the others. `MAIN_pos` already includes
     * the shift from `//!OFFSET`. Parameters and textures of the shader chain are not available.
     *
     * A filter with several passes can be an ordinary shader that hooks `MAIN` and sets
     * `//!WIDTH OUTPUT.w` and `//!HEIGHT OUTPUT.h`.
     */
    public data class Custom(public val glsl: String) : ShaderScaler {
        init {
            require(glsl.isNotBlank()) { "glsl must not be blank" }
        }
    }
}
