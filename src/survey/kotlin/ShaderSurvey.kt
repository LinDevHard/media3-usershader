package com.rinwave.media3.usershader

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Runs every shader that `tools/shader-survey/survey.py run` pushed and stores the pictures.
 * Skipped without the script's `survey` argument. A restart goes on after the shader that
 * ended the process.
 */
@UnstableApi
class ShaderSurvey {
    @Test fun survey() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val source = InstrumentationRegistry.getArguments().getString("survey")
        assumeTrue("run through tools/shader-survey/survey.py", source != null)
        val out = File(instrumentation.targetContext.getExternalFilesDir(null), "survey").apply { mkdirs() }
        val results = File(out, "results.tsv")
        val started = File(out, "started.txt")
        val done = results.lines().map { it.substringBefore('\t') }.toMutableSet()
        started.lines().lastOrNull()?.takeIf { it !in done }?.let {
            results.appendText("$it\tCRASH\t0\t-\t-\tthe process ended\n")
            done += it
        }
        for (line in File(source, "cases.tsv").readLines()) {
            val (name, input, scale) = line.split('\t')
            if (name in done) continue
            started.appendText("$name\n")
            val row = try {
                run(File(source, name), input, scale.toFloat(), File(out, "$name.png"))
            } catch (e: Exception) {
                "THROW\t0\t-\t-\t${e.javaClass.simpleName}: ${e.message}"
            }
            results.appendText("$name\t${row.replace("\n", " | ")}\n")
        }
    }

    /** Status, pass count, output size, milliseconds and the failure, separated by tabs. */
    private fun run(shader: File, input: String, scale: Float, picture: File): String {
        val bitmap = InstrumentationRegistry.getInstrumentation().context.assets.open("oracle/input-$input.png").use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inScaled = false })!!
        }
        val target = Size((bitmap.width * scale).toInt(), (bitmap.height * scale).toInt())
        return UserShaderImageProcessor(UserShaderParser.parse(shader.readText()), targetSize = target).use {
            it.diagnostics.passMergingEnabled = InstrumentationRegistry.getArguments().getString("merging") == "true"
            // The references leave the scaling to libplacebo's bilinear filter.
            it.scaler = ShaderScaler.Bilinear
            val start = System.nanoTime()
            val result = it.process(bitmap)
            val ms = (System.nanoTime() - start) / 1_000_000
            picture.outputStream().use { file -> result.bitmap.compress(Bitmap.CompressFormat.PNG, 100, file) }
            val failure = result.stats.degradedReason
            "${if (failure == null) "OK" else "FAIL"}\t${result.stats.passes.count { pass -> !pass.description.startsWith("<scale-bilinear>") }}\t" +
                "${result.bitmap.width}x${result.bitmap.height}\t$ms\t${failure.orEmpty()}"
        }
    }

    private fun File.lines(): List<String> = if (exists()) readLines() else emptyList()
}
