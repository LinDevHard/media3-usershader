package com.rinwave.media3.usershader

import android.opengl.GLES30.*
import android.util.Log
import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume.assumeTrue
import org.junit.Test

@UnstableApi
class ShaderBenchmark {
    private val document = UserShaderParser.parse(
        listOf("1,0", "0,1").joinToString("\n") { axis ->
            """
            //!HOOK MAIN
            //!BIND HOOKED
            vec4 hook() {
                return 0.5 * HOOKED_tex(HOOKED_pos) +
                    0.25 * (HOOKED_texOff(ivec2($axis)) + HOOKED_texOff(-ivec2($axis)));
            }
            """.trimIndent()
        },
    )

    @Test fun resolutions() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("benchmark") == "true")
        for (height in listOf(720, 1080, 2160)) {
            val egl = checkNotNull(OffscreenEgl.create())
            try {
                check(egl.makeCurrent())
                measure(height * 16 / 9, height)
            } finally {
                egl.releaseCurrent()
                egl.destroy()
            }
        }
    }

    private fun measure(w: Int, h: Int) {
        val effect = UserShaderGlEffect(document) { check(it.degradedReason == null && it.passes.size == 2) }
        val diagnostics = effect.diagnostics
        diagnostics.profilingEnabled = true
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val program = effect.toGlShaderProgram(context, false) as UserShaderProgram
        try {
            program.configure(w, h)
            val textures = IntArray(2)
            glGenTextures(2, textures, 0)
            val fbo = IntArray(1)
            glGenFramebuffers(1, fbo, 0)
            glBindFramebuffer(GL_FRAMEBUFFER, fbo[0])
            for (id in textures) {
                glBindTexture(GL_TEXTURE_2D, id)
                glTexStorage2D(GL_TEXTURE_2D, 1, GL_RGBA8, w, h)
                glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
                glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, id, 0)
                check(glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE)
                glClearColor(.3f, .5f, .8f, 1f)
                glClear(GL_COLOR_BUFFER_BIT)
            }
            val wall = mutableListOf<Long>()
            val gpu = mutableListOf<Long>()
            repeat(72) { i ->
                val start = System.nanoTime()
                program.drawFrame(textures[0], i * 16667L)
                glFinish()
                val elapsed = System.nanoTime() - start
                val sample = program.pollGpuTimeNs()
                check(glGetError() == GL_NO_ERROR)
                if (i >= 12) {
                    wall.add(elapsed)
                    sample?.let { gpu.add(it) }
                }
            }
            fun summary(times: List<Long>): String {
                if (times.isEmpty()) return "unsupported"
                val sorted = times.sorted()
                return "${sorted[(sorted.size-1)/2]/1000}/${sorted[(sorted.size*95-1)/100]/1000}"
            }
            Log.i("ShaderBench", "${glGetString(GL_RENDERER)} ${w}x$h bytes=${diagnostics.plannedMemory?.totalBytes} " +
                "p50/p95 us wall=${summary(wall)} gpu=${summary(gpu)} samples=${gpu.size}")
        } finally {
            program.release()
        }
    }
}
