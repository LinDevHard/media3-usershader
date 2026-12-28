package com.rinwave.media3.usershader

import android.graphics.BitmapFactory
import android.opengl.GLES30.*
import android.opengl.GLUtils
import android.os.Bundle
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import com.rinwave.media3.usershader.internal.adaptive.Measurement
import com.rinwave.media3.usershader.internal.adaptive.MeasuredInput
import com.rinwave.media3.usershader.internal.adaptive.measureShader
import com.rinwave.media3.usershader.internal.adaptive.sampleInputs
import com.rinwave.media3.usershader.internal.gl.FragmentProgram
import com.rinwave.media3.usershader.internal.gl.ResourceScope
import com.rinwave.media3.usershader.internal.gl.compileShaderProgram
import com.rinwave.media3.usershader.internal.runtime.UserShaderProgram
import java.util.Locale
import kotlin.test.*

/** Compares the drawn pictures with real frames, and checks that a shader with branches is timed by its slow one. */
@UnstableApi
class MeasuredInputTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val assets = instrumentation.context.assets
    private val size = Size(1280, 720)

    private fun report(text: String) = instrumentation.sendStatus(0, Bundle().apply { putString("inputs", text) })

    /** A small frame, repeated without scaling so that it keeps its detail. */
    private fun realFrame(name: String): MeasuredInput {
        val program = FragmentProgram(compileShaderProgram(listOf(GL_VERTEX_SHADER to VERTEX, GL_FRAGMENT_SHADER to TILE)), ResourceScope())
        val texture = IntArray(1).also { glGenTextures(1, it, 0) }[0]
        glBindTexture(GL_TEXTURE_2D, texture)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST)
        val bitmap = assets.open("oracle/input-colour-$name.png").use { BitmapFactory.decodeStream(it) }
        GLUtils.texImage2D(GL_TEXTURE_2D, 0, bitmap, 0)
        return MeasuredInput("real $name") {
            glUseProgram(program.id)
            glActiveTexture(GL_TEXTURE0)
            glBindTexture(GL_TEXTURE_2D, texture)
            program.draw()
        }
    }

    private fun measure(source: String, inputs: () -> List<MeasuredInput> = ::sampleInputs): Measurement.Timed {
        val document = UserShaderParser.parse(source)
        val result = measureShader(size, { diagnostics, onConfigured ->
            UserShaderProgram(document, Size(2560, 1440), diagnostics = diagnostics, allowDirect = true, onConfigured = onConfigured)
        }, inputs) {}
        return assertIs<Measurement.Timed>(result, "$result")
    }

    private fun ms(times: Map<String, Long>) =
        times.entries.joinToString { (name, ns) -> "%s %.2f".format(Locale.ROOT, name, ns / 1e6) }

    @Test fun comparesDrawnPicturesWithRealFrames() {
        val names = listOf(
            "Anime4K_Upscale_CNN_x2_S.glsl", "ravu-lite-r3.hook", "CuNNy-2x12-DS.glsl", "FSRCNNX_x2_8-0-4-1.glsl",
            "adaptive-sharpen.glsl", "nnedi3-nns32-win8x4.hook", "ArtCNN_C4F16.glsl",
        )
        for (name in names) {
            val source = assets.open("usershader/$name").bufferedReader().use { it.readText() }
            repeat(2) {
                val start = System.nanoTime()
                val times = measure(source) { sampleInputs() + listOf("frame", "live").map(::realFrame) }.byInput
                // The real frames come last, and a slow shader may have no time left for them.
                assertTrue(times.size >= 4, "$name: $times")
                report("$name: ${ms(times)} ms, took ${(System.nanoTime() - start) / 1_000_000} ms")
            }
        }
    }

    /** Leaves flat areas at once. On a single colour it looks many times faster than on a real frame. */
    @Test fun aBranchIsMeasuredWhereItIsSlow() {
        val source = """
            //!HOOK MAIN
            //!BIND HOOKED
            vec4 hook() {
                vec4 centre = HOOKED_texOff(0);
                float edge = 0.0;
                for (int i = 0; i < 4; i++) edge += distance(HOOKED_texOff(vec2(i % 2 * 2 - 1, i / 2 * 2 - 1)).rgb, centre.rgb);
                if (edge < 0.001) return centre;
                vec4 sum = vec4(0.0);
                for (int y = -6; y <= 6; y++) for (int x = -6; x <= 6; x++) sum += HOOKED_texOff(vec2(x, y));
                return sum / 169.0;
            }
        """.trimIndent()
        val measured = measure(source)
        report("branch: ${ms(measured.byInput)} ms")
        assertTrue(measured.gpuTimeNs > 2 * measured.byInput.getValue("flat"), "$measured")
        assertEquals(measured.byInput.values.max(), measured.gpuTimeNs)
    }

    private companion object {
        const val VERTEX = "#version 300 es\nin vec4 a_position;\nvoid main() { gl_Position = a_position; }\n"
        const val TILE = "#version 300 es\nprecision highp float;\nuniform sampler2D uTex;\nout vec4 frag_out;\n" +
            "void main() { frag_out = texelFetch(uTex, ivec2(gl_FragCoord.xy) % textureSize(uTex, 0), 0); }\n"
    }
}
