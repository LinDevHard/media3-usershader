package com.rinwave.media3.usershader

import com.rinwave.media3.usershader.internal.glsl.ShaderPreamble
import com.rinwave.media3.usershader.internal.graph.RuntimeCapabilities
import com.rinwave.media3.usershader.internal.graph.ShaderGraphPlanner
import com.rinwave.media3.usershader.internal.graph.estimateMemory
import com.rinwave.media3.usershader.internal.graph.targetSlots
import com.rinwave.media3.usershader.internal.parser.RpnExpression
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs

/** Format features libplacebo accepts, found missing by the shader compatibility survey. */
class FormatGapsTest {

    private fun fragment(document: ShaderDocument, values: Map<String, Float> = emptyMap()) =
        ShaderPreamble.fragmentShader(document.passes.single(), document = document, paramValues = values)

    private fun plan(document: ShaderDocument) =
        ShaderGraphPlanner.plan(document, 64, 32, 64, 32, RuntimeCapabilities.ES31)

    private fun lut(size: String, bytes: Int, extra: String = "") = UserShaderParser.parse(
        """
        //!HOOK MAIN
        //!BIND HOOKED
        //!BIND CLUT
        vec4 hook() { return texture(CLUT, HOOKED_tex(HOOKED_pos).rgb); }
        //!TEXTURE CLUT
        //!SIZE $size
        //!FORMAT rgba8
        //!FILTER LINEAR
        $extra
        ${"00".repeat(bytes)}
        """.trimIndent(),
    )

    @Test fun volumeTextureIsDeclaredAsSampler3D() {
        val document = lut("2 3 4", 2 * 3 * 4 * 4)
        assertEquals(1, plan(document).passes.size)
        val source = fragment(document)
        assertContains(source, "precision highp sampler3D;")
        assertContains(source, "uniform sampler3D CLUT;")
        assertContains(source, "#define CLUT_tex(p) textureLod(CLUT, p, 0.0)")
    }

    @Test fun oneSliceVolumeIsStillSampledIn3D() {
        assertContains(fragment(lut("2 2 1", 16)), "uniform sampler3D CLUT;")
    }

    @Test fun volumeDataMustCoverEverySlice() {
        val failure = assertFailsWith<UserShaderException> { plan(lut("2 3 4", 2 * 3 * 4)) }
        assertContains(failure.message.orEmpty(), "expected 96")
    }

    @Test fun volumeMemoryCountsDepth() {
        val document = lut("2 3 4", 96)
        val graph = plan(document)
        assertEquals(96, graph.estimateMemory(graph.targetSlots(), document, setOf("CLUT")).textureBytes)
    }

    private fun enumDocument(type: String, extra: String = "") = UserShaderParser.parse(
        """
        //!PARAM mode
        //!TYPE $type
        black
        border

        mirror
        //!HOOK MAIN
        //!BIND HOOKED
        $extra
        vec4 hook() { return mode == mirror ? vec4(1.0) : vec4(0.0); }
        """.trimIndent(),
    )

    @Test fun enumOptionsBecomeNumberedConstants() {
        val document = enumDocument("ENUM int")
        val source = fragment(document)
        assertContains(source, "const int mode = 0;")
        assertContains(source, "#define black 0\n#define border 1\n#define mirror 2\n")
        assertContains(fragment(document, mapOf("mode" to 1f)), "const int mode = 1;")
    }

    @Test fun enumValuesAreLimitedToTheOptions() {
        val param = enumDocument("ENUM int").params.single()
        assertEquals(listOf("black", "border", "mirror"), param.optionNames)
        assertEquals(0f, param.minimum)
        assertEquals(2f, param.maximum)
        assertEquals(0f, param.defaultValue)
        assertEquals(2f, param.effective(9f))
    }

