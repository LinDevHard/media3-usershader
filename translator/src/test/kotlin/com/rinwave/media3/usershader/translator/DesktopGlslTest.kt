package com.rinwave.media3.usershader.translator

import com.rinwave.media3.usershader.UserShaderException
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class DesktopGlslTest {
    @Test
    fun `the version becomes desktop and the ES version is remembered`() {
        for (version in listOf(300, 310)) {
            val shader = DesktopGlsl.from("#version $version es\nvoid main() {}\n")
            assertEquals(version, shader.esVersion)
            assertEquals("#version 450 core", shader.text.lines().first())
            assertFalse(" es\n" in shader.text)
        }
    }

    @Test
    fun `error messages keep the line numbers of the source`() {
        assertContains(DesktopGlsl.from("#version 310 es\nsecond line\n").text, "\n#line 2\nsecond line\n")
    }

    @Test
    fun `a shader with its own fallback does not see 16-bit floats`() {
        val shader = DesktopGlsl.from(
            """
            |#version 310 es
            |#ifdef GL_EXT_shader_explicit_arithmetic_types_float16
            |#extension GL_EXT_shader_explicit_arithmetic_types_float16 : enable
            |#define F half
            |#elif defined(GL_AMD_gpu_shader_half_float) || defined(GL_EXT_shader_explicit_arithmetic_types_float16)
            |#endif
            |
            """.trimMargin(),
        ).text
        assertContains(shader, "#ifdef US_NO_FLOAT16\n\n#define F half\n#elif defined(US_NO_FLOAT16) || defined(US_NO_FLOAT16)")
        assertFalse("#define float16_t" in shader)
    }

    @Test
    fun `a shader without a fallback gets 32-bit types`() {
        val shader = DesktopGlsl.from("#version 310 es\nshared f16vec4 row[4];\n").text
        assertContains(shader, "#define f16vec4 vec4\n")
        assertContains(shader, "#define float16_t float\n")
    }

    @Test
    fun `other sources are refused`() {
        assertFailsWith<UserShaderException> { DesktopGlsl.from("void main() {}") }
    }
}
