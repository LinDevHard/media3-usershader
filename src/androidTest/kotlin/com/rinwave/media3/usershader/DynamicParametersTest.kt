package com.rinwave.media3.usershader

import android.graphics.Bitmap
import android.graphics.Color
import androidx.media3.common.util.UnstableApi
import kotlin.test.*
import org.junit.Test

@UnstableApi
class DynamicParametersTest {
    @Test fun fragmentUpdates() = render("vec4 hook() { return color(); }")

    @Test fun computeUpdates() = render(
        "void hook() { imageStore(out_image, ivec2(gl_GlobalInvocationID.xy), color()); }",
        layout = "//!COMPUTE 1 1",
    )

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
