package com.rinwave.media3.usershader

import android.graphics.Bitmap
import android.graphics.Color
import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/**
 * Resets the GPU on purpose, which can freeze the screen for seconds. Runs only with
 * `-e gpuReset true`. Adreno 730 ends a submission after about 2 s.
 */
@UnstableApi
class ContextLossTest {
    @Before fun optIn() {
        assumeTrue("pass -e gpuReset true", InstrumentationRegistry.getArguments().getString("gpuReset") == "true")
        assumeTrue(GpuCapabilities.probe()?.es31 == true)
    }

    /** Each pass is short enough, but all of them together are not. */
    @Test fun longGraphOfShortPassesSurvives() = UserShaderImageProcessor(passes(count = 8, steps = 24_000)).use { processor ->
        repeat(2) {
            val start = System.nanoTime()
            val result = processor.process(input())
            android.util.Log.i("ContextLoss", "graph ${(System.nanoTime() - start) / 1_000_000} ms")
            assertEquals(Color.GREEN, result.bitmap.getPixel(100, 100))
        }
    }

    @Test fun lossIsReportedAndAnotherProcessorWorks() {
        val lost = UserShaderImageProcessor(passes(count = 1, steps = 400_000))
        lost.use { processor ->
            val first = runCatching { processor.process(input()) }
            assumeTrue("this GPU finished the pass", first.getOrNull()?.bitmap?.getPixel(100, 100) != Color.GREEN)
            assertFailsWith<GpuContextLostException> { first.getOrThrow() }
            repeat(3) { assertFailsWith<GpuContextLostException> { processor.process(input()) } }
        }
        UserShaderImageProcessor(passes(count = 1, steps = 1)).use {
            assertEquals(Color.GREEN, it.process(input()).bitmap.getPixel(100, 100))
        }
    }

    /** Only the second image is too heavy, so the loss shows up while its result is on the way. */
    @Test fun lossInsideABatchIsReported() {
        val shader = UserShaderParser.parse(
            "//!PARAM steps\n//!TYPE DYNAMIC float\n//!MINIMUM 1\n//!MAXIMUM 400000\n1\n" +
                passSource(1, "int(steps)"),
        )
        UserShaderImageProcessor(shader).use { processor ->
            val good = mutableListOf<Int>()
            val inputs = Iterable {
                iterator {
                    yield(input())
                    processor.parameters["steps"] = 400_000f
                    repeat(3) { yield(input()) }
                }
            }
            val failure = runCatching { processor.processAll(inputs) { good += it.bitmap.getPixel(100, 100) } }
            assertEquals(emptyList(), good.filter { it != Color.GREEN }, "a broken image was delivered")
            assumeTrue("this GPU finished the pass", good.size < 4)
            assertFailsWith<GpuContextLostException> { failure.getOrThrow() }
            assertFailsWith<GpuContextLostException> { processor.process(input()) }
        }
    }

    private fun input() = Bitmap.createBitmap(1280, 720, Bitmap.Config.ARGB_8888)

    private fun passes(count: Int, steps: Int) =
        UserShaderParser.parse((1..count).joinToString("\n") { passSource(it, "$steps") })

    private fun passSource(number: Int, steps: String) =
        "//!HOOK MAIN\n//!BIND HOOKED\n//!COMPUTE 8 8\n//!DESC slow $number\nvoid hook() {\n" +
            "float x = HOOKED_tex(HOOKED_pos).g + HOOKED_pos.x;\n" +
            "for (int i = 0; i < $steps; i++) x = fract(sin(x * 12.9898 + HOOKED_pos.y) * 437.5);\n" +
            "imageStore(out_image, ivec2(gl_GlobalInvocationID.xy), vec4(0.0, x < 2.0 ? 1.0 : 0.0, 0.0, 1.0));\n}\n"
}
