package com.rinwave.media3.usershader

import android.graphics.Bitmap
import android.graphics.Color
import androidx.media3.common.util.UnstableApi
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

/** Real GL uploads and compilation for the format features covered by FormatGapsTest. */
@UnstableApi
class FormatGapsDeviceTest {

    private fun render(source: String, colour: Int, values: Map<String, Float> = emptyMap()): Int {
        val input = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).apply { eraseColor(colour) }
        return UserShaderImageProcessor(UserShaderParser.parse(source), values).use { processor ->
            val result = processor.process(input)
            assertNull(result.stats.degradedReason)
            result.bitmap.getPixel(1, 1)
        }
    }

    private fun assertNear(expected: Int, actual: Int) {
        for (channel in listOf<(Int) -> Int>(Color::red, Color::green, Color::blue)) {
            assertTrue(abs(channel(expected) - channel(actual)) <= 2, "expected ${expected.toUInt().toString(16)}, got ${actual.toUInt().toString(16)}")
        }
    }

    /** 2x2x2 cube, red varies fastest. Output swaps red and blue and keeps green. */
    private val swapCube = (0 until 8).joinToString("") { i ->
        val r = i and 1; val g = i shr 1 and 1; val b = i shr 2 and 1
        listOf(b, g, r, 1).joinToString("") { if (it == 1) "ff" else "00" }
    }

    private fun lut(layout: String, hook: String) = listOf(
        "//!HOOK MAIN", "//!BIND HOOKED", "//!BIND CLUT", layout,
        "vec4 graded() { return texture(CLUT, HOOKED_tex(HOOKED_pos).rgb * 0.5 + 0.25); }", hook,
        "//!TEXTURE CLUT", "//!SIZE 2 2 2", "//!FORMAT rgba8", "//!FILTER LINEAR", swapCube,
    ).filter { it.isNotEmpty() }.joinToString("\n")

    @Test fun fragmentPassSamplesVolumeWithLinearFilter() =
        assertNear(Color.rgb(64, 128, 200), render(lut("", "vec4 hook() { return graded(); }"), Color.rgb(200, 128, 64)))

    @Test fun computePassSamplesVolume() {
        val hook = "void hook() { imageStore(out_image, ivec2(gl_GlobalInvocationID.xy), " +
            "textureLod(CLUT, HOOKED_tex(HOOKED_pos).rgb * 0.5 + 0.25, 0.0)); }"
        val source = lut("//!COMPUTE 4 4", hook).replace("texture(CLUT, HOOKED", "textureLod(CLUT, HOOKED")
            .replace("+ 0.25); }\nvoid", "+ 0.25, 0.0); }\nvoid")
        assertNear(Color.rgb(64, 128, 200), render(source, Color.rgb(200, 128, 64)))
    }

    @Test fun enumOptionSelectsBranch() {
        for (type in listOf("ENUM int", "ENUM DEFINE", "ENUM DYNAMIC int")) {
            val source = """
                //!PARAM mode
                //!TYPE $type
                off
                green
                //!HOOK MAIN
                //!BIND HOOKED
                vec4 hook() { return mode == green ? vec4(0.0, 1.0, 0.0, 1.0) : vec4(1.0, 0.0, 0.0, 1.0); }
            """.trimIndent()
            assertEquals(Color.RED, render(source, Color.BLACK), type)
            assertEquals(Color.GREEN, render(source, Color.BLACK, mapOf("mode" to 1f)), type)
        }
    }

    @Test fun guardedLinearizeUsesTheBuiltIn() {
        val source = """
            //!HOOK MAIN
            //!BIND HOOKED
            #ifndef linearize
            vec4 linearize(vec4 color) { return vec4(1.0, 0.0, 0.0, 1.0); }
            #endif
            #ifndef delinearize
            vec4 delinearize(vec4 color) { return vec4(1.0, 0.0, 0.0, 1.0); }
            #endif
            vec4 hook() { return delinearize(linearize(HOOKED_tex(HOOKED_pos))); }
        """.trimIndent()
        assertNear(Color.rgb(200, 128, 64), render(source, Color.rgb(200, 128, 64)))
    }

    @Test fun buffersStartWithTheirData() {
        for (storage in listOf("//!STORAGE\n", "")) {
            // float 0.5, padding, vec4(0, 1, 0.25, 1)
            val source = """
                //!BUFFER state
                //!VAR float gain
                //!VAR vec4 tint
                ${storage}0000003f 000000000000000000000000 000000000000803f0000803e0000803f
                //!HOOK MAIN
                //!BIND HOOKED
                //!BIND state
                //!COMPUTE 4 4
                void hook() { imageStore(out_image, ivec2(gl_GlobalInvocationID.xy), vec4(gain, tint.gba)); }
            """.trimIndent()
            assertNear(Color.rgb(128, 255, 64), render(source, Color.BLACK))
        }
    }
}
