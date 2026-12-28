package com.rinwave.media3.usershader

import android.opengl.GLES30.*
import android.util.Log
import androidx.media3.common.util.UnstableApi
import com.rinwave.media3.usershader.internal.gl.OffscreenEgl
import com.rinwave.media3.usershader.internal.runtime.UserShaderProgram
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** The reported time must cover all GPU work: some drivers leave compute out of timer queries. */
@UnstableApi
class GraphTimingTest {
    private val work = """
        vec4 work(vec2 p) {
            float x = p.x;
            for (int i = 0; i < 400; i++) x = fract(sin(x * 12.9898 + p.y) * 437.5);
            return vec4(x, p, 1.0);
        }
    """.trimIndent()

    @Test fun fragmentTimeCoversTheGraph() = measure("fragment", "", "vec4 hook() { return work(HOOKED_pos); }")

    @Test fun computeTimeCoversTheGraph() = measure(
        "compute", "//!COMPUTE 8 8",
        "void hook() { imageStore(out_image, ivec2(gl_GlobalInvocationID.xy), work(HOOKED_pos)); }",
    )

    @Test fun heavyPassesStandOut() {
        val light = pass("", "vec4 hook() { return HOOKED_tex(HOOKED_pos); }")
        val fragment = pass("", "vec4 hook() { return work(HOOKED_pos); }")
        val compute = pass("//!COMPUTE 8 8", "void hook() { imageStore(out_image, ivec2(gl_GlobalInvocationID.xy), work(HOOKED_pos)); }")
        val diagnostics = ShaderDiagnostics().apply { passProfilingEnabled = true }
        withProgram(listOf(light, compute, light, fragment).joinToString("\n"), diagnostics) { program, texture ->
            repeat(5 * FRAMES) {
                program.drawFrame(texture, it * 16_667L)
                glFinish()
            }
            Thread.sleep(100)
            program.pollGpuTimeNs()
            val timings = diagnostics.passTimings
            Log.i("GraphTiming", "passes us: ${timings.map { (it.gpuTimeNs ?: 0) / 1000 }} graph=${diagnostics.gpuTimeNs?.div(1000)}")
            assertTrue(timings.all { it.samples == 9 }, "$timings")
            // Each frame is finished before the next one, so no sample may be lost.
            assertEquals(ShaderTimingSamples(completed = 5L * FRAMES), diagnostics.timingSamples.copy(delayed = 0))
            val times = timings.map { checkNotNull(it.gpuTimeNs) }
            for (heavy in listOf(1, 3)) for (cheap in listOf(0, 2)) assertTrue(times[heavy] > 3 * times[cheap], "$times")
            val share = times.sum().toDouble() / assertNotNull(diagnostics.gpuTimeNs)
            assertTrue(share in 0.6..1.6, "the passes add up to $share of the graph: $times")
        }
    }

    private fun pass(layout: String, hook: String) =
        listOf("//!HOOK MAIN", "//!BIND HOOKED", layout, work, hook).filter { it.isNotEmpty() }.joinToString("\n")

    private fun measure(name: String, layout: String, hook: String) {
        val diagnostics = ShaderDiagnostics().apply { profilingEnabled = true }
        withProgram(pass(layout, hook), diagnostics) { program, texture ->
            val ratios = (0 until FRAMES).map {
                glFinish()
                val start = System.nanoTime()
                program.drawFrame(texture, it * 16_667L)
                glFinish()
                // Mali signals the fence up to 1 ms after glFinish returns.
                val deadline = System.nanoTime() + 100_000_000
                var sample = program.pollGpuTimeNs()
                while (sample == null && System.nanoTime() < deadline) {
                    Thread.sleep(1)
                    sample = program.pollGpuTimeNs()
                }
                val wall = System.nanoTime() - start
                val fence = assertNotNull(sample, "no sample 100 ms after glFinish")
                Log.i("GraphTiming", "$name us: wall=${wall / 1000} fence=${fence / 1000}")
                assertTrue(fence <= wall, "fence time $fence exceeds wall time $wall")
                fence.toDouble() / wall
            }.sorted()
            assertTrue(ratios[FRAMES / 2] > 0.5, "$name: fences cover only ${ratios[FRAMES / 2]} of the wall time")
        }
    }

    private fun withProgram(source: String, diagnostics: ShaderDiagnostics, block: (UserShaderProgram, Int) -> Unit) {
        val egl = checkNotNull(OffscreenEgl.create())
        try {
            check(egl.makeCurrent())
            val program = UserShaderProgram(
                UserShaderParser.parse(source), diagnostics = diagnostics,
            ) { assertEquals(null, it.degradedReason) }
            try {
                program.configure(SIZE, SIZE)
                assumeTrue("no fence timestamps here", diagnostics.gpuTimingMethod == GpuTimingMethod.FENCE)
                val textures = IntArray(2)
                val fbo = IntArray(1)
                glGenTextures(2, textures, 0)
                glGenFramebuffers(1, fbo, 0)
                glBindFramebuffer(GL_FRAMEBUFFER, fbo[0])
                for (id in textures) {
                    glBindTexture(GL_TEXTURE_2D, id)
                    glTexStorage2D(GL_TEXTURE_2D, 1, GL_RGBA8, SIZE, SIZE)
                    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
                    glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, id, 0)
                }
                block(program, textures[0])
            } finally {
                program.release()
            }
        } finally {
            egl.destroy()
        }
    }

    private companion object {
        const val SIZE = 1024
        const val FRAMES = 11
    }
}
