package com.rinwave.media3.usershader

import com.rinwave.media3.usershader.internal.glsl.ShaderPreamble
import com.rinwave.media3.usershader.internal.graph.ShaderGraphPlanner
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ShaderParameterScopeTest {
    private fun document(value: Float) = UserShaderParser.parse(
        """
        //!PARAM scale
        //!TYPE float
        //!MINIMUM 1
        //!MAXIMUM 3
        $value
        //!HOOK MAIN
        //!BIND HOOKED
        //!WIDTH HOOKED.w scale *
        //!HEIGHT HOOKED.h scale *
        //!WHEN scale 1 >
        vec4 hook() { return HOOKED_tex(HOOKED_pos) * scale; }
        """.trimIndent(),
    )

    @Test
    fun `merged files declare only their own parameter defaults`() {
        val merged = ShaderDocument.merge(listOf(document(2f), document(3f)))
        val sources = merged.passes.map { ShaderPreamble.fragmentShader(it, document = merged) }
        assertEquals(1, Regex("const float scale =").findAll(sources[0]).count())
        assertTrue(sources[0].contains("const float scale = 2.0;"))
        assertTrue(sources[1].contains("const float scale = 3.0;"))
    }

    @Test
    fun `RPN uses the default of the file that owns each pass`() {
        val merged = ShaderDocument.merge(listOf(document(2f), document(3f)))
        val plan = ShaderGraphPlanner.plan(merged, 100, 50, 600, 300)
        assertEquals(listOf(200, 600), plan.passes.map { it.outWidth })
        assertEquals(300, plan.outputHeight)
    }

    @Test
    fun `per-file overrides stay independent in GLSL and RPN including nested merges`() {
        val merged = ShaderDocument.merge(
            listOf(document(2f), document(3f)),
            listOf(mapOf("scale" to 1f), mapOf("scale" to 2f)),
        )
        val nested = ShaderDocument.merge(listOf(merged))
        val plan = ShaderGraphPlanner.plan(nested, 100, 50, 600, 300)
        // First pass is disabled by its own WHEN; second uses its own override.
        assertEquals(listOf(200), plan.passes.map { it.outWidth })
        val sources = nested.passes.map { ShaderPreamble.fragmentShader(it, document = nested) }
        assertTrue(sources[0].contains("const float scale = 1.0;"))
        assertTrue(sources[1].contains("const float scale = 2.0;"))
    }

    @Test
    fun `withParameters sets the values of one file only`() {
        val merged = ShaderDocument.merge(document(2f), document(3f).withParameters("scale" to 1.5f))
        val sources = merged.passes.map { ShaderPreamble.fragmentShader(it, document = merged) }
        assertTrue(sources[0].contains("const float scale = 2.0;"))
        assertTrue(sources[1].contains("const float scale = 1.5;"))
        assertEquals(listOf(200, 300), ShaderGraphPlanner.plan(merged, 100, 50, 600, 300).passes.map { it.outWidth })
    }

    @Test
    fun `the last withParameters wins and the original stays unchanged`() {
        val original = document(2f)
        val changed = original.withParameters("scale" to 3f).withParameters(mapOf("scale" to 1.5f))
        assertEquals(mapOf("scale" to 1.5f), changed.passes.single().parameterValues)
        assertEquals(emptyMap(), original.passes.single().parameterValues)
    }

    @Test
    fun `withParameters rejects unknown names and non-finite values`() {
        val error = assertFailsWith<IllegalArgumentException> { document(2f).withParameters("scael" to 1f) }
        assertEquals("Unknown shader parameter: scael, declared: [scale]", error.message)
        assertFailsWith<IllegalArgumentException> { document(2f).withParameters("scale" to Float.NaN) }
    }

    @Test
    fun `withParameters on a merged chain leaves files without the parameter alone`() {
        val plain = UserShaderParser.parse("//!HOOK MAIN\n//!BIND HOOKED\nvec4 hook() { return HOOKED_tex(HOOKED_pos); }")
        val chain = ShaderDocument.merge(document(2f), plain).withParameters("scale" to 3f)
        assertEquals(listOf(mapOf("scale" to 3f), emptyMap()), chain.passes.map { it.parameterValues })
    }

    @Test
    fun `compute and DEFINE parameters also stay local`() {
        fun compute(default: Int) = UserShaderParser.parse(
            """
            //!PARAM MODE
            //!TYPE DEFINE
            $default
            //!HOOK MAIN
            //!BIND HOOKED
            //!COMPUTE 8 8
            void hook() { imageStore(out_image, ivec2(gl_GlobalInvocationID.xy), vec4(float(MODE))); }
            """.trimIndent(),
        )
        val merged = ShaderDocument.merge(listOf(compute(1), compute(2)))
        val sources = merged.passes.map { ShaderPreamble.computeShader(it, document = merged) }
        assertEquals(1, Regex("#define MODE ").findAll(sources[0]).count())
        assertTrue(sources[0].contains("#define MODE 1"))
        assertTrue(sources[1].contains("#define MODE 2"))
    }

    @Test
    fun `file without parameters does not inherit declarations from another file`() {
        val plain = UserShaderParser.parse(
            "//!HOOK MAIN\n//!BIND HOOKED\nvec4 hook() { float scale = 0.5; return vec4(scale); }",
        )
        val merged = ShaderDocument.merge(listOf(document(2f), plain))
        val source = ShaderPreamble.fragmentShader(merged.passes.last(), document = merged)
        assertEquals(0, Regex("const float scale =").findAll(source).count())
    }
}
