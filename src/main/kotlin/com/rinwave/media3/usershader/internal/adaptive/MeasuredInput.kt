package com.rinwave.media3.usershader.internal.adaptive

import android.opengl.GLES30.*
import com.rinwave.media3.usershader.internal.gl.FragmentProgram
import com.rinwave.media3.usershader.internal.gl.ResourceScope
import com.rinwave.media3.usershader.internal.gl.compileShaderProgram

/** A picture to measure with. [draw] fills the bound framebuffer, whose viewport is set. */
internal class MeasuredInput(val name: String, val draw: () -> Unit)

/**
 * Pictures that lead a shader with branches down different paths: a flat colour, a drawing with outlines,
 * a detailed film frame, and noise next to gradients. They are drawn, because real frames would have to
 * ship with the library. `MeasuredInputTest` compares them with real ones.
 */
internal fun sampleInputs(): List<MeasuredInput> {
    val program = FragmentProgram(
        compileShaderProgram(listOf(GL_VERTEX_SHADER to VERTEX, GL_FRAGMENT_SHADER to FRAGMENT)),
        ResourceScope(),
    )
    val kind = glGetUniformLocation(program.id, "uKind")
    return listOf("flat", "drawing", "film", "noise").mapIndexed { index, name ->
        MeasuredInput(name) {
            glUseProgram(program.id)
            glUniform1i(kind, index)
            program.draw()
        }
    }
}

private const val VERTEX = """#version 300 es
in vec4 a_position;
void main() { gl_Position = a_position; }
"""

private const val FRAGMENT = """#version 300 es
precision highp float;
precision highp int;
uniform int uKind;
out vec4 frag_out;

vec3 hash(uvec2 p) {
  uvec3 v = uvec3(p, p.x ^ 0x9e3779b9u) * 1664525u + 1013904223u;
  v.x += v.y * v.z; v.y += v.z * v.x; v.z += v.x * v.y;
  v ^= v >> 16u;
  v.x += v.y * v.z; v.y += v.z * v.x; v.z += v.x * v.y;
  return vec3(v >> 8u) / 16777215.0;
}

vec3 smoothNoise(vec2 p) {
  uvec2 i = uvec2(floor(p));
  vec2 f = smoothstep(0.0, 1.0, fract(p));
  return mix(
    mix(hash(i), hash(i + uvec2(1u, 0u)), f.x),
    mix(hash(i + uvec2(0u, 1u)), hash(i + uvec2(1u, 1u)), f.x), f.y);
}

// Flat areas with dark outlines two or three pixels wide.
vec3 drawing(vec2 p) {
  const float cell = 72.0;
  vec2 base = floor(p / cell) + 1.0;
  float nearest = 1e9;
  float second = 1e9;
  vec3 colour = vec3(0.0);
  for (int y = -1; y <= 1; y++) for (int x = -1; x <= 1; x++) {
    vec2 at = base + vec2(x, y);
    vec3 random = hash(uvec2(at));
    float d = distance(p, (at - 1.0 + random.xy) * cell);
    if (d < nearest) { second = nearest; nearest = d; colour = 0.3 + 0.6 * random.zxy; }
    else second = min(second, d);
  }
  return mix(vec3(0.05), colour, smoothstep(1.5, 3.5, second - nearest));
}

// Shapes of every size down to single pixels, with a little grain.
vec3 film(vec2 p) {
  vec3 sum = vec3(0.0);
  float weight = 0.5;
  for (float size = 128.0; size >= 2.0; size *= 0.5) {
    sum += weight * smoothNoise(p / size);
    weight *= 0.6;
  }
  return clamp((sum - 0.6) * 1.6 + 0.5 + 0.04 * (hash(uvec2(p)) - 0.5), 0.0, 1.0);
}

void main() {
  vec2 p = floor(gl_FragCoord.xy);
  vec3 colour = vec3(0.3, 0.5, 0.8);
  if (uKind == 1) colour = drawing(p);
  else if (uKind == 2) colour = film(p);
  else if (uKind == 3) colour = (int(p.y) / 64) % 2 == 0 ? hash(uvec2(p)) : vec3(fract(p.x / 512.0), fract(p.y / 256.0), 0.5);
  frag_out = vec4(colour, 1.0);
}
"""
