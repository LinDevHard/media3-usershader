package com.rinwave.media3.usershader

import android.opengl.GLES30.*
import android.os.Bundle
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Merged passes must draw what the separate ones draw. */
@UnstableApi
class PassMergingDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val arguments = InstrumentationRegistry.getArguments()

    @Test fun matchesSeparatePasses() {
        fun pass(save: String, binds: String, hook: String, globals: String = "") =
            "//!HOOK MAIN\n${binds.split(' ').joinToString("") { "//!BIND $it\n" }}//!SAVE $save\n//!DESC $save\n$globals\nvec4 hook() { return $hook; }\n"
        // Sampling its own pixel is not exact on Adreno: the separate passes were 0.003 off next to hard edges.
        fun exact(name: String) = "texelFetch(${name}_raw, ivec2(gl_FragCoord.xy), 0)"
        fun own(n: Int, read: String) = "#define K 0.$n\n#define g ($read * K)\nvec4 f(vec4 v) { return v.bgra + 0.0$n; }"
        // The merged pass must be proven to run: of the shaders in the assets only FSRCNNX merges.
        for ((name, document, merged) in listOf(
            Triple("FSRCNNX", asset("FSRCNNX_x2_8-0-4-1.glsl"), 8),
            Triple("two outputs", UserShaderParser.parse(
                pass("A", "HOOKED", "HOOKED_texOff(vec2(-1, 0))") + pass("B", "HOOKED", "HOOKED_texOff(vec2(1, 0))") +
                    pass("MAIN", "A B", "0.5 * (A_texOff(vec2(0, 1)) + B_texOff(vec2(1, 0)))"),
            ), 1),
            Triple("value instead of a texture", UserShaderParser.parse(
                pass("A", "HOOKED", "HOOKED_texOff(1) - HOOKED_texOff(-1)") +
                    pass("MAIN", "HOOKED A", "HOOKED_tex(HOOKED_pos) + ${exact("A")} * 0.5"),
            ), 1),
            Triple("in place, same names", UserShaderParser.parse(
                pass("MAIN", "HOOKED", "f(g)", own(5, "HOOKED_texOff(1)")) + pass("MAIN", "HOOKED", "f(g)", own(7, exact("HOOKED"))),
            ), 1),
        )) onGl {
            val difference = difference(document, WIDTH, HEIGHT)
            assertEquals(merged, difference.merged, "$name: ${difference.refusals}")
            assertEquals(listOf(null, null), difference.reasons, name)
            assertTrue(difference.max <= TOLERANCE, "$name: $difference")
        }
    }

    @Test fun mergesFsrcnnx() = onGl {
        Run(asset("FSRCNNX_x2_8-0-4-1.glsl"), WIDTH, HEIGHT, merging = true).use { assertEquals(9 to 8, it.passes.size to it.diagnostics.mergedPassCount, "${it.passes}") }
        Run(asset("FSRCNNX_x2_8-0-4-1.glsl"), WIDTH, HEIGHT, merging = false).use { assertEquals(17 to 0, it.passes.size to it.diagnostics.mergedPassCount, "${it.passes}") }
    }

    /** Both passes declare `k` in a way that the analysis cannot see, so only the driver notices. */
    @Test fun fallsBackWhenTheDriverRejectsTheMerge() = onGl {
        fun pass(save: String, x: Int) = "//!HOOK MAIN\n//!BIND HOOKED\n//!SAVE $save\n//!DESC $save\n" +
            "#define DECLARE(type, name) const type name = type(0.5);\nDECLARE(vec4, k)\n" +
            "vec4 hook() { return k * HOOKED_texOff(vec2($x, 0)); }\n"
        val end = "//!HOOK MAIN\n//!BIND A\n//!BIND B\nvec4 hook() { return A_texOff(1) + B_texOff(1); }\n"
        val document = UserShaderParser.parse(pass("A", -1) + pass("B", 1) + end)
        assertEquals(0f, difference(document, WIDTH, HEIGHT).max)
        Run(document, WIDTH, HEIGHT, merging = true).use { run ->
            assertEquals(3 to 0, run.passes.size to run.diagnostics.mergedPassCount)
            val refusals = run.diagnostics.optimizationRefusals.filter { it.optimization == ShaderOptimization.PASS_MERGING }
            assertTrue(refusals.any { it.pass == "A + B" && "driver rejected" in it.reason }, "$refusals")
        }
    }

    /** Compares every shader in `-e corpus <folder on the device>`, or part `i/n` of them with `-e part i/n`. */
    @Test fun corpus() {
        val folder = arguments.getString("corpus")
        assumeTrue(folder != null)
        val (part, parts) = (arguments.getString("part") ?: "0/1").split('/').map { it.toInt() }
        val files = checkNotNull(File(folder!!).listFiles()).sorted().filterIndexed { i, _ -> i % parts == part }
        for (file in files) onGl {
            val report = try {
                val document = UserShaderParser.parse(file.readText())
                val capabilities = RuntimeCapabilities.probe()
                val plan = ShaderGraphPlanner.plan(document, 320, 180, 640, 360, capabilities, emptyMap())
                val merged = plan.merged(capabilities.mergedReads)
                if (merged == plan) "same" else {
                    val d = difference(document, 320, 180)
                    val verdict = if (d.reasons.any { it != null }) "FELL ${d.reasons}" else if (d.max <= TOLERANCE) "ok" else "DIFFERS"
                    "$verdict\t${plan.passes.size}->${d.passes}(${merged.passes.size})\t$d"
                }
            } catch (e: UserShaderException) {
                "rejected\t${e.message?.take(80)}"
            }
            report("merge", "${file.name}\t$report")
        }
    }

    /**
     * Times merged against separate passes of `-e time <file on the device,…>` at `-e height`, offscreen.
     * The order alternates, so that heat and clock changes hit both alike.
     */
    @Test fun time() {
        val paths = arguments.getString("time")
        assumeTrue(paths != null)
        val height = arguments.getString("height")?.toInt() ?: 720
        val width = height * 16 / 9
        val rounds = arguments.getString("rounds")?.toInt() ?: 40
        val files = File(paths!!).takeIf { it.name.endsWith(".txt") }?.readLines() ?: paths.split(',')
        for (path in files) onGl {
            val document = UserShaderParser.parse(File(path).readText())
            val input = gradient(width, height)
            val runs = listOf(false, true).map { Run(document, width, height, it, direct = true) }
            if (runs.any { it.reason != null }) return@onGl runs.forEach { it.close() }
            val times = runs.map { mutableListOf<Double>() }
            repeat(rounds + 10) { round ->
                for (i in if (round % 2 == 0) listOf(0, 1) else listOf(1, 0)) {
                    val start = System.nanoTime()
                    runs[i].draw(input)
                    glFinish()
                    if (round >= 10) times[i] += (System.nanoTime() - start) / 1e6
                }
            }
            val (separate, merged) = times.map { it.sorted()[it.size / 2] }
            val paired = times[0].zip(times[1]).map { (a, b) -> b / a }.sorted()[times[0].size / 2]
            report("merge", "%s\t%dp\t%d -> %d passes\t%.2f -> %.2f ms\t%+.1f%%\tbuild %.0f -> %.0f ms\tplan %d -> %d MiB".format(
                File(path).name, height, runs[0].passes.size, runs[1].passes.size, separate, merged, (paired - 1) * 100,
                runs[0].buildMs, runs[1].buildMs, runs[0].mebibytes, runs[1].mebibytes))
            runs.forEach { it.close() }
        }
    }

    private class Difference(val max: Float, val over: Int, val passes: Int, val reasons: List<String?>, val merged: Int, val refusals: List<OptimizationRefusal>) {
        override fun toString() = "max $max, values over $TOLERANCE: $over"
    }

    private fun difference(document: ShaderDocument, width: Int, height: Int): Difference {
        val input = gradient(width, height)
        val separate = Run(document, width, height, merging = false)
        val expected = separate.use { it.draw(input); it.pixels() }
        val merged = Run(document, width, height, merging = true)
        val actual = merged.use { it.draw(input); it.pixels() }
        assertEquals(expected.size, actual.size)
        assertEquals(GL_NO_ERROR, glGetError())
        var max = 0f
        var over = 0
        for (i in expected.indices) {
            // NaN and infinity count as equal only to themselves.
            val step = if (expected[i].compareTo(actual[i]) == 0) 0f else abs(expected[i] - actual[i])
            if (!(step <= TOLERANCE)) over++
            if (!(step <= max)) max = if (step.isNaN()) Float.POSITIVE_INFINITY else step
        }
        return Difference(max, over, merged.passes.size, listOf(separate.reason, merged.reason),
            merged.diagnostics.mergedPassCount, merged.diagnostics.optimizationRefusals)
    }

    /** Copies into the output by default, because the direct path rounds differently on Adreno. */
    private class Run(document: ShaderDocument, width: Int, height: Int, merging: Boolean, direct: Boolean = false) : AutoCloseable {
        var passes = emptyList<String>()
        var reason: String? = null
        val diagnostics = ShaderDiagnostics().apply { passMergingEnabled = merging }
        private val program = UserShaderProgram(
            document, Size(width * 2, height * 2), diagnostics = diagnostics, allowDirect = direct,
        ) { stats ->
            passes = stats.passes.map { it.description }
            reason = stats.degradedReason
        }
        private val start = System.nanoTime()
        private val size = program.configure(width, height)
        val buildMs = (System.nanoTime() - start) / 1e6
        val mebibytes get() = (diagnostics.plannedMemory?.totalBytes ?: 0) shr 20
        private val texture = IntArray(1)
        private val framebuffer = IntArray(1)

        init {
            glGenTextures(1, texture, 0)
            glBindTexture(GL_TEXTURE_2D, texture[0])
            glTexStorage2D(GL_TEXTURE_2D, 1, GL_RGBA16F, size.width, size.height)
            glGenFramebuffers(1, framebuffer, 0)
            glBindFramebuffer(GL_FRAMEBUFFER, framebuffer[0])
            glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, texture[0], 0)
        }

        fun draw(input: Int) {
            glBindFramebuffer(GL_FRAMEBUFFER, framebuffer[0])
            program.drawFrame(input, 0)
        }

        fun pixels(): FloatArray {
            glBindFramebuffer(GL_FRAMEBUFFER, framebuffer[0])
            val pixels = ByteBuffer.allocateDirect(size.width * size.height * 16).order(ByteOrder.nativeOrder())
            glReadPixels(0, 0, size.width, size.height, GL_RGBA, GL_FLOAT, pixels)
            return FloatArray(size.width * size.height * 4).also { pixels.asFloatBuffer().get(it) }
        }

        override fun close() {
            program.release()
            glDeleteTextures(1, texture, 0)
            glDeleteFramebuffers(1, framebuffer, 0)
        }
    }

    private fun asset(name: String) = UserShaderParser.parse(
        instrumentation.context.assets.open("usershader/$name").bufferedReader().use { it.readText() },
    )

    private fun report(key: String, text: String) = instrumentation.sendStatus(0, Bundle().apply { putString(key, text) })

    private fun onGl(block: () -> Unit) {
        val egl = checkNotNull(OffscreenEgl.create())
        try {
            check(egl.makeCurrent())
            block()
        } finally {
            egl.releaseCurrent()
            egl.destroy()
        }
    }

    private fun gradient(width: Int, height: Int): Int {
        val pixels = ByteBuffer.allocateDirect(width * height * 4)
        for (y in 0 until height) for (x in 0 until width) {
            pixels.put((x * 255 / width).toByte()).put((y * 255 / height).toByte())
            pixels.put((if ((x / 9 + y / 7) % 2 == 0) 230 else 20).toByte()).put(255.toByte())
        }
        pixels.position(0)
        val texture = IntArray(1)
        glGenTextures(1, texture, 0)
        glBindTexture(GL_TEXTURE_2D, texture[0])
        glTexStorage2D(GL_TEXTURE_2D, 1, GL_RGBA8, width, height)
        glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, width, height, GL_RGBA, GL_UNSIGNED_BYTE, pixels)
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
