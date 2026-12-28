package com.rinwave.media3.usershader.internal.optimization

import com.rinwave.media3.usershader.ComputePrecision
import com.rinwave.media3.usershader.OptimizationRefusal
import com.rinwave.media3.usershader.ShaderDiagnostics
import com.rinwave.media3.usershader.ShaderOptimization
import com.rinwave.media3.usershader.UserShaderParser
import com.rinwave.media3.usershader.internal.glsl.ShaderPreamble
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ConvolutionPrecisionTest {

    private val kernel = "vec4(0.1, -0.2, 3e-1, 0.4)"

    /** A pass that convolves `f`, with [extra] after the sum. */
    private fun pass(feature: String = "cache[0]", extra: String = "", terms: Int = 4) = """
        precision highp float;
        uniform highp sampler2D tex;
        uniform vec2 tex_size;
        shared float cache[4];
        void hook() {
            ivec2 base = ivec2(gl_GlobalInvocationID);
            cache[0] = texelFetch(tex, base, 0).x;
            float f = $feature;
            vec4 sum = vec4(0.0);
            ${"sum += $kernel * f;\n".repeat(terms)}
            $extra
            imageStore(out_image, base, sum);
        }
    """.trimIndent()

    private fun storage(source: String) = ConvolutionPrecision.apply(source, ComputePrecision.MIXED_STORAGE)
    private fun mixed(source: String) = ConvolutionPrecision.apply(source, ComputePrecision.MIXED)

    /** The value of `f` needs `highp`, and so do the array it is read from and the rest of the convolution. */
    private fun assertHigh(source: String) = assertEquals(source, mixed(source))

    @Test fun `storage is lowered alone and a convolution as a whole`() {
        val source = pass()
        val stored = source.replace("shared float", "shared mediump float")
        assertEquals(source, ConvolutionPrecision.apply(source, ComputePrecision.HIGH))
        assertEquals(stored, storage(source))
        assertEquals(stored.replace(" float f", " mediump float f").replace(" vec4 sum", " mediump vec4 sum"), mixed(source))
    }

    @Test fun `the reached precision and the reason are reported`() {
        fun reached(source: String, precision: ComputePrecision) =
            ConvolutionPrecision.lower(source, precision).let { it.precision to it.refusal }
        for (precision in ComputePrecision.entries) assertEquals(precision to null, reached(pass(), precision))
        assertEquals(ComputePrecision.HIGH to "it has no convolution", reached(pass(terms = 3), ComputePrecision.MIXED))
        val high = pass().replace("vec4 sum", "highp vec4 sum")
        assertEquals(ComputePrecision.MIXED_STORAGE to "highp is needed for sum", reached(high, ComputePrecision.MIXED))
        assertEquals(ComputePrecision.MIXED_STORAGE to null, reached(high, ComputePrecision.MIXED_STORAGE))
        assertEquals(ComputePrecision.HIGH, reached(pass(extra = "int id = int(f);"), ComputePrecision.MIXED).first)
    }

    @Test fun `diagnostics report the lowest precision and every pass that got less`() {
        val diagnostics = ShaderDiagnostics()
        assertEquals(ComputePrecision.HIGH, diagnostics.effectiveComputePrecision)
        diagnostics.loweredPasses = lazyOf(listOf(
            LoweredPass("a", ComputePrecision.HIGH, "why"), LoweredPass("b", ComputePrecision.MIXED, null),
        ))
        assertEquals(ComputePrecision.MIXED, diagnostics.effectiveComputePrecision)
        assertEquals(listOf(OptimizationRefusal(ShaderOptimization.COMPUTE_PRECISION, "a", "why")), diagnostics.optimizationRefusals)
    }

    @Test fun `a colour matrix is not a convolution`() {
        val source = pass(terms = 3)
        assertEquals(source, mixed(source))
    }

    @Test fun `a value that reaches a coordinate stays high`() {
        assertHigh(pass(extra = "vec4 other = texture(tex, vec2(f, 0.5));"))
        assertHigh(pass(extra = "float at = f * 2.0; vec4 other = tex_tex(vec2(at));"))
        assertHigh(pass(extra = "int id = int(f);"))
        assertHigh(pass(extra = "float other = table[2 + int(f)];"))
        assertHigh(pass(extra = "imageStore(out_image, ivec2(vec2(f)), vec4(0.0));"))
    }

    @Test fun `a value that comes from a position stays high`() {
        assertHigh(pass("float(base.x)"))
        assertHigh(pass("tex_size.x"))
        assertHigh(pass("fract(0.5)"))
        assertHigh("#define pos (vec2(gl_GlobalInvocationID.xy) / 8.0)\n" + pass("pos.x"))
    }

    @Test fun `a color curve and a condition keep their input high`() {
        assertHigh(pass(extra = "vec4 c = pow(vec4(f), vec4(2.2));"))
        assertHigh(pass(extra = "if (f > 0.5) sum = vec4(0.0);"))
    }

    @Test fun `a comparison keeps both sides high`() {
        // The result goes to a variable of its own: `gate` alone would keep `sum` high.
        val gate = "bool gate = base.x > 4; vec4 o = vec4(0.0);"
        for (condition in listOf(
            "sum.x > 0.50001", "0.50001 < sum.x", "sum.x >= 0.50001", "sum.x <= 0.50001", "sum == vec4(0.50001)", "sum.x != 0.50001",
            "!(sum.x > 0.50001)", "gate && sum.x > 0.50001", "sum.x > 0.50001 || gate", "gate ^^ sum.x > 0.50001",
            "max(sum.x, 0.1) * 2.0 - 1.0 > 0.00002", "f + 0.1 > 0.60001",
        )) {
            assertHigh(pass(extra = "$gate o = $condition ? vec4(1.0) : vec4(0.0);"))
            assertHigh(pass(extra = "$gate bool bright = $condition; o = bright ? vec4(1.0) : vec4(0.0);"))
            assertHigh(pass(extra = "$gate if ($condition) o = vec4(1.0);"))
            assertHigh(pass(extra = "$gate for (; $condition; ) o = vec4(1.0);"))
        }
        assertHigh(pass(extra = "$gate float copy = sum.x; float twice = copy * 2.0; o = twice > 1.00002 ? vec4(1.0) : vec4(0.0);"))
        assertHigh(pass(extra = "$gate o = gate ? sum.x > 0.50001 ? vec4(1.0) : vec4(0.0) : vec4(0.5);"))
        assertHigh("#define BRIGHT (sum.x > 0.50001)\n" + pass(extra = "$gate o = BRIGHT ? vec4(1.0) : vec4(0.0);"))
    }

    @Test fun `a threshold on the stored value keeps the example of the report high`() {
        assertHigh(pass().replace("imageStore(out_image, base, sum)", "imageStore(out_image, base, sum.x > 0.50001 ? vec4(1.0) : vec4(0.0))"))
    }

    @Test fun `a function with a jump keeps its input high`() {
        for (jump in listOf("step(0.50001, sum)", "sign(sum - 0.50001)", "floor(sum)", "fract(sum)", "vec4(greaterThan(sum, vec4(0.50001)))")) {
            assertHigh(pass(extra = "vec4 o = $jump;"))
        }
    }

    @Test fun `a value that leaves its function stays high`() {
        val body = pass().substringAfter("float f").substringBefore("imageStore")
        val shader = { signature: String, end: String, use: String ->
            "precision highp float;\nshared float cache[4];\n$signature { float f$body $end }\nvoid hook() { $use }"
        }
        assertHigh(shader("float light()", "return sum.x;", "vec4 c = light() > 0.50001 ? vec4(1.0) : vec4(0.0);"))
        assertHigh(shader("void light(out float result)", "result = sum.x;", "float l; light(l); vec4 c = l > 0.50001 ? vec4(1.0) : vec4(0.0);"))
    }

    @Test fun `a condition on another value does not stop the branches`() {
        for (extra in listOf(
            "sum = other > 0.5 ? sum : vec4(0.0);",
            "sum = other + 1.0 < 2.0 && other != 0.3 ? vec4(0.0) : sum * 2.0;",
            "sum = max(other > 0.5 ? sum : vec4(f), vec4(0.0));",
        )) {
            assertContains(mixed(pass(extra = "float other = texelFetch(tex, base, 0).x; $extra")), " mediump vec4 sum", message = extra)
        }
    }

    @Test fun `a sum that reaches a coordinate stays high with its features`() {
        val source = pass(extra = "vec4 other = texture(tex, sum.xy);")
        assertEquals(source, mixed(source))
    }

    @Test fun `a sum that must stay high leaves only the storage lowered`() {
        for (source in listOf(
            pass().replace("vec4 sum", "highp vec4 sum"),
            pass(extra = "{ vec4 sum = vec4(1.0); }"),
            pass().replace("vec4 sum = vec4(0.0);", "vec4 sum = vec4(0.0), other;"),
        )) {
            assertEquals(source.replace("shared float", "shared mediump float"), mixed(source))
        }
    }

    @Test fun `a macro type takes a qualifier only without 16 bit types`() {
        val mixed = mixed(
            "#extension GL_EXT_shader_explicit_arithmetic_types_float16 : enable\n" +
                "#ifdef GL_EXT_shader_explicit_arithmetic_types_float16\n#define F float16_t\n#else\n#define F float\n#endif\n" +
                pass().replace("float f", "F f"),
        )
        assertContains(mixed, "us_mediump F f")
        assertContains(mixed, "#ifdef GL_EXT_shader_explicit_arithmetic_types_float16\n#define us_mediump\n#else\n#define us_mediump mediump\n")
    }

    @Test fun `CNN passes keep the default, coordinates and uniforms`() {
        for (name in listOf("ArtCNN_C4F16.glsl", "CuNNy-fast-DS.glsl", "CuNNy-2x12-DS.glsl")) {
            val document = document(name)
            val passes = document.passes.filter { it.compute != null }
            var lowered = 0
            for (pass in passes) {
                val high = ShaderPreamble.computeShader(pass, document = document)
                val storage = ShaderPreamble.computeShader(pass, document = document, precision = ComputePrecision.MIXED_STORAGE)
                val mixed = ShaderPreamble.computeShader(pass, document = document, precision = ComputePrecision.MIXED)
                assertContains(mixed, "precision highp float;")
                val changed = mixed.lines().filter { "us_mediump " in it && "#define" !in it }
                if (changed.isEmpty()) assertEquals(high, mixed) else lowered++
                for (line in changed) assertTrue(Regex("(shared |const |\\s)*us_mediump (F|V4) (inp|G|s\\d_|r\\d|result\\d).*").matches(line), line)
                assertEquals(changed.filter { "shared" in it }, storage.lines().filter { "us_mediump " in it && "#define" !in it })
            }
            // Every pass but the depth-to-space one of ArtCNN convolves.
            assertEquals(passes.count { "Depth-To-Space" !in it.desc }, lowered, name)
        }
    }

    @Test fun `packing for Adreno accepts lowered arrays`() {
        val document = document("ArtCNN_C4F16.glsl")
        val pass = document.passes[1]
        val bytes = SharedMemory.bytes(ShaderPreamble.computeShader(pass, document = document), pass.compute!!)!!
        val forced = ShaderPreamble.computeShader(
            pass, document = document, sharedMemoryLimit = bytes.toInt() - 1, precision = ComputePrecision.MIXED,
        )
        assertContains(forced, "shared  highp uvec2 inp")
        assertContains(forced, "us_mediump V4 inp_0_0_0 = V4(us_unpack(")
    }

    @Test fun `RAVU and NNEDI3 stay as they are`() {
        for (name in listOf("ravu-lite-r3.hook", "nnedi3-nns32-win8x4.hook")) {
            val document = document(name)
            for (pass in document.passes.filter { it.compute != null }) {
                assertEquals(
                    ShaderPreamble.computeShader(pass, document = document),
                    ShaderPreamble.computeShader(pass, document = document, precision = ComputePrecision.MIXED),
                )
            }
        }
    }

    /**
     * Writes every compute shader in each precision for the tools in `tools/shader-precision`.
     * A no-op unless `COMPUTE_DUMP_DIR` is set. `COMPUTE_DUMP_SOURCES` adds a directory of shaders.
     */
    @Test fun `dump compute shaders`() {
        val target = System.getenv("COMPUTE_DUMP_DIR")?.let(::File) ?: return
        val sources = listOf("ArtCNN_C4F16.glsl", "CuNNy-fast-DS.glsl", "CuNNy-2x12-DS.glsl", "ravu-lite-r3.hook", "nnedi3-nns32-win8x4.hook")
            .associateWith { javaClass.getResource("/usershader/$it")!!.readText() } +
            File(System.getenv("COMPUTE_DUMP_SOURCES") ?: "").listFiles().orEmpty().filter { it.isFile }.associate { it.name to it.readText() }
        for ((name, source) in sources) {
            val document = runCatching { UserShaderParser.parse(source) }.getOrNull() ?: continue
            for (precision in ComputePrecision.entries) {
                val directory = File(target, precision.name.lowercase()).apply { mkdirs() }
                document.passes.forEachIndexed { index, pass ->
                    if (pass.compute == null) return@forEachIndexed
                    val shader = ShaderPreamble.computeShader(pass, document = document, precision = precision)
                    File(directory, "${name.substringBeforeLast('.')}_%02d.comp".format(index)).writeText(shader)
                }
            }
        }
    }

    private fun document(name: String) = UserShaderParser.parse(javaClass.getResource("/usershader/$name")!!.readText())
}