    @Test fun enumWorksAsDefineAndLiveUniform() {
        assertContains(fragment(enumDocument("ENUM DEFINE")), "#define mode 0\n#define black 0\n")
        val live = fragment(enumDocument("ENUM DYNAMIC int"))
        assertContains(live, "uniform highp int mode;\n#define black 0\n")
    }

    @Test fun enumOptionsResolveInExpressions() {
        val document = enumDocument("ENUM int", "//!WHEN mode mirror =")
        val pass = { value: Float ->
            ShaderGraphPlanner.plan(document, 64, 32, 64, 32, paramValues = mapOf("mode" to value)).passes.size
        }
        assertEquals(0, pass(0f))
        assertEquals(1, pass(2f))
    }

    @Test fun shaderCanGuardItsOwnTransferFunctions() {
        val document = UserShaderParser.parse(
            """
            //!HOOK MAIN
            //!BIND HOOKED
            #ifndef linearize
            vec4 linearize(vec4 color) { return color; }
            #endif
            vec4 hook() { return linearize(HOOKED_tex(HOOKED_pos)); }
            """.trimIndent(),
        )
        val source = fragment(document)
        for (name in listOf("linearize", "delinearize")) {
            assertContains(source, "#define $name us_$name\n")
            assertContains(source, "vec4 us_$name(vec4 color)")
        }
    }

    private fun buffer(vars: String, body: String, storage: Boolean = true) = UserShaderParser.parse(
        listOfNotNull(
            "//!BUFFER state", vars, "//!STORAGE".takeIf { storage }, body.ifEmpty { null },
            "//!HOOK MAIN", "//!BIND HOOKED", "//!BIND state", "//!COMPUTE 8 8", "void hook() {}",
        ).joinToString("\n"),
    )

    @Test fun bufferBodyIsKeptAsInitialData() {
        val document = buffer("//!VAR float gain\n//!VAR vec2 shift", "0000803f 00000000\n00000040 00004040")
        val data = document.buffers.single().data
        assertEquals(16, data?.size)
        assertEquals(0x3f, data?.get(3)?.toInt())
        assertEquals(1, plan(document).passes.size)
    }

    @Test fun bufferDataSizeExcludesTrailingPadding() {
        // The block occupies 16 bytes on the GPU, but libplacebo expects 4 bytes of data.
        assertEquals(1, plan(buffer("//!VAR float gain", "0000803f")).passes.size)
        // std430 mat2 has two vec2 columns.
        assertEquals(1, plan(buffer("//!VAR mat2 m", "00".repeat(16))).passes.size)
        // std140 rounds each column up to vec4.
        assertEquals(1, plan(buffer("//!VAR mat2 m", "00".repeat(32), storage = false)).passes.size)
    }

    @Test fun wrongBufferDataIsRejected() {
        val size = assertFailsWith<UserShaderException> { plan(buffer("//!VAR vec2 shift", "0000803f")) }
        assertContains(size.message.orEmpty(), "data is 4 bytes, expected 8")
        val hex = assertFailsWith<UserShaderException> { buffer("//!VAR float gain", "zz00803f") }
        assertContains(hex.message.orEmpty(), "//!BUFFER state")
    }

    @Test fun storageBufferWithoutDataStartsEmpty() {
        val document = buffer("//!VAR float gain", "")
        assertEquals(null, document.buffers.single().data)
        assertEquals(1, plan(document).passes.size)
    }

    @Test fun doubleEqualsIsEquality() {
        // Taken from eq_yiq: active only when a control leaves its neutral value.
        val expression = RpnExpression.parse("TTL 1.0 == ! Y 1.0 == ! +")
        assertFalse(expression.isTruthy { 1f })
        assertEquals(1f, expression.eval { if (it == "Y") 2f else 1f })
        val source = "//!HOOK MAIN\n//!WHEN MAIN.w 0 == !\nvec4 hook() { return vec4(1.0); }"
        assertIs<ShaderCheck.Ok>(UserShaderValidator.check(source))
    }
}
