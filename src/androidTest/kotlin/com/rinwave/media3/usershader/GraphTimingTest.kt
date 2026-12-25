package com.rinwave.media3.usershader

import android.opengl.GLES30.*
import android.util.Log
import androidx.media3.common.util.UnstableApi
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

    private fun measure(name: String, layout: String, hook: String) {
        val source = listOf("//!HOOK MAIN", "//!BIND HOOKED", layout, work, hook).filter { it.isNotEmpty() }
        val diagnostics = ShaderDiagnostics().apply { profilingEnabled = true }
        val egl = checkNotNull(OffscreenEgl.create())
        try {
            check(egl.makeCurrent())
            val program = UserShaderProgram(
                UserShaderParser.parse(source.joinToString("\n")), diagnostics = diagnostics,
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
                val ratios = (0 until FRAMES).map {
                    glFinish()
                    val start = System.nanoTime()
                    program.drawFrame(textures[0], it * 16_667L)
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
