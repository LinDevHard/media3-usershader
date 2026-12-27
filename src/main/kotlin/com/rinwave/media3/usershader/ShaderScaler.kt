package com.rinwave.media3.usershader

import kotlin.math.ceil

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

/** One draw of a [ShaderScaler] that reads [bind]. */
internal data class ScalerStep(
    val desc: String,
    val bind: String,
    val save: String,
    val width: Int,
    val height: Int,
    val body: String,
)

/** Generates the draws of a scaler. Sizes and shifts are constants in them, because the plan is fixed. */
internal object ScalerPasses {
    /** Holds the frame between the two directions of a separable filter. */
    private const val HALF = "us_scaler_half"

    /** What takes a frame of [from] with an accumulated `//!OFFSET` of [offset] to the size [to]. */
    fun plan(scaler: ShaderScaler, from: Pair<Int, Int>, to: Pair<Int, Int>, offset: Pair<Float, Float>, gather: Boolean): List<ScalerStep> {
        fun single(name: String, body: String) = listOf(
            ScalerStep("<scale-$name>", ShaderStages.MAIN, ShaderStages.POST, to.first, to.second, shifted(offset) + body),
        )
        return when (scaler) {
            ShaderScaler.Bilinear -> single("bilinear", "vec4 hook() { return MAIN_tex(MAIN_pos); }")
            ShaderScaler.Bicubic -> separable("bicubic", 2, CATMULL_ROM, from, to, offset)
            ShaderScaler.Lanczos -> separable("lanczos", 3, LANCZOS, from, to, offset)
            is ShaderScaler.Sgsr ->
                if (to.first < from.first || to.second < from.second) {
                    plan(ShaderScaler.Bicubic, from, to, offset, gather)
                } else {
                    single("sgsr", sgsrBody(scaler.sharpness, gather))
                }
            is ShaderScaler.Custom -> single("custom", scaler.glsl)
        }
    }

    private fun shifted(offset: Pair<Float, Float>): String {
        val (x, y) = offset
        if (x == 0f && y == 0f) return ""
        return "#undef MAIN_pos\n#define MAIN_pos (v_texcoord + vec2($x, $y) * MAIN_pt)\n"
    }

    /** Filters the columns, then the rows. Leaves out a direction in which nothing changes. */
    private fun separable(
        name: String, radius: Int, kernel: String,
        from: Pair<Int, Int>, to: Pair<Int, Int>, offset: Pair<Float, Float>,
    ): List<ScalerStep> {
        val horizontal = from.first != to.first || offset.first != 0f
        val vertical = from.second != to.second || offset.second != 0f
        val steps = mutableListOf<ScalerStep>()
        if (horizontal) {
            steps += ScalerStep(
                "<scale-$name-x>", ShaderStages.MAIN, if (vertical) HALF else ShaderStages.POST, to.first, from.second,
                axisBody(ShaderStages.MAIN, 'x', radius, kernel, from.first, to.first, offset.first),
            )
        }
        if (vertical) {
            val bind = if (horizontal) HALF else ShaderStages.MAIN
            steps += ScalerStep(
                "<scale-$name-y>", bind, ShaderStages.POST, to.first, to.second,
                axisBody(bind, 'y', radius, kernel, from.second, to.second, offset.second),
            )
        }
        return steps
    }

    /** A wider kernel when the frame shrinks keeps detail from turning into false patterns. */
    private fun axisBody(bind: String, axis: Char, radius: Int, kernel: String, from: Int, to: Int, offset: Float): String {
        val stretch = maxOf(1f, from.toFloat() / to)
        val reach = ceil(radius * stretch).toInt()
        val texel = if (axis == 'x') "ivec2(at, int(gl_FragCoord.y))" else "ivec2(int(gl_FragCoord.x), at)"
        return """
$kernel
vec4 hook() {
  float center = gl_FragCoord.$axis * ${from.toFloat()} / ${to.toFloat()} + ($offset) - 0.5;
  float first = floor(center);
  vec4 sum = vec4(0.0);
  float total = 0.0;
  for (int i = ${1 - reach}; i <= $reach; i++) {
    float weight = scaler_kernel(abs(first - center + float(i)) / $stretch);
    int at = clamp(int(first) + i, 0, ${from - 1});
    sum += weight * texelFetch(${bind}_raw, $texel, 0);
    total += weight;
  }
  return sum / total;
}
"""
    }

