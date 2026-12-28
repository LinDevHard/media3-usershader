package com.rinwave.media3.usershader

import android.graphics.Bitmap
import android.graphics.Color
import android.opengl.GLES30.*
import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import com.rinwave.media3.usershader.internal.runtime.UserShaderProgram
import java.nio.ByteBuffer
import kotlin.test.*
import org.junit.Test

@UnstableApi
class DynamicParametersTest {
    @Test fun fragmentUpdates() = render("vec4 hook() { return color(); }")

    @Test fun computeUpdates() = render(
        "void hook() { imageStore(out_image, ivec2(gl_GlobalInvocationID.xy), color()); }",
        layout = "//!COMPUTE 1 1",
    )

    private val gain = UserShaderParser.parse(
        """
        //!PARAM gain
        //!TYPE float
        0.0
        //!HOOK MAIN
        //!BIND HOOKED
        vec4 hook() { return vec4(gain, 0.0, 0.0, 1.0); }
        """.trimIndent(),
    )

    @Test fun theProcessorKeepsItsInitialValues() {
        val values = mutableMapOf("gain" to .25f)
        UserShaderImageProcessor(gain, values).use { processor ->
            values["gain"] = 1f
            val result = processor.process(Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888))
            assertNull(result.stats.degradedReason)
            assertEquals(64, Color.red(result.bitmap.getPixel(0, 0)))
        }
    }

    @Test fun theEffectKeepsItsInitialValues() = onGl {
        val values = mutableMapOf("gain" to .25f)
        var reason: String? = "not configured"
        val effect = UserShaderGlEffect(gain, values) { reason = it.degradedReason }
        values["gain"] = 1f
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val program = effect.toGlShaderProgram(context, false) as UserShaderProgram
        program.configure(4, 4)
        assertNull(reason)
        val input = gradient(4, 4)
        val output = gradient(4, 4)
        val framebuffer = IntArray(1)
        glGenFramebuffers(1, framebuffer, 0)
        glBindFramebuffer(GL_FRAMEBUFFER, framebuffer[0])
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, output, 0)
        program.drawFrame(input, 0)
        glBindFramebuffer(GL_FRAMEBUFFER, framebuffer[0])
        val pixel = ByteBuffer.allocateDirect(4)
        glReadPixels(0, 0, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, pixel)
        assertEquals(64, pixel.get(0).toInt() and 255)
        program.release()
    }

    private fun render(body: String, layout: String = "") {
        val document = UserShaderParser.parse(
            """
            //!PARAM gain
            //!TYPE DYNAMIC float
            //!MINIMUM 0
            //!MAXIMUM 0.5
            0.0
            //!PARAM mode
            //!TYPE DYNAMIC int
            0
            //!PARAM mask
            //!TYPE DYNAMIC uint
            0
            //!HOOK MAIN
            //!BIND HOOKED
            $layout
            vec4 color() { return vec4(gain, float(mode), float(mask), 1.0); }
            $body
            """.trimIndent(),
        )
        val input = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        UserShaderImageProcessor(document, mapOf("gain" to .25f)).use { processor ->
            val first = processor.process(input)
            assertNull(first.stats.degradedReason)
            assertEquals(64, Color.red(first.bitmap.getPixel(0, 0)))
            processor.parameters.update(mapOf("gain" to 2f, "mode" to 1f, "mask" to 1f))
            val second = processor.process(input)
            assertSame(first.stats, second.stats)
            assertEquals(Color.rgb(128, 255, 255), second.bitmap.getPixel(0, 0))
            processor.parameters.reset()
            assertEquals(first.bitmap.getPixel(0, 0), processor.process(input).bitmap.getPixel(0, 0))
        }
    }
}
