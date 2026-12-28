package com.rinwave.media3.usershader

import android.opengl.GLES30.*
import android.os.Bundle
import androidx.media3.common.GlObjectsProvider
import androidx.media3.common.GlTextureInfo
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.DefaultGlObjectsProvider
import androidx.media3.effect.GlShaderProgram
import androidx.test.platform.app.InstrumentationRegistry
import com.rinwave.media3.usershader.internal.gl.OffscreenEgl
import kotlin.test.*

/** Measures real upscalers from 720p to 1440p and reports what each quality would choose. */
@UnstableApi
class AdaptiveShaderTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    private val candidates = listOf("ArtCNN_C4F16.glsl", "CuNNy-2x12-DS.glsl", "ravu-lite-r3.hook", "Anime4K_Upscale_CNN_x2_S.glsl").map { name ->
        val text = instrumentation.context.assets.open("usershader/$name").bufferedReader().use { it.readText() }
        ShaderCandidate(name.substringBeforeLast('.'), UserShaderParser.parse(text))
    }

    private fun effect(quality: ShaderQuality = ShaderQuality.BALANCED, fps: Int = 24, memory: Int? = null, target: Size = Size(2560, 1440)) =
        AdaptiveShaderEffect(candidates, fps, quality, memory, target)

    private fun report(text: String) = instrumentation.sendStatus(0, Bundle().apply { putString("adaptive", text) })

    @Test fun choosesAmongRealUpscalers() {
        AdaptiveShaderEffect.clearProfiles(context)
        val start = System.nanoTime()
        val first = effect().prepare(context, 1280, 720)
        report("measured in ${(System.nanoTime() - start) / 1_000_000} ms")
        assertNotNull(first.candidate, "$first")
        assertTrue(first.candidates.none { it.status == CandidateStatus.UNSUPPORTED }, "$first")

        val again = System.nanoTime()
        for (quality in ShaderQuality.entries) for (fps in listOf(24, 60)) {
            val selection = effect(quality, fps).prepare(context, 1280, 720)
            report("$quality at $fps fps: ${selection.candidate}\n" + selection.candidates.joinToString("\n") {
                "  ${it.candidate} ${it.status} ${it.gpuTimeNs?.div(1e6)} ms ${it.memoryBytes?.shr(20)} MiB"
            })
        }
        report("six choices from saved times in ${(System.nanoTime() - again) / 1_000_000} ms")

        // The limit applies to saved results too, without another measurement.
        val largest = first.candidates.first { it.memoryBytes != null }
        val limited = effect(memory = (largest.memoryBytes!! shr 20).toInt() - 1).prepare(context, 1280, 720)
        assertEquals(CandidateStatus.OVER_MEMORY, limited.candidates.first { it.candidate === largest.candidate }.status)
    }

    @Test fun nothingFitsAnImpossibleBudget() {
        val selection = effect(fps = 100_000).prepare(context, 1280, 720)
        assertNull(selection.candidate)
        assertTrue(selection.candidates.all { it.status == CandidateStatus.TOO_SLOW || it.status == CandidateStatus.NOT_NEEDED }, "$selection")
        val tiny = effect(memory = 1).prepare(context, 1280, 720)
        assertTrue(tiny.candidates.all { it.status == CandidateStatus.OVER_MEMORY }, "$tiny")
    }

    @Test fun leavesTheCallersContextAlone() {
        val egl = checkNotNull(OffscreenEgl.create())
        try {
            check(egl.makeCurrent())
            val before = android.opengl.EGL14.eglGetCurrentContext()
            AdaptiveShaderEffect.clearProfiles(context)
            AdaptiveShaderEffect(candidates.takeLast(1), 24, targetSize = Size(640, 360)).prepare(context, 320, 180)
            assertEquals(before, android.opengl.EGL14.eglGetCurrentContext())
        } finally {
            egl.destroy()
        }
    }

    private val upscaleOnly = "//!HOOK MAIN\n//!BIND HOOKED\n//!WHEN OUTPUT.w HOOKED.w >\nvec4 hook() { return vec4(1.0, 0.0, 0.0, 1.0); }\n"
    private val always = "//!HOOK MAIN\n//!BIND HOOKED\nvec4 hook() { return vec4(0.0, 1.0, 0.0, 1.0); }\n"
    private fun candidate(name: String, source: String) = ShaderCandidate(name, UserShaderParser.parse(source))

    @Test fun aNewSizeLeavesOutShadersWithoutPasses() {
        val effect = AdaptiveShaderEffect(
            listOf(candidate("upscaler", upscaleOnly), candidate("always", always)), 24, targetSize = Size(256, 144),
        )
        playSizes(effect) { frame ->
            assertEquals(RED, frame(128, 72))
            repeat(2) { assertEquals(GREEN, frame(256, 144)) }
            val selection = effect.selection!!
            assertEquals(SelectionReason.SIZE_CHANGED, selection.reason)
            assertEquals(listOf(CandidateStatus.INACTIVE, CandidateStatus.SELECTED), selection.candidates.map { it.status })
            assertEquals(RED, frame(128, 72))
        }
    }

    @Test fun aNewSizeShowsTheOriginalWhenNoShaderHasPasses() {
        val effect = AdaptiveShaderEffect(listOf(candidate("upscaler", upscaleOnly)), 24, targetSize = Size(256, 144))
        playSizes(effect) { frame ->
            assertEquals(RED, frame(128, 72))
            assertEquals(BLUE, frame(256, 144))
            assertNull(effect.selection!!.candidate)
            assertEquals(RED, frame(128, 72))
        }
    }

    /** The intermediate texture is 4 MiB at any size, so scaling the memory with the pixels would exceed the limit. */
    @Test fun aNewSizePlansTheMemoryAgain() {
        val fixed = "//!HOOK MAIN\n//!BIND HOOKED\n//!SAVE A\n//!WIDTH 1024\n//!HEIGHT 512\nvec4 hook() { return vec4(1.0); }\n" +
            "//!HOOK MAIN\n//!BIND HOOKED\n//!BIND A\nvec4 hook() { return vec4(A_tex(A_pos).r, 0.0, 0.0, 1.0); }\n"
        val effect = AdaptiveShaderEffect(
            listOf(candidate("fixed", fixed), candidate("always", always)), 1, maxMemoryMb = 6, targetSize = Size(256, 144),
        )
        playSizes(effect) { frame ->
            assertEquals(RED, frame(128, 72))
            val before = effect.selection!!.candidates.first().memoryBytes
            assertEquals(RED, frame(256, 144))
            assertEquals(before, effect.selection!!.candidates.first().memoryBytes)
            assertEquals(effect.diagnostics.plannedMemory!!.totalBytes, before)
        }
    }

    /** A limit between two measured times must choose the precision that fits, and run exactly that one. */
    @Test fun lowersThePrecisionBeforeItTakesALighterShader() {
        val shaders = candidates.take(3).map { ShaderCandidate(it.name, it.document, ComputePrecision.entries) }
        AdaptiveShaderEffect.clearProfiles(context)
        val size = Size(1280, 720)
        val all = AdaptiveShaderEffect(shaders, 100_000, targetSize = Size(2560, 1440)).prepare(context, size.width, size.height)
        report(all.candidates.joinToString("\n") { "  ${it.candidate} ${it.computePrecision} ${it.status} ${it.gpuTimeNs?.div(1e6)} ms" })
        // RAVU-Lite has nothing to lower.
        assertEquals(listOf(3, 3, 1), shaders.map { shader -> all.candidates.count { it.candidate === shader } })
        assertNull(all.computePrecision)

        val times = all.candidates.map { checkNotNull(it.gpuTimeNs) }
        for (fps in listOf(5, 10, 15, 24, 30, 40, 60)) {
            val effect = AdaptiveShaderEffect(shaders, fps, targetSize = Size(2560, 1440))
            val expected = times.indexOfFirst { it <= (1_000_000_000L / fps * ShaderQuality.BALANCED.frameShare).toLong() }
            playSizes(effect, clear = false) { frame ->
                frame(size.width, size.height)
                val selection = effect.selection!!
                report("$fps fps: ${selection.candidate} ${selection.computePrecision}")
                assertEquals(expected, selection.candidates.indexOfFirst { it.status == CandidateStatus.SELECTED })
                if (selection.candidate != null) assertEquals(selection.computePrecision, effect.diagnostics.effectiveComputePrecision)
            }
        }
    }

    @Test fun memoryAtANewSizeIsWhatTheGraphPlans() {
        for (candidate in candidates) for (merging in listOf(false, true)) {
            val effect = AdaptiveShaderEffect(listOf(candidate), 1, targetSize = Size(1280, 720))
            effect.diagnostics.passMergingEnabled = merging
            playSizes(effect) { frame ->
                frame(320, 180)
                val start = System.nanoTime()
                frame(640, 360)
                report("$candidate, merging $merging: first frame at a new size after ${(System.nanoTime() - start) / 1_000_000} ms")
                val selected = effect.selection!!.candidates.single()
                assertEquals(SelectionReason.SIZE_CHANGED, effect.selection!!.reason)
                assertEquals(CandidateStatus.SELECTED, selected.status)
                assertNotNull(selected.gpuTimeNs)
                assertEquals(effect.diagnostics.plannedMemory!!.totalBytes, selected.memoryBytes, "$candidate, merging $merging")
            }
        }
    }

    /** Runs the effect as Media3 does. The block gets a function that sends a blue frame of a size and gives the colour of the result. */
    private fun playSizes(effect: AdaptiveShaderEffect, clear: Boolean = true, block: ((Int, Int) -> Int) -> Unit) {
        if (clear) AdaptiveShaderEffect.clearProfiles(context)
        val egl = checkNotNull(OffscreenEgl.create())
        try {
            check(egl.makeCurrent())
            val program = effect.toGlShaderProgram(context, false)
            var output: GlTextureInfo? = null
            var failure: Exception? = null
            program.setInputListener(object : GlShaderProgram.InputListener {})
            program.setOutputListener(object : GlShaderProgram.OutputListener {
                override fun onOutputFrameAvailable(outputTexture: GlTextureInfo, presentationTimeUs: Long) { output = outputTexture }
            })
            program.setErrorListener({ it.run() }) { failure = it }
            val provider: GlObjectsProvider = DefaultGlObjectsProvider()
            var time = 0L
            block { width, height ->
                val texture = IntArray(1).also { glGenTextures(1, it, 0) }[0]
                val fbo = IntArray(1).also { glGenFramebuffers(1, it, 0) }[0]
                glBindTexture(GL_TEXTURE_2D, texture)
                glTexStorage2D(GL_TEXTURE_2D, 1, GL_RGBA8, width, height)
                glBindFramebuffer(GL_FRAMEBUFFER, fbo)
                glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, texture, 0)
                glClearColor(0f, 0f, 1f, 1f)
                glClear(GL_COLOR_BUFFER_BIT)
                program.queueInputFrame(provider, GlTextureInfo(texture, fbo, -1, width, height), time)
                time += 41_667
                failure?.let { throw it }
                val shown = checkNotNull(output)
                glBindFramebuffer(GL_FRAMEBUFFER, shown.fboId)
                val pixel = java.nio.ByteBuffer.allocateDirect(16).order(java.nio.ByteOrder.nativeOrder())
                glReadPixels(shown.width / 2, shown.height / 2, 1, 1, GL_RGBA, GL_FLOAT, pixel)
                program.releaseOutputFrame(shown)
                val (r, g, b) = List(3) { (pixel.getFloat(it * 4) * 255).toInt().coerceIn(0, 255) }
                android.graphics.Color.rgb(r, g, b)
            }
            program.release()
        } finally {
            egl.destroy()
        }
    }

    private companion object {
        const val RED = android.graphics.Color.RED
        const val GREEN = android.graphics.Color.GREEN
        const val BLUE = android.graphics.Color.BLUE
    }
}
