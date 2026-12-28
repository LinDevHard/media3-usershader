package com.rinwave.media3.usershader

import android.opengl.GLES30.*
import androidx.media3.common.GlTextureInfo
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.DefaultGlObjectsProvider
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import androidx.test.platform.app.InstrumentationRegistry
import com.rinwave.media3.usershader.internal.gl.OffscreenEgl
import com.rinwave.media3.usershader.internal.profiling.ShaderTrace
import com.rinwave.media3.usershader.internal.profiling.TraceSink
import com.rinwave.media3.usershader.internal.runtime.UserShaderProgram
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The last pass writes the Media3 frame itself. The picture must not depend on that. */
@UnstableApi
class DirectOutputTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val egl = checkNotNull(OffscreenEgl.create())
    private lateinit var input: GlTextureInfo

    @Before fun setUp() {
        check(egl.makeCurrent())
        input = GlTextureInfo(gradient(), -1, -1, WIDTH, HEIGHT)
    }

    @After fun tearDown() {
        egl.releaseCurrent()
        egl.destroy()
    }

    @Test fun matchesTheCopiedPicture() {
        for (name in listOf(
            "Anime4K_Upscale_CNN_x2_S.glsl", "FSRCNNX_x2_8-0-4-1.glsl", "KrigBilateral.glsl", "adaptive-sharpen.glsl",
        )) {
            val copied = render(name, direct = false)
            val direct = render(name, direct = true)
            assertEquals(name, copied.size, direct.size)
            // Written so that NaN fails too.
            val wrong = copied.indices.count { !(abs(copied[it] - direct[it]) <= TOLERANCE) }
            assertEquals("$name: different values", 0, wrong)
        }
    }

    @Test fun packedLumaIsTheSamePicture() {
        for (name in listOf("CuNNy-2x12-DS.glsl", "CuNNy-fast-DS.glsl", "ravu-lite-r3.hook")) for (direct in listOf(true, false)) {
            val separate = render(name, direct, packing = false)
            val packed = render(name, direct, packs = true)
            assertEquals(name, separate.size, packed.size)
            assertEquals("$name: different values", 0, separate.indices.count { separate[it] != packed[it] })
        }
    }

    @Test fun saysWhyLumaStaysUnpacked() {
        val effect = UserShaderGlEffect(shader("FSRCNNX_x2_8-0-4-1.glsl"))
        active(effect, effect.diagnostics)
        assertEquals(false, effect.diagnostics.lumaPackingActive)
        assertEquals(listOf(ShaderOptimization.LUMA_PACKING), effect.diagnostics.optimizationRefusals.map { it.optimization })
        // What is turned off is not refused.
        effect.diagnostics.lumaPackingEnabled = false
        active(effect, effect.diagnostics)
        assertEquals(emptyList<OptimizationRefusal>(), effect.diagnostics.optimizationRefusals)
    }

    @Test fun copiesWhenTheFrameNeedsMoreThanTheLastPass() {
        val effect = UserShaderGlEffect(shader("adaptive-sharpen.glsl"))
        assertTrue(active(effect, effect.diagnostics))
        assertEquals(false, active(effect, effect.diagnostics, hdr = true))
        assertEquals(false, active(effect.withComparison { 0.5f }, effect.diagnostics))
        // Its //!OFFSET is undone by the copy.
        val shifted = UserShaderGlEffect(shader("ravu-r3.hook"))
        assertEquals(false, active(shifted, shifted.diagnostics))
    }

    /** Tracing must not need the pipeline profiler. */
    @Test fun tracesTheOutputHoldOnItsOwn() {
        val holds = mutableListOf<String>()
        val sink = object : TraceSink {
            override fun begin(name: String) = Unit
            override fun end() = Unit
            override fun beginHold(cookie: Int) { holds += "begin" }
            override fun endHold(cookie: Int) { holds += "end" }
        }
        val program = UserShaderProgram(shader("adaptive-sharpen.glsl"), trace = ShaderTrace(sink))
        try {
            val output = draw(program)
            assertEquals(listOf("begin"), holds)
            program.releaseOutputFrame(output)
            assertEquals(listOf("begin", "end"), holds)
        } finally {
            program.release()
        }
    }

    @Test fun countsFramesAcrossRepeats() {
        val effect = UserShaderGlEffect(shader("adaptive-sharpen.glsl"))
        effect.framePacing = FramePacing.Fixed(2)
        val program = effect.toGlShaderProgram(instrumentation.targetContext, false)
        try {
            program.releaseOutputFrame(draw(program))
            for (pts in listOf(40_000L, 80_000L)) program.queueInputFrame(DefaultGlObjectsProvider(), input, pts)
            assertEquals(ShaderFrameCounts(received = 3, skipped = 1, processed = 2), effect.diagnostics.frameCounts)
            assertEquals(1L, effect.diagnostics.skippedByPacing)
            program.signalEndOfCurrentInputStream()
            assertEquals(0L, effect.diagnostics.skippedByPacing)
            assertEquals(ShaderFrameCounts(received = 3, skipped = 1, processed = 2), effect.diagnostics.frameCounts)
        } finally {
            program.release()
        }
    }

    private fun shader(name: String) = UserShaderParser.parse(
        instrumentation.context.assets.open("usershader/$name").bufferedReader().use { it.readText() },
    )

    private fun active(effect: GlEffect, diagnostics: ShaderDiagnostics, hdr: Boolean = false): Boolean {
        val program = effect.toGlShaderProgram(instrumentation.targetContext, hdr) as UserShaderProgram
        try {
            program.configure(WIDTH, HEIGHT)
            return diagnostics.directRenderingActive
        } finally {
            program.release()
        }
    }

    private fun render(name: String, direct: Boolean, packing: Boolean = true, packs: Boolean = false): FloatArray {
        val effect = UserShaderGlEffect(shader(name)) { assertEquals(name, null, it.degradedReason) }
        effect.diagnostics.directRenderingEnabled = direct
        effect.diagnostics.lumaPackingEnabled = packing
        val program = effect.toGlShaderProgram(instrumentation.targetContext, false)
        try {
            val output = draw(program)
            assertEquals(name, direct, effect.diagnostics.directRenderingActive)
            assertEquals("$name: ${effect.diagnostics.optimizationRefusals}", packs, effect.diagnostics.lumaPackingActive)
            glBindFramebuffer(GL_FRAMEBUFFER, output.fboId)
            val pixels = ByteBuffer.allocateDirect(output.width * output.height * 16).order(ByteOrder.nativeOrder())
            glReadPixels(0, 0, output.width, output.height, GL_RGBA, GL_FLOAT, pixels)
            assertEquals(name, GL_NO_ERROR, glGetError())
            return FloatArray(output.width * output.height * 4).also { pixels.asFloatBuffer().get(it) }
        } finally {
            program.release()
        }
    }

    /** Queues one frame the way Media3 does. */
    private fun draw(program: GlShaderProgram): GlTextureInfo {
        var output: GlTextureInfo? = null
        program.setErrorListener({ it.run() }) { throw it }
        program.setOutputListener(object : GlShaderProgram.OutputListener {
            override fun onOutputFrameAvailable(outputTexture: GlTextureInfo, presentationTimeUs: Long) {
                output = outputTexture
            }
        })
        program.queueInputFrame(DefaultGlObjectsProvider(), input, 0)
        return checkNotNull(output)
    }

    private fun gradient(): Int {
        val pixels = ByteBuffer.allocateDirect(WIDTH * HEIGHT * 4)
        for (y in 0 until HEIGHT) for (x in 0 until WIDTH) {
            pixels.put((x * 255 / WIDTH).toByte()).put((y * 255 / HEIGHT).toByte())
            pixels.put((if ((x / 9 + y / 7) % 2 == 0) 230 else 20).toByte()).put(255.toByte())
        }
        pixels.position(0)
        val texture = IntArray(1)
        glGenTextures(1, texture, 0)
        glBindTexture(GL_TEXTURE_2D, texture[0])
        glTexStorage2D(GL_TEXTURE_2D, 1, GL_RGBA8, WIDTH, HEIGHT)
        glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, WIDTH, HEIGHT, GL_RGBA, GL_UNSIGNED_BYTE, pixels)
        for (filter in listOf(GL_TEXTURE_MIN_FILTER, GL_TEXTURE_MAG_FILTER)) glTexParameteri(GL_TEXTURE_2D, filter, GL_LINEAR)
        for (wrap in listOf(GL_TEXTURE_WRAP_S, GL_TEXTURE_WRAP_T)) glTexParameteri(GL_TEXTURE_2D, wrap, GL_CLAMP_TO_EDGE)
        return texture[0]
    }

    private companion object {
        const val WIDTH = 161
        const val HEIGHT = 91
        const val TOLERANCE = 0.002f
    }
}
