package com.rinwave.media3.usershader.translator

import android.graphics.Bitmap
import android.graphics.Color
import androidx.media3.common.util.UnstableApi
import com.rinwave.media3.usershader.ShaderCheck
import com.rinwave.media3.usershader.UserShaderException
import com.rinwave.media3.usershader.UserShaderImageProcessor
import com.rinwave.media3.usershader.UserShaderParser
import com.rinwave.media3.usershader.UserShaderValidator
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

@UnstableApi
class GlslTranslatorTest {
    private val translator = GlslTranslator()

    /** `int` to `float`, `{ }`, a global set from a uniform and `.x` on a scalar: none is GLSL ES. */
    private val desktopHelpers = """
        float scale = HOOKED_size.x / HOOKED_size.x;
        float halved(float value) {
            float weights[2] = { 1, 3 };
            float two = 2;
            return value.x * scale * (weights[0] + weights[1]) / (4 * two);
        }
    """.trimIndent()

    private val fragment = """
        //!HOOK MAIN
        //!BIND HOOKED
        //!DESC desktop fragment
        $desktopHelpers
        vec4 hook() { vec4 c = HOOKED_tex(HOOKED_pos); return vec4(halved(c.r), halved(c.g), halved(c.b), 1); }
    """.trimIndent()

    private val compute = """
        //!HOOK MAIN
        //!BIND HOOKED
        //!COMPUTE 8 8
        //!DESC desktop compute
        $desktopHelpers
        shared float16_t stored[8][8];
        void hook() {
            uvec2 id = gl_LocalInvocationID.xy;
            vec4 c = HOOKED_tex(HOOKED_pos);
            stored[id.y][id.x] = float16_t(halved(c.r));
            barrier();
            imageStore(out_image, ivec2(gl_GlobalInvocationID), vec4(stored[id.y][id.x], halved(c.g), halved(c.b), 1));
        }
    """.trimIndent()

    @Test fun desktopShadersDrawTheRightPicture() {
        for (source in listOf(fragment, compute)) {
            val input = Bitmap.createBitmap(32, 16, Bitmap.Config.ARGB_8888)
            input.eraseColor(Color.rgb(200, 100, 40))
            UserShaderImageProcessor(UserShaderParser.parse(source)).use {
                val result = it.process(input)
                assertNull(result.stats.degradedReason)
                val pixel = result.bitmap.getPixel(9, 5)
                for ((expected, actual) in listOf(100, 50, 20) zip listOf(Color.red(pixel), Color.green(pixel), Color.blue(pixel))) {
                    assertTrue(abs(expected - actual) <= 1, "expected $expected, got $actual")
                }
            }
        }
    }

    @Test fun importCheckAcceptsWhatPlaybackCanRun() {
        assertEquals(ShaderCheck.Ok, UserShaderValidator.checkOnDevice(fragment))
        assertEquals(ShaderCheck.Ok, UserShaderValidator.checkOnDevice(compute))
    }

    @Test fun brokenShaderReportsBothCompilers() {
        val broken = fragment.replace("return vec4(", "return missing(")
        val input = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        UserShaderImageProcessor(UserShaderParser.parse(broken)).use {
            val reason = assertNotNull(it.process(input).stats.degradedReason)
            assertContains(reason, "after translation:")
            assertContains(reason, "missing")
        }
    }

    @Test fun keepsVersionNamesAndBindings() {
        for (version in listOf(300, 310)) {
            val result = translator.translate(
                """
                |#version $version es
                |precision highp float;
                |uniform sampler2D HOOKED; // комментарий 😀
                |uniform vec2 HOOKED_size;
                |in vec2 v_texcoord;
                |out vec4 frag_out;
                |void main() { frag_out = texture(HOOKED, v_texcoord) * HOOKED_size.x * 2; }
                |
                """.trimMargin(),
                compute = false,
            )
            assertContains(result, "#version $version es")
            assertContains(result, Regex("""(?m)^uniform highp sampler2D HOOKED;$"""))
            assertContains(result, Regex("""(?m)^uniform vec2 HOOKED_size;$"""))
            assertContains(result, Regex("""(?m)^in (highp )?vec2 v_texcoord;$"""))
        }
        val image = translator.translate(
            """
            |#version 310 es
            |layout(local_size_x = 1, local_size_y = 1) in;
            |layout(rgba16f, binding = 3) uniform writeonly highp image2D out_image;
            |layout(std430, binding = 2) buffer STATE { float state[]; };
            |void main() { state[0] = 1; imageStore(out_image, ivec2(0), vec4(1)); }
            |
            """.trimMargin(),
            compute = true,
        )
        assertContains(image, "binding = 3")
        assertContains(image, "binding = 2")
    }

    /** The runtime sets uniforms by name. A renamed one would stay zero and draw black without an error. */
    @Test fun refusesToRenameAUniform() {
        val error = assertFailsWith<UserShaderException> {
            translator.translate(
                "#version 310 es\nuniform highp float a__b;\nout highp vec4 c;\nvoid main() { c = vec4(a__b); }\n",
                compute = false,
            )
        }
        assertContains(error.message.orEmpty(), "a__b")
    }

    @Test fun severalThreadsCanTranslate() {
        val pool = Executors.newFixedThreadPool(4)
        try {
            val results = List(24) { index ->
                pool.submit(Callable {
                    translator.translate(
                        "#version 310 es\nout highp vec4 c;\nvoid main() { c = vec4(${index + 2} * 0.5); }\n",
                        compute = false,
                    )
                })
            }.map { it.get() }
            assertEquals(24, results.toSet().size)
        } finally {
            pool.shutdown()
        }
    }
}
