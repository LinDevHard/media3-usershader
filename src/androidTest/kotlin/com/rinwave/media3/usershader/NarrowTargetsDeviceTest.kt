package com.rinwave.media3.usershader

import android.graphics.Bitmap
import android.graphics.Color
import android.opengl.GLES30.*
import android.os.Bundle
import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import com.rinwave.media3.usershader.internal.graph.RuntimeCapabilities
import com.rinwave.media3.usershader.internal.graph.ShaderGraphPlanner
import com.rinwave.media3.usershader.internal.optimization.merged
import java.io.File
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Narrow targets must give the picture of wide ones. */
@UnstableApi
class NarrowTargetsDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val arguments = InstrumentationRegistry.getArguments()

    @Test fun matchesWideTargets() {
        val clamp = "engine/anime4k/Anime4K_Clamp_Highlights.glsl"
        val fsrcnnx = "usershader/FSRCNNX_x2_8-0-4-1.glsl"
        for (path in listOf(fsrcnnx, clamp, "usershader/KrigBilateral.glsl", "usershader/CuNNy-fast-DS.glsl", "usershader/FastBilateral.glsl")) {
            val document = UserShaderParser.parse(instrumentation.context.assets.open(path).bufferedReader().use { it.readText() })
            for (merging in listOf(false, true)) onGl {
                val result = compare(document, 161, 91, merging)
                assertNull(result.reason, path)
                assertTrue(result.narrow > 0, "$path has no narrow target")
                assertEquals(0f, result.max, "$path, merging $merging")
            }
        }
    }

    /** Two targets of one draw may have different formats, and narrow ones are filtered like wide ones. */
    @Test fun mixesFormatsInOneDraw() = onGl {
        fun pass(save: String, binds: String, hook: String) =
            "//!HOOK MAIN\n${binds.split(' ').joinToString("") { "//!BIND $it\n" }}//!SAVE $save\nvec4 hook() { return $hook; }\n"
        val document = UserShaderParser.parse(
            pass("A", "HOOKED", "HOOKED_texOff(vec2(-1, 0)) * 3.0 - 1.0") + pass("B", "HOOKED", "HOOKED_texOff(vec2(1, 0))") +
                pass("MAIN", "A B", "B_texOff(vec2(1, 0)) + vec4(A_texOff(vec2(0.3, 0.7)).x)"),
        )
        val result = compare(document, 161, 91, merging = true)
        assertNull(result.reason)
        assertEquals(1 to 1, result.merged to result.narrow)
        assertEquals(0f, result.max)
    }

    /** The branch that the driver compiles decides, not the one that is easy to read. */
    @Test fun keepsTheColoursOfTheActiveBranch() {
        fun source(type: String) = """
            //!HOOK MAIN
            //!BIND HOOKED
            //!SAVE AUX
            #define COLOR vec4
            #ifdef GL_ES
            $type hook() { return vec4(0.0, 1.0, 0.0, 1.0); }
            #else
            vec4 hook() { return vec4(1.0, 0.0, 0.0, 1.0); }
            #endif

            //!HOOK MAIN
            //!BIND AUX
            vec4 hook() { return AUX_tex(AUX_pos); }
        """.trimIndent()
        // The macro is unclear and stays wide. Without it both branches are known, and two channels are enough.
        for ((type, narrowTargets) in listOf("COLOR" to 0, "vec4" to 1)) {
            val document = UserShaderParser.parse(source(type))
            for (merging in listOf(false, true)) onGl {
                val result = compare(document, 161, 91, merging)
                assertNull(result.reason, type)
                assertEquals(0f, result.max, "$type, merging $merging")
                if (!merging) assertEquals(narrowTargets, result.narrow, type)
            }
            val input = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
            for (narrow in listOf(false, true)) {
                val config = shaderConfig { narrowTargetsEnabled = narrow }
                UserShaderImageProcessor(document, config).use { processor ->
                    assertEquals(Color.GREEN, processor.process(input).bitmap.getPixel(8, 8), "$type, narrow $narrow")
                }
            }
        }
    }

    /** Compares every shader in `-e corpus <folder on the device>`, or part `i/n` of them with `-e part i/n`. */
    @Test fun corpus() {
        val folder = arguments.getString("corpus")
        assumeTrue(folder != null)
        val (part, parts) = (arguments.getString("part") ?: "0/1").split('/').map { it.toInt() }
        val files = checkNotNull(File(folder!!).listFiles()).sorted().filterIndexed { i, _ -> i % parts == part }
        for (file in files) onGl {
            val result = try {
                val document = UserShaderParser.parse(file.readText())
                val merging = arguments.getString("merging") == "true"
                val caps = RuntimeCapabilities.probe()
                val plan = ShaderGraphPlanner.plan(document, 320, 180, 640, 360, caps)
                if (merging && plan.merged(caps.mergedReads) == plan) "nothing to merge" else compare(document, 320, 180, merging).toString()
            } catch (e: UserShaderException) {
                "rejected ${e.message?.take(80)}"
            }
            report("${file.name}\t$result")
        }
    }

    /** Times narrow against wide targets of `-e time <file on the device,...>` at `-e height`, alternating. */
    @Test fun time() {
        val paths = arguments.getString("time")
        assumeTrue(paths != null)
        val height = arguments.getString("height")?.toInt() ?: 1080
        val width = height * 16 / 9
        val rounds = arguments.getString("rounds")?.toInt() ?: 40
        val merging = arguments.getString("merging") == "true"
        for (path in paths!!.split(',')) onGl {
            val document = UserShaderParser.parse(File(path).readText())
            val input = gradient(width, height)
            val runs = listOf(false, true).map { narrow ->
                GraphRun(document, width, height, direct = true) { passMergingEnabled = merging; narrowTargetsEnabled = narrow }
            }
            val times = runs.map { mutableListOf<Double>() }
            repeat(rounds + 10) { round ->
                for (i in if (round % 2 == 0) listOf(0, 1) else listOf(1, 0)) {
                    val start = System.nanoTime()
                    repeat(FRAMES) { runs[i].draw(input) }
                    glFinish()
                    if (round >= 10) times[i] += (System.nanoTime() - start) / 1e6 / FRAMES
                }
            }
            val (wide, narrow) = times.map { it.sorted()[it.size / 2] }
            val paired = times[0].zip(times[1]).map { (a, b) -> b / a }.sorted()[rounds / 2]
            report("%s\t%dp\t%.2f -> %.2f ms\t%+.1f%%\tplan %d -> %d MiB\tbuild %.0f -> %.0f ms\t%s".format(File(path).name, height, wide, narrow, (paired - 1) * 100,
                runs[0].mebibytes, runs[1].mebibytes, runs[0].buildMs, runs[1].buildMs, runs[1].reason.orEmpty()))
            runs.forEach { it.close() }
        }
    }

    private class Result(val max: Float, val changed: Int, val narrow: Int, val merged: Int, val reason: String?) {
        override fun toString() = "max $max\tchanged $changed\tnarrow $narrow\t${reason.orEmpty().take(80).replace('\n', ' ')}"
    }

    private fun compare(document: ShaderDocument, width: Int, height: Int, merging: Boolean): Result {
        val input = gradient(width, height)
        val expected = GraphRun(document, width, height) { passMergingEnabled = merging; narrowTargetsEnabled = false }
            .use { assertEquals(0, it.diagnostics.narrowTargetCount); it.draw(input); it.pixels() }
        return GraphRun(document, width, height) { passMergingEnabled = merging }.use { run ->
            run.draw(input)
            val actual = run.pixels()
            assertEquals(GL_NO_ERROR, glGetError())
            assertEquals(expected.size, actual.size)
            var max = 0f
            var changed = 0
            for (i in expected.indices) if (expected[i].compareTo(actual[i]) != 0) {
                changed++
                max = maxOf(max, abs(expected[i] - actual[i]).let { if (it.isNaN()) Float.POSITIVE_INFINITY else it })
            }
            Result(max, changed, run.diagnostics.narrowTargetCount, run.diagnostics.mergedPassCount, run.reason)
        }
    }

    private fun report(text: String) = instrumentation.sendStatus(0, Bundle().apply { putString("narrow", text) })

    private companion object {
        const val FRAMES = 8
    }
}
