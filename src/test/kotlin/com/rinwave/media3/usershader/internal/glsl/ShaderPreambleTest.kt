package com.rinwave.media3.usershader.internal.glsl

import com.rinwave.media3.usershader.ShaderDocument
import com.rinwave.media3.usershader.ShaderParam
import com.rinwave.media3.usershader.UserShaderParser
import com.rinwave.media3.usershader.internal.graph.RuntimeCapabilities
import com.rinwave.media3.usershader.internal.parser.ComputeLayout
import com.rinwave.media3.usershader.internal.parser.UserShaderPass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ShaderPreambleTest {

    private fun pass(body: String, binds: List<String> = listOf("HOOKED"), hooks: List<String> = listOf("MAIN")) =
        UserShaderPass(
            desc = "test",
            hooks = hooks,
            binds = binds,
            save = "MAIN",
            width = null,
            height = null,
            components = 4,
            condition = null,
            offset = null,
            compute = null,
            body = body,
        )

    @Test
    fun `the full per-bind symbol set of the spec is declared`() {
        val fragment = ShaderPreamble.fragmentShader(pass("vec4 hook() { return HOOKED_tex(HOOKED_pos); }"))
        for (symbol in listOf("_pos", "_raw", "_off", "_mul", "_rot")) {
            assertTrue(fragment.contains("#define HOOKED$symbol"), "missing HOOKED$symbol")
        }
        assertTrue(fragment.contains("vec4 HOOKED_tex("))
        assertTrue(fragment.contains("#define HOOKED_texOff(off)"))
        assertTrue(fragment.contains("vec2 HOOKED_map("))
        assertTrue(fragment.contains("uniform vec2 HOOKED_size;"))
        assertTrue(fragment.contains("uniform vec2 HOOKED_pt;"))
    }

    @Test
    fun `binds are sampled at level 0 as libplacebo samples them`() {
        val fragment = ShaderPreamble.fragmentShader(pass("vec4 hook() { return HOOKED_tex(HOOKED_pos); }"))
        assertTrue(fragment.contains("textureLod(HOOKED, p, 0.0)"))
        assertTrue(!fragment.contains("texture(HOOKED,"), "implicit-LOD sampling left in the preamble")
    }

    @Test
    fun `spec globals are declared in every pass`() {
        val fragment = ShaderPreamble.fragmentShader(pass("vec4 hook() { return vec4(float(frame)); }"))
        assertTrue(fragment.contains("uniform int frame;"))
        assertTrue(fragment.contains("uniform float random;"))
        assertTrue(fragment.contains("uniform vec2 input_size;"))
        assertTrue(fragment.contains("uniform vec2 target_size;"))
        assertTrue(fragment.contains("uniform vec2 tex_offset;"))
        assertTrue(fragment.contains("#define linearize "))
        assertTrue(fragment.contains("#define delinearize "))
    }

    @Test
    fun `the stage alias mirrors the extended symbols too`() {
        // BIND HOOKED while the body references MAIN_raw → the alias must cover it.
        val fragment = ShaderPreamble.fragmentShader(
            pass("vec4 hook() { return texelFetch(MAIN_raw, ivec2(0), 0); }"),
        )
        assertTrue(fragment.contains("#define MAIN_raw HOOKED"))
        assertTrue(fragment.contains("#define MAIN_rot"))
        assertTrue(fragment.contains("vec2 MAIN_map("))
    }

    @Test
    fun `params are injected as constants or defines with defaults`() {
        val params = listOf(
            ShaderParam(
                name = "intensity", desc = "", type = "float", define = false, dynamic = false,
                constant = false, enum = false, minimum = 0f, maximum = 10f, default = "0.25",
            ),
            ShaderParam(
                name = "taps", desc = "", type = "int", define = false, dynamic = false,
                constant = true, enum = false, minimum = null, maximum = null, default = "3",
            ),
            ShaderParam(
                name = "MODE", desc = "", type = "", define = true, dynamic = false,
                constant = false, enum = false, minimum = null, maximum = null, default = "fast",
            ),
        )
        val fragment = ShaderPreamble.fragmentShader(
            pass("vec4 hook() { return vec4(intensity); }"),
            document = ShaderDocument.EMPTY.copy(params = params),
        )
        assertTrue(fragment.contains("const float intensity = 0.25;"))
        assertTrue(fragment.contains("const int taps = 3;"))
        assertTrue(fragment.contains("#define MODE fast"))
    }

    @Test
    fun `param overrides replace the defaults and clamp to the bounds`() {
        val params = listOf(
            ShaderParam(
                name = "intensity", desc = "", type = "float", define = false, dynamic = false,
                constant = false, enum = false, minimum = 0f, maximum = 10f, default = "0.25",
            ),
            ShaderParam(
                name = "taps", desc = "", type = "int", define = false, dynamic = false,
                constant = true, enum = false, minimum = 1f, maximum = 5f, default = "3",
            ),
            ShaderParam(
                name = "MODE", desc = "", type = "", define = true, dynamic = false,
                constant = false, enum = true, minimum = null, maximum = null, default = "0",
            ),
        )
        val fragment = ShaderPreamble.fragmentShader(
            pass("vec4 hook() { return vec4(intensity); }"),
            document = ShaderDocument.EMPTY.copy(params = params),
            paramValues = mapOf("intensity" to 2.5f, "taps" to 99f, "MODE" to 1f),
        )
        assertTrue(fragment.contains("const float intensity = 2.5;"))
        // 99 clamps to MAXIMUM=5.
        assertTrue(fragment.contains("const int taps = 5;"))
        // An ENUM define formats as an int even without an explicit type token.
        assertTrue(fragment.contains("#define MODE 1"))
        assertTrue(!fragment.contains("#define MODE 1.0"))
    }

    @Test
    fun `pass vertex and fragment shaders always share one GLSL version`() {
        // Mismatched versions fail to link on ES 3.1 devices ("Fragment shader
        // version does not match other shader versions") and the whole chain
        // falls back to passthrough.
        val pass = UserShaderParser.parse(
            """
            //!HOOK MAIN
            //!BIND HOOKED
            vec4 hook() { return HOOKED_tex(HOOKED_pos); }
            """.trimIndent(),
        ).passes.single()
        for (caps in listOf(RuntimeCapabilities.BASELINE, RuntimeCapabilities.ES31)) {
            val vertex = ShaderPreamble.vertexShader(caps).lineSequence().first()
            val fragment = ShaderPreamble.fragmentShader(pass, caps = caps).lineSequence().first()
            assertEquals(fragment, vertex, "caps=$caps")
        }
    }

    @Test
    fun `a shader cannot lower the default precision`() {
        val body = "#ifdef GL_ES\n  precision mediump float;\n precision  lowp int;\n#endif\n" +
            "vec4 hook() { mediump float x = 1.0; return vec4(x); }"
        val shader = ShaderPreamble.fragmentShader(pass(body))
        assertTrue("#ifdef GL_ES\n  precision highp float;\n precision highp int;\n#endif" in shader)
        assertTrue("mediump float x = 1.0;" in shader, "an explicit qualifier on a variable stays")
    }

    @Test
    fun `gather symbols and version 310 appear only with the capability`() {
        val body = "vec4 hook() { return HOOKED_gather(HOOKED_pos, 0); }"
        val baseline = ShaderPreamble.fragmentShader(pass(body))
        assertTrue(baseline.startsWith("#version 300 es"))
        assertTrue(!baseline.contains("#define HOOKED_gather"))

        val es31 = ShaderPreamble.fragmentShader(pass(body), caps = RuntimeCapabilities.ES31)
        assertTrue(es31.startsWith("#version 310 es"))
        assertTrue(es31.contains("#define HOOKED_gather(pos, c) textureGather(HOOKED, (pos)"))
    }

    @Test
    fun `a compute pass gets the workgroup layout and out_image instead of frag_out`() {
        val compute = UserShaderPass(
            desc = "cs",
            hooks = listOf("MAIN"),
            binds = listOf("HOOKED"),
            save = "MAIN",
            width = null,
            height = null,
            components = 4,
            condition = null,
            offset = null,
            compute = ComputeLayout(64, 16, 32, 8),
            body = "void hook() { imageStore(out_image, ivec2(gl_GlobalInvocationID.xy), vec4(0.0)); }",
        )
        val source = ShaderPreamble.computeShader(compute)
        assertTrue(source.startsWith("#version 310 es"))
        assertTrue(source.contains("layout(local_size_x = 32, local_size_y = 8, local_size_z = 1) in;"))
        assertTrue(source.contains("writeonly highp image2D out_image;"))
        assertTrue(source.contains("#define HOOKED_pos ((vec2(gl_GlobalInvocationID.xy) + vec2(0.5)) / vec2(imageSize(out_image)))"))
        assertTrue(!source.contains("frag_out"))
        assertTrue(!source.contains("v_texcoord"))
        assertTrue(source.contains("void main() {\n  hook();\n}"))
    }

    @Test
    fun `the final pass forces alpha to one`() {
        val fragment = ShaderPreamble.fragmentShader(
            pass("vec4 hook() { return vec4(0.5); }"),
            isFinal = true,
        )
        assertTrue(fragment.contains("frag_out = vec4(hook().rgb, 1.0);"))
    }

    @Test fun extensionsPrecedeDeclarationsInBothStages() {
        val header = "// note\n#extension GL_EXT_a : enable\n/* comment */\n# extension GL_EXT_b : require"
        val shader = pass("$header\nvoid hook() {}")
        val compute = shader.copy(compute = ComputeLayout(1, 1, 1, 1))
        for (source in listOf(ShaderPreamble.computeShader(compute), ShaderPreamble.fragmentShader(shader))) {
            assertTrue(source.substringAfter('\n').startsWith(header))
            assertEquals(source.indexOf("GL_EXT_a"), source.lastIndexOf("GL_EXT_a"))
            assertTrue(source.indexOf("GL_EXT_b") < source.indexOf("precision highp float"))
        }
    }

    @Test fun conditionalExtensionsPrecedeDeclarations() {
        val header = "#ifdef GL_EXT_a\n#extension GL_EXT_a : enable\n#define V4 f16vec4\n#else\n#define V4 vec4\n#endif"
        val compute = pass("$header\nvoid hook() {}").copy(compute = ComputeLayout(1, 1, 1, 1))
        val source = ShaderPreamble.computeShader(compute)
        assertTrue(source.indexOf("#endif") < source.indexOf("precision highp float"))
        assertEquals(1, source.split("#extension").size - 1)
    }

    @Test fun conditionalExtensionsMayTestParameters() {
        val document = UserShaderParser.parse(
            "//!PARAM MODE\n//!TYPE DEFINE\n1\n//!HOOK MAIN\n//!BIND HOOKED\n#if MODE == 1\n#extension GL_EXT_a : enable\n#endif\n" +
                "vec4 hook() { return vec4(1.0); }",
        )
        val source = ShaderPreamble.fragmentShader(document.passes.single(), document = document)
        assertTrue(source.indexOf("#define MODE") in 0 until source.indexOf("#if MODE"))
        assertTrue(source.indexOf("#endif") < source.indexOf("precision highp float"))
    }

    @Test fun conditionalExtensionsStayWithTheirCode() {
        val body = "#if 1\n#extension GL_EXT_a : enable\nfloat f() { return 1.0; }\n#endif\nvoid hook() {}"
        assertTrue(body in ShaderPreamble.computeShader(pass(body).copy(compute = ComputeLayout(1, 1, 1, 1))))
    }

    @Test fun tiledComputeUsesSignedIndicesAndPreservesGlobalConstants() {
        val shader = pass("""
            #define F float
            const ivec2 wg_size = ivec2(gl_WorkGroupSize);
            shared F inp[1][4][4];
            void hook() {
                const uvec2 local_xy = gl_LocalInvocationID.xy;
                for (uint x = local_xy.x; x < wg_size.x; x += wg_size.x) {
                    const F inp_0_0_0 = inp[0][local_xy.y][x];
                }
            }
        """.trimIndent(), binds = listOf("in")).copy(compute = ComputeLayout(1, 1, 1, 1))
        val source = ShaderPreamble.computeShader(shader)
        assertTrue("const ivec2 wg_size" in source)
        assertTrue("ivec2 local_xy = ivec2(gl_LocalInvocationID.xy)" in source)
        assertTrue("for (int x" in source && "const F inp_" !in source)
        assertTrue("#define in_raw us_sampler_in" in source)
        assertTrue("uniform sampler2D us_sampler_in;" in source)
    }

    @Test
    fun `CuNNy tile loops keep a uniform trip count`() {
        // Adreno loses barrier() synchronization after a loop that invocations leave early.
        val source = javaClass.getResourceAsStream("/usershader/CuNNy-fast-DS.glsl")!!.bufferedReader().use { it.readText() }
        val document = UserShaderParser.parse(source)
        for (pass in document.passes) {
            val shader = ShaderPreamble.computeShader(pass, document = document)
            assertTrue("break;" !in shader, pass.desc)
            assertTrue("if (ay >= 10) continue;" in shader && "if (ax >= 10) continue;" in shader, pass.desc)
        }
    }

    @Test
    fun `other early exits are left alone`() {
        val body = "shared float G[4];\nvoid hook() { for (int i = 0; i < 4; i++) { if (G[i] > 1.0) break; } barrier(); }"
        val document = UserShaderParser.parse("//!HOOK MAIN\n//!COMPUTE 8 8\n$body")
        assertTrue("if (G[i] > 1.0) break;" in ShaderPreamble.computeShader(document.passes.single(), document = document))
    }
}
