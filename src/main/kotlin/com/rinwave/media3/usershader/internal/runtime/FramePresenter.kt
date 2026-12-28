@file:OptIn(UnstableApi::class)

package com.rinwave.media3.usershader.internal.runtime

import android.opengl.GLES20
import androidx.annotation.OptIn
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.UnstableApi
import com.rinwave.media3.usershader.internal.gl.FragmentProgram
import com.rinwave.media3.usershader.internal.gl.ResourceScope
import com.rinwave.media3.usershader.internal.gl.StageSource
import com.rinwave.media3.usershader.internal.glsl.ShaderPreamble
import com.rinwave.media3.usershader.internal.optimization.split

/**
 * Draws the result of a graph into the framebuffer of Media3, or with [comparison] the original on the
 * left of the fraction that it returns.
 */
internal class FramePresenter(
    /** The program for these stages. The presenter owns it. */
    link: (List<StageSource>) -> Int,
    scope: ResourceScope,
    private val comparison: (() -> Float)?,
    private val presented: TexRef,
    offsetX: Float,
    offsetY: Float,
) {
    private val program = FragmentProgram(
        link(
            listOf(
                StageSource(GLES20.GL_VERTEX_SHADER, ShaderPreamble.VERTEX_SHADER),
                StageSource(GLES20.GL_FRAGMENT_SHADER, if (comparison == null) PRESENT_FRAGMENT else COMPARE_FRAGMENT),
            ),
        ),
        scope,
    )
    private var splitLocation = -1

    init {
        GLES20.glUseProgram(program.id)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(program.id, PRESENT_SAMPLER), 0)
        if (comparison != null) {
            GLES20.glUniform1i(GLES20.glGetUniformLocation(program.id, "uOriginal"), 1)
            splitLocation = GLES20.glGetUniformLocation(program.id, "uSplit")
        }
        setVec2IfActive(program.id, PRESENT_OFFSET, offsetX, offsetY)
    }

    fun draw(original: Int, framebuffer: Int) {
        GlUtil.focusFramebufferUsingCurrentContext(framebuffer, presented.width, presented.height)
        GLES20.glUseProgram(program.id)
        if (comparison != null) {
            val split = comparison()
            GLES20.glUniform1f(splitLocation, if (split.isFinite()) split.coerceIn(0f, 1f) else 0.5f)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, original)
        }
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, presented.texId)
        program.draw()
    }

    private companion object {
        const val PRESENT_SAMPLER = "uTex"
        const val PRESENT_OFFSET = "uOffset"

        /**
         * Undoes `//!OFFSET`, given in pixels, with a bicubic filter. A bilinear read half a pixel
         * away averages neighbours and blurs the picture. The two middle weights of each axis are
         * positive, so one bilinear read covers both and nine reads cover the 4x4 texels.
         *
         * Without a shift the frame has the size of the output, so its pixels are fetched. A filtered
         * read at their centres mixes in the neighbours on Adreno 730.
         */
        const val PRESENT_SAMPLE = """
uniform sampler2D uTex;
uniform vec2 uOffset;
vec3 presented(vec2 uv) {
  if (uOffset == vec2(0.0)) return texelFetch(uTex, ivec2(gl_FragCoord.xy), 0).rgb;
  vec2 size = vec2(textureSize(uTex, 0));
  vec2 texel = floor(uv * size) + floor(uOffset) + 0.5;
  vec2 t = fract(uOffset);
  vec2 before = -0.75 * t * (1.0 - t) * (1.0 - t);
  vec2 first = (1.25 * t - 2.25) * t * t + 1.0;
  vec2 after = -0.75 * t * t * (1.0 - t);
  vec2 middle = 1.0 - before - after;
  vec2 a = (texel - 1.0) / size;
  vec2 b = (texel + (middle - first) / middle) / size;
  vec2 c = (texel + 2.0) / size;
  return
    before.y * (before.x * texture(uTex, a).rgb + middle.x * texture(uTex, vec2(b.x, a.y)).rgb +
      after.x * texture(uTex, vec2(c.x, a.y)).rgb) +
    middle.y * (before.x * texture(uTex, vec2(a.x, b.y)).rgb + middle.x * texture(uTex, b).rgb +
      after.x * texture(uTex, vec2(c.x, b.y)).rgb) +
    after.y * (before.x * texture(uTex, vec2(a.x, c.y)).rgb + middle.x * texture(uTex, vec2(b.x, c.y)).rgb +
      after.x * texture(uTex, c).rgb);
}
"""

        const val COMPARE_FRAGMENT = """#version 300 es
precision highp float;
$PRESENT_SAMPLE
uniform sampler2D uOriginal;
uniform float uSplit;
in vec2 v_texcoord;
out vec4 frag_out;
void main() {
  vec3 original = texture(uOriginal, v_texcoord).rgb;
  vec3 processed = presented(v_texcoord);
  frag_out = vec4(mix(original, processed, step(uSplit, v_texcoord.x)), 1.0);
}
"""

        const val PRESENT_FRAGMENT = """#version 300 es
precision highp float;
$PRESENT_SAMPLE
in vec2 v_texcoord;
out vec4 frag_out;
void main() {
  frag_out = vec4(presented(v_texcoord), 1.0);
}
"""
    }
}

internal fun setVec2IfActive(programId: Int, name: String, x: Float, y: Float) {
    val location = GLES20.glGetUniformLocation(programId, name)
    if (location >= 0) GLES20.glUniform2f(location, x, y)
}
