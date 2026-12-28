package com.rinwave.media3.usershader

import com.rinwave.media3.usershader.internal.glsl.BufferLayout
import com.rinwave.media3.usershader.internal.parser.BufferVar
import com.rinwave.media3.usershader.internal.parser.ShaderBuffer
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ShaderSafetyTest {
    private val copy = "//!HOOK MAIN\nvec4 hook() { return HOOKED_tex(HOOKED_pos); }"

    @Test
    fun rejectsBadBoundsBeforeAnyOverrideIsApplied() {
        for (range in listOf("//!MINIMUM 2\n//!MAXIMUM 1", "//!MAXIMUM NaN", "//!MINIMUM bad", "//!MAXIMUM Infinity")) {
            assertIs<ShaderCheck.Invalid>(UserShaderValidator.check("//!PARAM gain\n//!TYPE float\n$range\n1\n$copy"))
        }
    }

    @Test
    fun resourceNamesCannotCollideAcrossFiles() {
        val lut = UserShaderParser.parse("//!TEXTURE cache\n//!SIZE 1\n//!FORMAT r8\nff\n$copy")
        val buffer = UserShaderParser.parse("//!BUFFER cache\n//!VAR uint x\n$copy")
        for (files in listOf(listOf(lut, lut), listOf(buffer, buffer), listOf(lut, buffer))) {
            val error = UserShaderValidator.check(ShaderDocument.merge(files))
            assertTrue(assertIs<ShaderCheck.Invalid>(error).reason.contains("cache"))
        }
    }

    @Test
    fun invalidAndReservedResourceNamesAreRejected() {
        for (name in listOf("MAIN", "HOOKED", "NATIVE_CROPPED", "[", "bad.name")) {
            assertIs<ShaderCheck.Invalid>(UserShaderValidator.check("//!BUFFER $name\n//!VAR uint x\n$copy"))
        }
        val source = "//!BUFFER data\n//!VAR uint x\n//!HOOK MAIN\n//!SAVE data\nvec4 hook(){return vec4(1.0);}"
        assertIs<ShaderCheck.Invalid>(UserShaderValidator.check(source))
    }

    @Test
    fun rejectsInvalidComputeDimensions() {
        for (size in listOf("0 8", "8 -1", "8 8 0 1", "8 x 2", "8 8 2", "8 8 8 8 8")) {
            val source = "//!HOOK MAIN\n//!COMPUTE $size\nvoid hook() {}"
            assertIs<ShaderCheck.Invalid>(UserShaderValidator.check(source), size)
        }
    }

    @Test
    fun skippedHookWithoutDescriptionHasAUsefulDiagnostic() {
        for (name in listOf("RGB", "XYZ", "ALPHA")) {
            val error = UserShaderValidator.check(copy.replace("MAIN", name))
            assertTrue(assertIs<ShaderCheck.Invalid>(error).reason.contains(name))
        }
    }

    @Test
    fun oversizedArraysCannotWrapOrThrowNumberFormatException() {
        for (count in listOf("0", "268435456", "99999999999999")) {
            val buffer = ShaderBuffer("buf", listOf(BufferVar("vec4", "items[$count]")), true)
            assertFailsWith<UserShaderException> { BufferLayout.sizeOf(buffer) }
        }
    }
}
