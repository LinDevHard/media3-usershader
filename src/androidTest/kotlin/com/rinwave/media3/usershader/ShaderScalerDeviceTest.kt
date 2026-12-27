package com.rinwave.media3.usershader

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What `oracle-cases.txt` cannot compare with libplacebo: SGSR, custom filters and the shift from `//!OFFSET`. */
@UnstableApi
class ShaderScalerDeviceTest {
    private val input = InstrumentationRegistry.getInstrumentation().context.assets.open("oracle/input-colour-live.png").use {
        BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inScaled = false })!!
    }

    private fun scale(scaler: ShaderScaler, width: Int, height: Int, document: ShaderDocument = ShaderDocument.EMPTY): Bitmap =
        UserShaderImageProcessor(document, targetSize = Size(width, height)).use {
            it.scaler = scaler
            val result = it.process(input)
            assertNull(result.stats.degradedReason, "$scaler")
            assertEquals(width to height, result.bitmap.width to result.bitmap.height)
            result.bitmap
        }

    private fun difference(a: Bitmap, b: Bitmap): Double {
        var sum = 0L
        for (y in 0 until a.height) for (x in 0 until a.width) {
            val p = a.getPixel(x, y)
            val q = b.getPixel(x, y)
            sum += abs(Color.red(p) - Color.red(q)) + abs(Color.green(p) - Color.green(q)) + abs(Color.blue(p) - Color.blue(q))
        }
        return sum / 3.0 / a.width / a.height
    }

    @Test fun sgsrStaysCloseToBicubicAndSharpens() {
        val bicubic = scale(ShaderScaler.Bicubic, 384, 216)
        val difference = difference(bicubic, scale(ShaderScaler.Sgsr(), 384, 216))
        assertTrue(difference in 0.1..6.0, "mean difference $difference")
        assertTrue(difference(bicubic, scale(ShaderScaler.Sgsr(), 288, 216).let { Bitmap.createScaledBitmap(it, 384, 216, true) }) < 8.0)
    }

    @Test fun customFilterReadsTheFrame() {
        val custom = ShaderScaler.Custom("vec4 hook() { return MAIN_tex(MAIN_pos); }")
        assertEquals(0.0, difference(scale(ShaderScaler.Bilinear, 300, 200), scale(custom, 300, 200)))
    }

    /** The pass moves the picture by whole pixels and says so. Away from the border, nothing may move. */
    @Test fun everyScalerUndoesTheOffset() {
        val moved = UserShaderParser.parse(
            "//!HOOK MAIN\n//!BIND HOOKED\n//!OFFSET 2 1\nvec4 hook() { return HOOKED_texOff(vec2(-2.0, -1.0)); }\n",
        )
        val custom = ShaderScaler.Custom("vec4 hook() { return MAIN_tex(MAIN_pos); }")
        for (scaler in listOf(ShaderScaler.Bilinear, ShaderScaler.Bicubic, ShaderScaler.Lanczos, ShaderScaler.Sgsr(), custom)) {
            fun inner(bitmap: Bitmap) = Bitmap.createBitmap(bitmap, 32, 32, 320, 152)
            val difference = difference(inner(scale(scaler, 384, 216)), inner(scale(scaler, 384, 216, moved)))
            assertTrue(difference < 0.1, "$scaler: mean difference $difference")
        }
    }
}
