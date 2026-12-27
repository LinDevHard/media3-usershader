package com.rinwave.media3.usershader

import android.os.Bundle
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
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
}