    private const val CATMULL_ROM = """
float scaler_kernel(float x) {
  if (x < 1.0) return (1.5 * x - 2.5) * x * x + 1.0;
  if (x < 2.0) return ((-0.5 * x + 2.5) * x - 4.0) * x + 2.0;
  return 0.0;
}"""

    private const val LANCZOS = """
float scaler_kernel(float x) {
  if (x < 1e-4) return 1.0;
  if (x >= 3.0) return 0.0;
  float a = 3.14159265 * x;
  return 3.0 * sin(a) * sin(a / 3.0) / (a * a);
}"""

    /** The four green values around a corner between texels, in the order of `textureGather`. */
    private const val GATHER_GREEN = "vec4 sgsr_green(vec2 corner) { return MAIN_gather(corner * MAIN_pt, 1); }"
    private const val FETCH_GREEN = """
float sgsr_texel(ivec2 at) { return texelFetch(MAIN_raw, clamp(at, ivec2(0), ivec2(MAIN_size) - 1), 0).g; }
vec4 sgsr_green(vec2 corner) {
  ivec2 at = ivec2(corner);
  return vec4(sgsr_texel(at + ivec2(-1, 0)), sgsr_texel(at), sgsr_texel(at + ivec2(0, -1)), sgsr_texel(at - 1));
}"""

    private fun sgsrBody(sharpness: Float, gather: Boolean) = """
// Snapdragon Game Super Resolution 1, adapted.
// Copyright (c) 2023, Qualcomm Innovation Center, Inc. All rights reserved.
// SPDX-License-Identifier: BSD-3-Clause
${if (gather) GATHER_GREEN else FETCH_GREEN}
vec2 sgsr_weight(float dx, float dy, float value, vec3 edge) {
  float along = dx * edge.z + dy * edge.y;
  float x = dx * dx + dy * dy + along * along * (clamp(value * value * edge.x, 0.0, 1.0) * 0.7 - 1.0);
  float a = x - 4.0;
  float w = (x * a - a) * a * a;
  return vec2(w, w * value);
}
vec4 hook() {
  vec4 color = MAIN_tex(MAIN_pos);
  vec2 position = MAIN_pos * MAIN_size + vec2(-0.5, 0.5);
  vec2 corner = floor(position);
  vec2 p = position - corner;
  vec4 left = sgsr_green(corner);
  if (abs(left.z - left.y) + abs(color.g - left.y) + abs(color.g - left.z) <= 8.0 / 255.0) return color;

  vec4 right = sgsr_green(corner + vec2(2.0, 0.0));
  vec4 around = vec4(sgsr_green(corner + vec2(1.0, -1.0)).wz, sgsr_green(corner + vec2(1.0, 1.0)).yx);
  float mean = (left.y + left.z + right.x + right.w) * 0.25;
  left -= mean;
  right -= mean;
  around -= mean;
  float spread = 10.14185 / max(dot(abs(left) + abs(right) + abs(around), vec4(1.0)), 1e-5);
  float rising = right.x - left.z;
  float falling = right.w - left.y;
  vec2 delta = vec2(rising + falling, rising - falling);
  vec3 edge = vec3(spread * spread, delta * inversesqrt(dot(delta, delta) + 3.07574e-05));

  vec2 sum = sgsr_weight(p.x, p.y + 1.0, around.x, edge)
      + sgsr_weight(p.x - 1.0, p.y + 1.0, around.y, edge)
      + sgsr_weight(p.x - 1.0, p.y - 2.0, around.z, edge)
      + sgsr_weight(p.x, p.y - 2.0, around.w, edge)
      + sgsr_weight(p.x + 1.0, p.y - 1.0, left.x, edge)
      + sgsr_weight(p.x, p.y - 1.0, left.y, edge)
      + sgsr_weight(p.x, p.y, left.z, edge)
      + sgsr_weight(p.x + 1.0, p.y, left.w, edge)
      + sgsr_weight(p.x - 1.0, p.y - 1.0, right.x, edge)
      + sgsr_weight(p.x - 2.0, p.y - 1.0, right.y, edge)
      + sgsr_weight(p.x - 2.0, p.y, right.z, edge)
      + sgsr_weight(p.x - 1.0, p.y, right.w, edge);
  float low = min(min(left.y, left.z), min(right.x, right.w));
  float high = max(max(left.y, left.z), max(right.x, right.w));
  float change = clamp($sharpness * sum.y / sum.x, low, high) - (color.g - mean);
  return vec4(clamp(color.rgb + clamp(change, -23.0 / 255.0, 23.0 / 255.0), 0.0, 1.0), color.a);
}
"""
}
