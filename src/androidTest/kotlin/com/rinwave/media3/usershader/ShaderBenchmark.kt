package com.rinwave.media3.usershader

import android.graphics.Bitmap
import android.opengl.GLES30.*
import android.os.Bundle
import android.util.Log
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import com.rinwave.media3.usershader.internal.gl.OffscreenEgl
import com.rinwave.media3.usershader.internal.runtime.UserShaderProgram
import java.io.File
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

    /** Prints the time of every pass of `-e shader <path on the device>`, at `-e height` lines and twice the size, in `-e precision`. */
    @Test fun passes() {
        val arguments = InstrumentationRegistry.getArguments()
        val path = arguments.getString("shader")
        assumeTrue(path != null)
        val height = arguments.getString("height")?.toInt() ?: 720
        val size = Size(height * 16 / 9, height)
        val precision = ComputePrecision.valueOf(arguments.getString("precision")?.uppercase() ?: "HIGH")
        val diagnostics = ShaderDiagnostics().apply { passProfilingEnabled = true }
        val egl = checkNotNull(OffscreenEgl.create())
        try {
            check(egl.makeCurrent())
            val program = UserShaderProgram(
                UserShaderParser.parse(File(path!!).readText()), Size(size.width * 2, size.height * 2), diagnostics = diagnostics, precision = precision,
            ) { check(it.degradedReason == null) { it.degradedReason!! } }
            try {
                program.configure(size.width, size.height)
                val texture = IntArray(1)
                glGenTextures(1, texture, 0)
                glBindTexture(GL_TEXTURE_2D, texture[0])
                glTexStorage2D(GL_TEXTURE_2D, 1, GL_RGBA8, size.width, size.height)
                check(diagnostics.gpuTimingMethod != null) { "this device cannot time the graph" }
                val frames = 10 * (diagnostics.passTimings.size + 1)
                repeat(frames) {
                    program.drawFrame(texture[0], it * 16667L)
                    glFinish()
                }
                Thread.sleep(100)
                program.pollGpuTimeNs()
                val total = diagnostics.passTimings.sumOf { it.gpuTimeNs ?: 0 }
                val report = diagnostics.passTimings.joinToString("\n") {
                    val ns = it.gpuTimeNs ?: 0
                    "%8.2f ms %3d%%  %dx%d  %s".format(ns / 1e6, ns * 100 / total, it.pass.outputWidth, it.pass.outputHeight, it.pass.description)
                }
                val text = "${File(path).name} ${glGetString(GL_RENDERER)} ${diagnostics.gpuTimingMethod} $precision\n$report\n" +
                    "%8.2f ms passes, %.2f ms graph".format(total / 1e6, (diagnostics.gpuTimeNs ?: 0) / 1e6)
                InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply { putString("passes", text) })
            } finally {
                program.release()
            }
        } finally {
            egl.releaseCurrent()
            egl.destroy()
        }
    }

    /** Milliseconds per picture of [UserShaderImageProcessor], one by one and as a batch. `-e images true`. */
    @Test fun images() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("images") == "true")
        val context = InstrumentationRegistry.getInstrumentation().context
        val cnn = context.assets.open("usershader/Anime4K_Upscale_CNN_x2_S.glsl").bufferedReader().use { it.readText() }
        for ((name, shader) in listOf("blur" to document, "cnn" to UserShaderParser.parse(cnn))) for (height in listOf(720, 1080, 2160)) {
            val images = List(2) { seed ->
                val w = height * 16 / 9
                Bitmap.createBitmap(IntArray(w * height) { (it * 31 + seed * 77) or (0xff shl 24) }, w, height, Bitmap.Config.ARGB_8888)
            }
            UserShaderImageProcessor(shader).use { processor ->
                val single = mutableListOf<Double>()
                val batch = mutableListOf<Double>()
                fun time(into: MutableList<Double>, work: () -> Unit) {
                    val start = System.nanoTime()
                    work()
                    into += (System.nanoTime() - start) / 1e6 / IMAGES
                }
                images.forEach { processor.process(it).bitmap.recycle() }
                // Alternate, so that heat and clock changes hit both alike.
                repeat(5) {
                    time(single) { repeat(IMAGES) { processor.process(images[it % 2]).bitmap.recycle() } }
                    time(batch) { processor.processAll(List(IMAGES) { images[it % 2] }) { it.bitmap.recycle() } }
                }
                val text = "%s %dp one by one %.2f ms, batch %.2f ms".format(name, height, single.sorted()[2], batch.sorted()[2])
                InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply { putString("images", text) })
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

    private companion object {
        const val IMAGES = 12
    }
}
