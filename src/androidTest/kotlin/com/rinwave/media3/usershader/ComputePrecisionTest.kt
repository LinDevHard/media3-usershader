package com.rinwave.media3.usershader

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.opengl.GLES30.*
import android.opengl.GLUtils
import android.os.Bundle
import androidx.media3.common.GlTextureInfo
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.DefaultGlObjectsProvider
import androidx.media3.effect.GlShaderProgram
import androidx.test.platform.app.InstrumentationRegistry
import com.rinwave.media3.usershader.internal.gl.OffscreenEgl
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.log10
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/** The picture of each [ComputePrecision] against `highp`, on a video frame and on fine lines. */
@UnstableApi
class ComputePrecisionTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val egl = checkNotNull(OffscreenEgl.create())

    @Before fun setUp() = check(egl.makeCurrent())

    @After fun tearDown() {
        egl.releaseCurrent()
        egl.destroy()
    }

    @Test fun lowerPrecisionKeepsThePicture() {
        val wrong = mutableListOf<String>()
        for ((picture, bitmap) in listOf("video" to videoFrame(), "lines" to lines())) {
            for (name in listOf("ArtCNN_C4F16.glsl", "CuNNy-fast-DS.glsl", "CuNNy-2x12-DS.glsl")) {
                val reference = render(name, bitmap, ComputePrecision.HIGH)
                // A second run in highp tells a driver that repeats itself from one that does not.
                for (precision in ComputePrecision.entries) {
                    val text = "$name $picture $precision " + compare(reference, render(name, bitmap, precision)) { wrong += "$name $picture $precision" }
                    instrumentation.sendStatus(0, Bundle().apply { putString("precision", "${glGetString(GL_RENDERER)} $text") })
                }
            }
        }
        assertEquals(emptyList<String>(), wrong)
    }

    /** The threshold lies between 128/255 and the 16-bit float next to it, so rounding turns white into black. */
    @Test fun aThresholdDoesNotFlip() {
        val shader = """
            //!HOOK MAIN
            //!BIND HOOKED
            //!COMPUTE 8 8
            //!DESC Threshold
            void hook() {
                ivec2 pos = ivec2(gl_GlobalInvocationID.xy);
                float f = texelFetch(HOOKED_raw, pos, 0).r;
                vec4 sum = vec4(0.0);
                sum += vec4(0.25) * f;
                sum += vec4(0.25) * f;
                sum += vec4(0.25) * f;
                sum += vec4(0.25) * f;
                imageStore(out_image, pos, sum.x > 0.501957 ? vec4(1.0) : vec4(0.0, 0.0, 0.0, 1.0));
            }
        """.trimIndent()
        val gray = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(0xff808080.toInt()) }
        for (precision in ComputePrecision.entries) {
            val pixels = render("threshold", shader, gray, precision, scale = 1, reached = ComputePrecision.HIGH)
            assertEquals("$precision", setOf(1f), pixels.toSet())
        }
    }

    private fun compare(reference: FloatArray, pixels: FloatArray, onWrong: () -> Unit): String {
        assertEquals(reference.size, pixels.size)
        var sum = 0.0
        var squares = 0.0
        var max = 0.0
        var over = 0
        for (i in reference.indices) {
            if (i % 4 == 3) continue
            val difference = abs(reference[i].toDouble() - pixels[i]) * 255
            val error = if (difference.isNaN()) 255.0 else difference
            sum += error
            squares += error * error
            max = maxOf(max, error)
            if (error > 1) over++
        }
        val count = reference.size / 4 * 3
        if (sum / count >= 0.5 || max >= 8) onWrong()
        return "mean=%.4f max=%.3f over1=%.4f%% psnr=%.1f".format(
            sum / count, max, over * 100.0 / count, 10 * log10(255 * 255 / (squares / count).coerceAtLeast(1e-9)),
        )
    }

    private fun render(name: String, bitmap: Bitmap, precision: ComputePrecision): FloatArray {
        val source = instrumentation.context.assets.open("usershader/$name").bufferedReader().use { it.readText() }
        return render(name, source, bitmap, precision, scale = 2)
    }

    private fun render(name: String, source: String, bitmap: Bitmap, precision: ComputePrecision, scale: Int, reached: ComputePrecision = precision): FloatArray {
        val effect = UserShaderGlEffect(UserShaderParser.parse(source)) { assertEquals(name, null, it.degradedReason) }
        effect.computePrecision = precision
        val program = effect.toGlShaderProgram(instrumentation.targetContext, false)
        val texture = IntArray(1)
        try {
            glGenTextures(1, texture, 0)
            glBindTexture(GL_TEXTURE_2D, texture[0])
            for (filter in listOf(GL_TEXTURE_MIN_FILTER, GL_TEXTURE_MAG_FILTER)) glTexParameteri(GL_TEXTURE_2D, filter, GL_LINEAR)
            for (wrap in listOf(GL_TEXTURE_WRAP_S, GL_TEXTURE_WRAP_T)) glTexParameteri(GL_TEXTURE_2D, wrap, GL_CLAMP_TO_EDGE)
            GLUtils.texImage2D(GL_TEXTURE_2D, 0, bitmap, 0)
            var output: GlTextureInfo? = null
            program.setErrorListener({ it.run() }) { throw it }
            program.setOutputListener(object : GlShaderProgram.OutputListener {
                override fun onOutputFrameAvailable(outputTexture: GlTextureInfo, presentationTimeUs: Long) {
                    output = outputTexture
                }
            })
            program.queueInputFrame(DefaultGlObjectsProvider(), GlTextureInfo(texture[0], -1, -1, bitmap.width, bitmap.height), 0)
            val frame = checkNotNull(output)
            // Otherwise this would compare `highp` with itself.
            assertEquals("$name: ${effect.diagnostics.optimizationRefusals}", reached, effect.diagnostics.effectiveComputePrecision)
            assertEquals("$name must scale the picture by $scale", bitmap.width * scale, frame.width)
            glBindFramebuffer(GL_FRAMEBUFFER, frame.fboId)
            val pixels = ByteBuffer.allocateDirect(frame.width * frame.height * 16).order(ByteOrder.nativeOrder())
            glReadPixels(0, 0, frame.width, frame.height, GL_RGBA, GL_FLOAT, pixels)
            assertEquals(name, GL_NO_ERROR, glGetError())
            return FloatArray(frame.width * frame.height * 4).also { pixels.asFloatBuffer().get(it) }
        } finally {
            glDeleteTextures(1, texture, 0)
            program.release()
        }
    }

    private fun videoFrame(): Bitmap {
        val retriever = MediaMetadataRetriever()
        return instrumentation.context.assets.openFd("dusk-640x360.mp4").use {
            retriever.setDataSource(it.fileDescriptor, it.startOffset, it.length)
            checkNotNull(retriever.getFrameAtTime(1_000_000)).copy(Bitmap.Config.ARGB_8888, false)
        }.also { retriever.release() }
    }

    /** One-pixel lines of every contrast next to dark and bright gradients, where rounding shows first. */
    private fun lines(): Bitmap {
        val pixels = IntArray(WIDTH * HEIGHT) { i ->
            val x = i % WIDTH
            val y = i / WIDTH
            val v = when (y * 4 / HEIGHT) {
                0 -> if (x % 2 == 0) x * 255 / WIDTH else 0
                1 -> if ((x + y) % 7 == 0) 255 else x * 40 / WIDTH
                2 -> x * 255 / WIDTH
                else -> if ((x * 3 + y) % 5 == 0) 0 else 215 + x * 40 / WIDTH
            }
            (0xff shl 24) or (v shl 16) or (v shl 8) or (255 - v)
        }
        return Bitmap.createBitmap(pixels, WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
    }

    private companion object {
        const val WIDTH = 640
        const val HEIGHT = 360
    }
}
