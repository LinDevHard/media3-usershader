package com.rinwave.media3.usershader.internal.glsl

import com.rinwave.media3.usershader.UserShaderParser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** GLSL ES wants constant initializers for `const` and never mixes `uint` with `int`. */
class LocalDeclarationsTest {
    private fun same(source: String) = assertEquals(source, LocalDeclarations.adapt(source))
    private fun adapted(expected: String, source: String) = assertEquals(expected, LocalDeclarations.adapt(source))

    @Test fun `const is dropped from values known only at run time`() {
        adapted(
            "uniform vec2 pt;\nvec4 f(float x) {      float a = x;  vec2 b = pt * 2.0; const float c = 2.0; return vec4(a); }".replace("      float", "  float"),
            "uniform vec2 pt;\nvec4 f(float x) { const float a = x; const vec2 b = pt * 2.0; const float c = 2.0; return vec4(a); }",
        )
    }

    @Test fun `const follows other locals, functions and texture reads`() {
        val out = LocalDeclarations.adapt(
            "uniform sampler2D s;\nfloat g() { return 1.0; }\nvoid f() { const vec4 t = texelFetch(s, ivec2(0), 0); " +
                "const float u = t.x; const float v = g(); const float w = sqrt(2.0); }",
        )
        assertTrue("const vec4" !in out && "const float u" !in out && "const float v" !in out, out)
        assertTrue("const float w" in out)
    }

    @Test fun `macros are followed`() {
        val head = "in vec2 tc;\n#define POS (tc)\n#define TWO 2.0\n#define T float\n"
        val out = LocalDeclarations.adapt("${head}void f() { const vec2 p = POS; const T q = TWO; }")
        assertTrue("const vec2" !in out && "const T q" in out, out)
    }

    @Test fun `global constants, parameters and comments stay`() {
        same("const ivec2 size = ivec2(gl_WorkGroupSize);\nvoid f(const float x) { float a[size.x]; /* const float b = x; */ }")
    }

    @Test fun `an inner variable does not leak out of its block`() =
        same("const int n = 3;\nvoid f(int x) { { int n = x; } const int m = n; float a[m]; }")

    @Test fun `invocation ids mixed with signed numbers become signed`() {
        val out = LocalDeclarations.adapt(
            "const ivec2 wg = ivec2(8);\nshared float s[9][9];\nvoid f() { const uvec2 id = gl_LocalInvocationID.xy; " +
                "for (uint row = id.y; row < 9; row += wg.y) { s[row][id.x + 1] = 0.0; } }",
        )
        assertTrue("ivec2 id = ivec2(gl_LocalInvocationID.xy);" in out, out)
        assertTrue("for (int row = id.y;" in out && "const uvec2" !in out && "const ivec2 id" !in out, out)
    }

    @Test fun `correct unsigned code stays unsigned`() {
        same("void f() { uvec2 id = gl_LocalInvocationID.xy; uint i = id.x + 1u; uint k = id.y << 2; }")
        same("void g(uint i) {}\nvoid f() { uvec2 id = gl_LocalInvocationID.xy; g(id.x); }")
    }

    @Test fun `ArtCNN needs no fixed names`() {
        val source = javaClass.getResourceAsStream("/usershader/ArtCNN_C4F16.glsl")!!.bufferedReader().use { it.readText() }
            .replace("local_xy", "lid").replace("inp", "tile").replace("wg_size", "group")
        val document = UserShaderParser.parse(source)
        for (pass in document.passes) {
            val shader = ShaderPreamble.computeShader(pass, document = document)
            assertTrue("uvec2 lid" !in shader && "uint y" !in shader && "uint x" !in shader, pass.desc)
            assertTrue(!Regex("""const (F|V4) tile""").containsMatchIn(shader) && "const ivec2 output_base" !in shader, pass.desc)
            assertTrue("const ivec2 group" in shader || "group" !in shader, pass.desc)
        }
    }
}
