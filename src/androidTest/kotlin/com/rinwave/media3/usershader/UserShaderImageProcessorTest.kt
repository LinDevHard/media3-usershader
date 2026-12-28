package com.rinwave.media3.usershader

import android.graphics.Bitmap
import android.graphics.Color
import android.opengl.EGL14
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.rinwave.media3.usershader.internal.gl.OffscreenEgl
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Runs the real GL graph on the device's GPU: still image in, still image out. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class UserShaderImageProcessorTest {

    private val copyShader = UserShaderParser.parse(
        """
        //!DESC copy
        //!HOOK MAIN
        //!BIND HOOKED
        vec4 hook() { return HOOKED_tex(HOOKED_pos); }
        """.trimIndent(),
    )

    private val doubleShader = UserShaderParser.parse(
        """
        //!DESC double
        //!HOOK MAIN
        //!BIND HOOKED
        //!WIDTH HOOKED.w 2 *
        //!HEIGHT HOOKED.h 2 *
        vec4 hook() { return HOOKED_tex(HOOKED_pos); }
        """.trimIndent(),
    )

    private fun fixture(name: String): ShaderDocument {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        return UserShaderParser.parse(assets.open("usershader/$name").bufferedReader().use { it.readText() })
    }

    /** Four solid quadrants — any flip or channel swap moves a colour to the wrong corner. */
    private fun quadrants(width: Int = 64, height: Int = 48): Bitmap {
        val pixels = IntArray(width * height) { i ->
            val left = i % width < width / 2
            val top = i / width < height / 2
            when {
                left && top -> Color.RED
                top -> Color.GREEN
                left -> Color.BLUE
                else -> Color.WHITE
            }
        }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }

    private fun assertColor(expected: Int, bitmap: Bitmap, fx: Float, fy: Float, tolerance: Int = 24) {
        val actual = bitmap.getPixel((bitmap.width * fx).toInt(), (bitmap.height * fy).toInt())
        val close = abs(Color.red(actual) - Color.red(expected)) <= tolerance &&
            abs(Color.green(actual) - Color.green(expected)) <= tolerance &&
            abs(Color.blue(actual) - Color.blue(expected)) <= tolerance
        assertTrue(
            close,
            "at ($fx, $fy): expected #${Integer.toHexString(expected)}, got #${Integer.toHexString(actual)}",
        )
    }

    private fun assertQuadrants(bitmap: Bitmap, tolerance: Int = 24) {
        assertColor(Color.RED, bitmap, 0.25f, 0.25f, tolerance)
        assertColor(Color.GREEN, bitmap, 0.75f, 0.25f, tolerance)
        assertColor(Color.BLUE, bitmap, 0.25f, 0.75f, tolerance)
        assertColor(Color.WHITE, bitmap, 0.75f, 0.75f, tolerance)
    }

    @Test
    fun appliesTheConfig() {
        val config = shaderConfig {
            targetSize = Size(96, 72)
            scaler = ShaderScaler.Bilinear
            profilingEnabled = true
        }
        UserShaderImageProcessor(copyShader, config).use { processor ->
            val result = processor.process(quadrants())
            assertNull(result.stats.degradedReason)
            assertEquals(96 to 72, result.bitmap.width to result.bitmap.height)
            assertQuadrants(result.bitmap)
            assertTrue(processor.diagnostics.profilingEnabled)
            val snapshot = processor.diagnostics.snapshot()!!
            assertEquals(result.stats, snapshot.graph)
            assertEquals(processor.diagnostics.plannedMemory, snapshot.memory)
        }
        UserShaderImageProcessor(copyShader, shaderConfig { maxGraphBytes = 0 }).use {
            assertNull(it.diagnostics.snapshot())
            assertTrue(it.process(quadrants()).stats.degradedReason != null)
            assertTrue(it.diagnostics.snapshot()!!.graph.degradedReason != null)
        }
    }

    @Test
    fun copyKeepsSizeOrientationAndColours() {
        UserShaderImageProcessor(copyShader).use { processor ->
            val result = processor.process(quadrants())

            assertNull(result.stats.degradedReason)
            assertEquals(64 to 48, result.bitmap.width to result.bitmap.height)
            assertQuadrants(result.bitmap, tolerance = 2)
        }
    }

    @Test
    fun upscalePassDoublesTheImage() {
        UserShaderImageProcessor(doubleShader).use { processor ->
            val result = processor.process(quadrants())

            assertEquals(128 to 96, result.bitmap.width to result.bitmap.height)
            assertQuadrants(result.bitmap)
        }
    }

    @Test
    fun realRavuUpscalesTwice() {
        UserShaderImageProcessor(fixture("ravu-r3.hook")).use { processor ->
            val result = processor.process(quadrants(128, 96))

            assertNull(result.stats.degradedReason, result.stats.degradedReason)
            assertEquals(256 to 192, result.bitmap.width to result.bitmap.height)
            assertQuadrants(result.bitmap, tolerance = 40)
        }
    }

    @Test
    fun targetSizeClosesTheUpscaleGate() {
        // ravu only runs when the output is > 1.41x the input; same-size target → skipped.
        UserShaderImageProcessor(fixture("ravu-r3.hook"), targetSize = Size(128, 96)).use { processor ->
            val result = processor.process(quadrants(128, 96))

            assertEquals(128 to 96, result.bitmap.width to result.bitmap.height)
        }
    }

    @Test
    fun theSameProcessorHandlesDifferentSizes() {
        UserShaderImageProcessor(doubleShader).use { processor ->
            assertEquals(128, processor.process(quadrants(64, 48)).bitmap.width)
            assertEquals(200, processor.process(quadrants(100, 40)).bitmap.width)
        }
    }

    /** Different pictures in a changing order of sizes, one of them in another format. */
    private fun mixedImages() = listOf(64 to 48, 64 to 48, 100 to 40, 100 to 40, 33 to 77, 64 to 48).mapIndexed { i, (w, h) ->
        val image = Bitmap.createBitmap(IntArray(w * h) { Color.rgb(it * 7 % 256, it / w * 5 % 256, i * 40) }, w, h, Bitmap.Config.ARGB_8888)
        if (i == 3) image.copy(Bitmap.Config.RGB_565, false) else image
    }

    @Test
    fun reusedTexturesDoNotLeakTheLastImage() {
        UserShaderImageProcessor(doubleShader).use { reused ->
            for (image in mixedImages()) {
                val expected = UserShaderImageProcessor(doubleShader).use { it.process(image).bitmap }
                assertTrue(expected.sameAs(reused.process(image).bitmap))
            }
        }
    }

    @Test
    fun aBatchGivesTheSameImagesInOrder() {
        val images = mixedImages()
        val expected = UserShaderImageProcessor(doubleShader).use { p -> images.map { p.process(it) } }
        UserShaderImageProcessor(doubleShader).use { processor ->
            val results = mutableListOf<UserShaderImageResult>()
            processor.processAll(images) { results += it }
            assertEquals(expected.size, results.size)
            for ((a, b) in expected.zip(results)) {
                assertTrue(a.bitmap.sameAs(b.bitmap))
                assertEquals(a.stats, b.stats)
            }
            results.clear()
            processor.processAll(emptyList()) { results += it }
            processor.processAll(images.take(1)) { results += it }
            assertTrue(expected[0].bitmap.sameAs(results.single().bitmap))
        }
    }

    @Test
    fun aBatchReadsInputsLazilyAndLeavesTheCallersContextAlone() {
        val events = mutableListOf<String>()
        fun record(event: String) {
            assertEquals(EGL14.EGL_NO_CONTEXT, EGL14.eglGetCurrentContext())
            events += event
        }
        UserShaderImageProcessor(copyShader).use { processor ->
            val inputs = Iterable { (0 until 3).asSequence().map { record("in$it"); quadrants() }.iterator() }
            processor.processAll(inputs) {
                record("out")
                // The processor stays usable inside the callback, even at another size.
                assertQuadrants(processor.process(quadrants(32, 32)).bitmap)
                assertQuadrants(it.bitmap)
            }
        }
        assertEquals(listOf("in0", "in1", "out", "in2", "out", "out"), events)
    }

    @Test
    fun aFailedBatchLeavesTheProcessorUsable() {
        UserShaderImageProcessor(copyShader).use { processor ->
            assertFailsWith<IllegalStateException> {
                processor.processAll(listOf(quadrants(), quadrants(), quadrants())) { error("stop") }
            }
            assertQuadrants(processor.process(quadrants()).bitmap)
            assertFailsWith<IllegalStateException> {
                processor.processAll(listOf(quadrants(), quadrants(), quadrants())) { processor.close() }
            }
        }
    }

    @Test
    fun aClosedProcessorRefusesWork() {
        val processor = UserShaderImageProcessor(copyShader)
        processor.close()
        assertFailsWith<IllegalStateException> { processor.process(quadrants()) }
    }

    @Test
    fun probeProcessAndCloseRestoreCallerBinding() {
        val caller = checkNotNull(OffscreenEgl.create())
        try {
            check(caller.makeCurrent())
            val display = EGL14.eglGetCurrentDisplay()
            val context = EGL14.eglGetCurrentContext()
            val read = EGL14.eglGetCurrentSurface(EGL14.EGL_READ)
            val draw = EGL14.eglGetCurrentSurface(EGL14.EGL_DRAW)
            fun assertRestored() {
                assertEquals(display, EGL14.eglGetCurrentDisplay())
                assertEquals(context, EGL14.eglGetCurrentContext())
                assertEquals(read, EGL14.eglGetCurrentSurface(EGL14.EGL_READ))
                assertEquals(draw, EGL14.eglGetCurrentSurface(EGL14.EGL_DRAW))
            }
            GpuCapabilities.probe()
            assertRestored()
            UserShaderImageProcessor(copyShader).use {
                it.process(quadrants())
                assertRestored()
            }
            assertRestored()
        } finally {
            caller.destroy()
        }
    }

    @Test
    fun oversizedIntermediateFallsBackBeforeAllocation() {
        val shader = UserShaderParser.parse(
            """
            //!HOOK MAIN
            //!BIND HOOKED
            //!SAVE temp
            //!WIDTH 100000000
            vec4 hook() { return HOOKED_tex(HOOKED_pos); }
            """.trimIndent(),
        )
        UserShaderImageProcessor(shader).use {
            val result = it.process(quadrants())
            assertTrue(result.stats.degradedReason.orEmpty().contains("GL_MAX_TEXTURE_SIZE"))
            assertEquals(64, result.bitmap.width)
        }
    }

    @Test
    fun repeatedFramesKeepSavedTextureAliveAcrossReusedTargets() {
        val copy = "//!HOOK MAIN\n//!BIND HOOKED\nvec4 hook(){return HOOKED_tex(HOOKED_pos); }\n"
        val shader = UserShaderParser.parse(
            "//!HOOK MAIN\n//!BIND MAIN\n//!SAVE original\nvec4 hook(){return MAIN_tex(MAIN_pos); }\n" +
                "//!HOOK MAIN\nvec4 hook(){return vec4(0.0); }\n" + copy.repeat(4) +
                "//!HOOK MAIN\n//!BIND original\nvec4 hook(){return original_tex(original_pos); }",
        )
        UserShaderImageProcessor(shader).use { processor ->
            repeat(2) {
                val result = processor.process(quadrants())
                assertNull(result.stats.degradedReason)
                assertEquals(7, result.stats.passes.size)
                assertQuadrants(result.bitmap)
            }
        }
    }

    @Test
    fun cachedBindingsStillFollowInputAndFrameCounter() {
        val shader = UserShaderParser.parse(
            """
            //!HOOK MAIN
            //!BIND HOOKED
            vec4 hook() {
                vec4 pixel = HOOKED_tex(HOOKED_pos);
                return frame == 0 ? pixel : pixel.bgra;
            }
            """.trimIndent(),
        )
        UserShaderImageProcessor(shader).use { processor ->
            assertQuadrants(processor.process(quadrants()).bitmap)
            val next = quadrants().copy(Bitmap.Config.ARGB_8888, true)
            next.eraseColor(Color.BLUE)
            val result = processor.process(next)
            assertNull(result.stats.degradedReason)
            assertColor(Color.RED, result.bitmap, 0.75f, 0.75f)
        }
    }

    @Test
    fun computeAndStorageBindingsSurviveInputChanges() {
        org.junit.Assume.assumeTrue(GpuCapabilities.probe()?.es31 == true)
        UserShaderImageProcessor(fixture("synthetic-stats.hook")).use { processor ->
            val bitmap = quadrants().copy(Bitmap.Config.ARGB_8888, true)
            for (color in listOf(Color.RED, Color.BLUE)) {
                bitmap.eraseColor(color)
                val result = processor.process(bitmap)
                assertNull(result.stats.degradedReason)
                assertColor(color, result.bitmap, 0.5f, 0.5f)
            }
        }
    }

    @Test
    fun unsupportedWorkgroupFallsBackBeforeCompilation() {
        org.junit.Assume.assumeTrue(GpuCapabilities.probe()?.es31 == true)
        val shader = UserShaderParser.parse(
            "//!HOOK MAIN\n//!COMPUTE 16 16 65536 65536\nvoid hook() {}",
        )
        UserShaderImageProcessor(shader).use { processor ->
            val result = processor.process(quadrants())
            assertTrue(result.stats.degradedReason.orEmpty().contains("workgroup"))
            assertQuadrants(result.bitmap)
        }
    }

    @Test fun overBudgetGraphPreservesInput() {
        val input = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        input.eraseColor(Color.RED)
        UserShaderImageProcessor(doubleShader).use { processor ->
            processor.diagnostics.maxGraphBytes = 1
            val output = processor.process(input)
            assertTrue(output.stats.degradedReason.orEmpty().contains("budget"))
            assertTrue(checkNotNull(processor.diagnostics.plannedMemory).totalBytes > 1)
            assertEquals(8, output.bitmap.width)
            assertEquals(Color.RED, output.bitmap.getPixel(0, 0))
        }
    }

    /**
     * Adreno 730 draws noise when a heavy pass has over 24 KB of `shared` arrays. Eight 3x3
     * convolutions read eight layers of a plain picture, so the CPU can tell every result.
     */
    @Test fun largeSharedMemoryKeepsItsValues() {
        org.junit.Assume.assumeTrue(GpuCapabilities.probe()?.es31 == true)
        val color = floatArrayOf(0.2f, 0.6f, 0.4f, 1f)
        val random = java.util.Random(1)
        val expected = Array(8) { FloatArray(4) { 0.5f } }
        val body = buildString {
            appendLine("shared vec4 tile[8][18][14];\nvoid hook() {")
            appendLine("ivec2 id = ivec2(gl_LocalInvocationID.xy);\nivec2 base = ivec2(gl_WorkGroupID.xy) * ivec2(12, 16);")
            appendLine("for (int y = id.y; y < 18; y += 16) for (int x = id.x; x < 14; x += 12) {")
            for (l in 0 until 8) {
                appendLine("tile[$l][y][x] = texelFetch(HOOKED_raw, clamp(base + ivec2(x, y) - 1, ivec2(0), ivec2(191, 107)), 0) * ${l + 1}.0;")
            }
            appendLine("}\nbarrier();")
            for (l in 0 until 8) for (n in 0 until 9) appendLine("vec4 v_${l}_$n = tile[$l][id.y + ${n / 3}][id.x + ${n % 3}];")
            for (r in 0 until 8) appendLine("vec4 r$r = vec4(0.5);")
            for (r in 0 until 8) {
                for (i in (0 until 72).filter { (it + r) % 4 == 0 }) {
                    val matrix = FloatArray(16) { (random.nextInt(2001) - 1000) / 80_000f }
                    appendLine("r$r += mat4(${matrix.joinToString { "%.7f".format(java.util.Locale.ROOT, it) }}) * v_${i / 9}_${i % 9};")
                    for (k in 0 until 16) expected[r][k % 4] += matrix[k] * color[k / 4] * (i / 9 + 1)
                }
                appendLine("imageStore(out_image, (base + id) * ivec2(4, 2) + ivec2(${r % 4}, ${r / 4}), r$r);")
            }
            append("}")
        }
        val shader = UserShaderParser.parse(
            "//!HOOK MAIN\n//!BIND HOOKED\n//!WIDTH HOOKED.w 4 *\n//!HEIGHT HOOKED.h 2 *\n//!COMPUTE 48 32 12 16\n$body\n",
        )
        val input = Bitmap.createBitmap(192, 108, Bitmap.Config.ARGB_8888)
        input.eraseColor(Color.rgb(51, 153, 102))
        UserShaderImageProcessor(shader).use { processor ->
            val result = processor.process(input)
            assertNull(result.stats.degradedReason)
            val output = result.bitmap
            assertEquals(768 to 216, output.width to output.height)
            var worst = 0f
            for (y in 0 until output.height) for (x in 0 until output.width) {
                val value = expected[y % 2 * 4 + x % 4]
                val pixel = output.getPixel(x, y)
                for ((c, step) in listOf(Color.red(pixel), Color.green(pixel), Color.blue(pixel)).withIndex()) {
                    worst = maxOf(worst, abs(step - value[c].coerceIn(0f, 1f) * 255))
                }
            }
            assertTrue(worst <= 2f, "differs by $worst steps")
        }
    }

    /** AMD FSR 1 asks for `mediump` on GLES and then computes positions with it. */
    @Test fun lowerDefaultPrecisionKeepsPositionsExact() {
        val shader = UserShaderParser.parse(
            "//!HOOK MAIN\n//!BIND HOOKED\nprecision mediump float;\nvec4 hook() {\n" +
                "vec2 p = HOOKED_pos * HOOKED_size;\n" +
                "vec2 f = abs(fract(p) - vec2(0.5));\n" +
                "return max(f.x, f.y) < 0.02 ? vec4(0.0, 1.0, 0.0, 1.0) : vec4(1.0, 0.0, 0.0, 1.0);\n}",
        )
        UserShaderImageProcessor(shader).use { processor ->
            val result = processor.process(Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888))
            assertNull(result.stats.degradedReason)
            val pixels = IntArray(1920 * 1080)
            result.bitmap.getPixels(pixels, 0, 1920, 0, 0, 1920, 1080)
            assertEquals(0, pixels.count { it != Color.GREEN }, "imprecise positions")
        }
    }

    /** RAVU and NNEDI3 gather at texel centres and expect the group that starts at the texel. */
    @Test fun gatherAtTexelCentresStartsAtTheTexel() {
        org.junit.Assume.assumeTrue(GpuCapabilities.probe()?.es31 == true)
        val shader = UserShaderParser.parse(
            "//!HOOK MAIN\n//!BIND HOOKED\nvec4 hook() {\n" +
                "vec4 own = texelFetch(HOOKED_raw, ivec2(HOOKED_pos * HOOKED_size), 0);\n" +
                "bool same = textureGather(HOOKED_raw, HOOKED_pos, 0).w == own.x && HOOKED_gather(HOOKED_pos, 1).w == own.y;\n" +
                "return same ? vec4(0.0, 1.0, 0.0, 1.0) : vec4(1.0, 0.0, 0.0, 1.0);\n}",
        )
        for ((width, height) in listOf(192 to 108, 189 to 107, 1920 to 1080)) {
            val input = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            input.setPixels(IntArray(width * height) { Color.rgb(it % width * 7 % 256, it / width * 5 % 256, 0) }, 0, width, 0, 0, width, height)
            UserShaderImageProcessor(shader).use { processor ->
                val result = processor.process(input)
                assertNull(result.stats.degradedReason)
                val pixels = IntArray(width * height)
                result.bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
                assertEquals(0, pixels.count { it != Color.GREEN }, "wrong groups at ${width}x$height")
            }
        }
    }

    /** Fine stripes, four pixels wide, keep their contrast when the runtime undoes `//!OFFSET`. */
    @Test fun offsetCorrectionKeepsDetail() {
        fun wave(x: Float) = 128 + 80 * kotlin.math.cos(Math.PI * x / 2).toFloat()
        val input = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        for (y in 0 until 32) for (x in 0 until 32) {
            input.setPixel(x, y, Color.rgb(wave(x.toFloat()).toInt(), wave(y.toFloat()).toInt(), 0))
        }
        for (offset in listOf(0f, -0.5f, 0.5f, 1f)) {
            val shader = UserShaderParser.parse(
                "//!HOOK MAIN\n//!BIND HOOKED\n//!OFFSET $offset $offset\nvec4 hook() { return HOOKED_tex(HOOKED_pos); }",
            )
            UserShaderImageProcessor(shader).use { processor ->
                val result = processor.process(input)
                assertNull(result.stats.degradedReason)
                for (y in 4 until 28) for (x in 4 until 28) {
                    val pixel = result.bitmap.getPixel(x, y)
                    // Bitmaps start at the top and textures at the bottom, so y may move the other way.
                    val red = abs(Color.red(pixel) - wave(x + offset))
                    val green = minOf(abs(Color.green(pixel) - wave(y + offset)), abs(Color.green(pixel) - wave(y - offset)))
                    assertTrue(red <= 4 && green <= 4, "offset $offset at ($x, $y): off by $red and $green steps")
                }
            }
        }
    }

    @Test fun computePositionsUseOutputCentersAndOffsetsKeepInputSize() {
        val doc = UserShaderParser.parse("""
            //!HOOK MAIN
            //!BIND HOOKED
            //!WIDTH HOOKED.w 2 *
            //!HEIGHT HOOKED.h 3 *
            //!COMPUTE 1 1
            #extension all : warn
            void hook() {
                imageStore(out_image, ivec2(gl_GlobalInvocationID.xy), vec4(HOOKED_pos, HOOKED_pt.x, 1.0));
            }
        """.trimIndent())
        UserShaderImageProcessor(doc, targetSize = Size(20, 20)).use { processor ->
            val result = processor.process(Bitmap.createBitmap(4, 2, Bitmap.Config.ARGB_8888))
            assertNull(result.stats.degradedReason)
            val bitmap = result.bitmap
            assertEquals(8, bitmap.width)
            assertEquals(6, bitmap.height)
            for (y in 0 until 6) for (x in 0 until 8) {
                val pixel = bitmap.getPixel(x, y)
                assertTrue(abs(Color.red(pixel) - (x + .5f) * 255 / 8) <= 1)
                assertTrue(abs(Color.green(pixel) - (y + .5f) * 255 / 6) <= 1)
                assertEquals(64, Color.blue(pixel))
            }
        }
    }
}
