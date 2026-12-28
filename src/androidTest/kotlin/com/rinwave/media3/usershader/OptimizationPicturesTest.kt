package com.rinwave.media3.usershader

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.opengl.GLES30.*
import android.opengl.GLUtils
import android.os.Bundle
import android.util.Log
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import com.rinwave.media3.usershader.internal.graph.RuntimeCapabilities
import com.rinwave.media3.usershader.internal.graph.ShaderGraphPlanner
import com.rinwave.media3.usershader.internal.optimization.SharedMemory
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.AfterClass
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * Draws every active case of `oracle-cases.txt` as written and with each optimization, and compares the pictures.
 *
 * [UserShaderOracleTest] allows for rounding between two renderers, up to 24 steps of 255. Here both pictures come
 * from the same GPU, so an optimization that moves a few pixels shows. The numbers are compared as floats, before
 * they are rounded or clamped. A case that an optimization does not change is reported as such, not as equal.
 */
@UnstableApi
@RunWith(Parameterized::class)
internal class OptimizationPicturesTest(private val case: OracleCase) {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val assets = instrumentation.context.assets

    /** One way to run the graph. [applied] proves that the picture did not come from the unchanged graph. */
    private class Variant(
        val name: String,
        val tolerance: Float,
        val direct: Boolean = false,
        val precision: ComputePrecision = ComputePrecision.HIGH,
        val capabilities: (RuntimeCapabilities) -> RuntimeCapabilities = { it },
        val applied: (before: GraphRun, after: GraphRun) -> Boolean,
        val options: ShaderDiagnostics.() -> Unit = {},
    )

    @Test fun keepsThePicture() = onGl {
        val source = assets.open("usershader/${case.shader}").bufferedReader().use { it.readText() }
        val document = UserShaderParser.parse(if (case.raw) OracleCase.withoutOffsets(source) else source)
        val picture = assets.open(case.inputPicture).use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inScaled = false })
        } ?: error("cannot decode ${case.inputPicture}")
        val (width, height) = picture.width to picture.height
        val target = Size((width * case.scale).toInt(), (height * case.scale).toInt())
        val scaler = when (case.scaler) {
            "bilinear" -> ShaderScaler.Bilinear
            "bicubic" -> ShaderScaler.Bicubic
            "lanczos" -> ShaderScaler.Lanczos
            else -> null
        }
        val input = texture(picture)
        // Something else must be in the targets first, or pixels that a pass forgets would look right.
        val other = gradient(width, height)
        val unchanged = RuntimeCapabilities.probe().copy(workgroupThreads = Int.MAX_VALUE)

        fun graph(caps: RuntimeCapabilities) =
            ShaderGraphPlanner.plan(document, width, height, target.width, target.height, caps, emptyMap(), scaler)
        val written = graph(unchanged)
        val shared = written.passes.mapNotNull { step -> step.pass.compute?.let { SharedMemory.bytes(step.pass.body, it) } }.maxOrNull() ?: 0
        // One byte less than the largest pass needs, so that it has to be packed.
        val tight = { caps: RuntimeCapabilities -> caps.copy(sharedMemoryLimit = (shared - 1).coerceAtLeast(0).toInt()) }
        val packsShared = written.passes.any { step ->
            step.pass.compute?.let { SharedMemory.fit(step.pass.body, it, tight(unchanged).sharedMemoryLimit) != step.pass.body } == true
        }
        val small = { caps: RuntimeCapabilities -> caps.copy(workgroupThreads = WORKGROUP_THREADS) }
        val shrinks = graph(small(unchanged)).passes.map { it.pass.compute } != written.passes.map { it.pass.compute }

        val variants = listOf(
            Variant("target reuse", EXACT, applied = { before, after -> after.targetBytes < before.targetBytes }) { targetReuseEnabled = true },
            Variant("luma packing", EXACT, applied = { _, after -> after.diagnostics.lumaPackingActive }) { lumaPackingEnabled = true },
            Variant("narrow targets", EXACT, applied = { _, after -> after.diagnostics.narrowTargetCount > 0 }) { narrowTargetsEnabled = true },
            Variant("pass merging", ROUNDING, applied = { _, after -> after.diagnostics.mergedPassCount > 0 }) { passMergingEnabled = true },
            Variant("direct output", ROUNDING, direct = true, applied = { _, after -> after.diagnostics.directRenderingActive }),
            Variant("small workgroups", ROUNDING, capabilities = small, applied = { _, _ -> shrinks }),
            Variant("packed shared memory", ROUNDING, capabilities = tight, applied = { _, _ -> packsShared }),
        ) + listOf(ComputePrecision.MIXED_STORAGE, ComputePrecision.MIXED).map { precision ->
            Variant("precision $precision", PRECISION, precision = precision, applied = { _, after -> after.diagnostics.effectiveComputePrecision == precision })
        } + listOf(false, true).map { merging ->
            // What an app gets. Two optimizations may each be right and still not fit together.
            Variant(if (merging) "defaults and merging" else "defaults", ROUNDING, direct = true, capabilities = { RuntimeCapabilities.probe() }, applied = { _, _ -> true }) {
                targetReuseEnabled = true
                lumaPackingEnabled = true
                narrowTargetsEnabled = true
                passMergingEnabled = merging
            }
        }

        fun run(variant: Variant?) = GraphRun(
            document, width, height, variant?.direct == true, target, scaler, variant?.precision ?: ComputePrecision.HIGH,
            { variant?.capabilities?.invoke(unchanged) ?: unchanged },
        ) {
            targetReuseEnabled = false
            lumaPackingEnabled = false
            narrowTargetsEnabled = false
            passMergingEnabled = false
            variant?.options?.invoke(this)
        }
        fun pixels(run: GraphRun): FloatArray {
            assertNull(run.reason, "$case fell back to a copy")
            run.draw(other)
            run.draw(input)
            return run.pixels().also { assertEquals(GL_NO_ERROR, glGetError(), "$case") }
        }

        val wrong = mutableListOf<String>()
        run(null).use { plain ->
            val before = pixels(plain)
            assertTrue(plain.passes.isNotEmpty(), "$case runs no pass")
            for (variant in variants) run(variant).use { optimized ->
                val after = pixels(optimized)
                assertEquals(plain.size, optimized.size, "$case, ${variant.name}")
                val difference = PictureDifference(before, after, plain.size.width, variant.tolerance)
                val applied = variant.applied(plain, optimized)
                if (applied) used += variant.name
                offered += variant.name
                report("$case\t${variant.name}\t${if (applied) "$difference" else "does not apply"}")
                // Also when it does not apply: then nothing at all may change.
                if (difference.wrong > 0) {
                    wrong += "${variant.name}: $difference"
                    save("$case-${variant.name}", before, after, plain.size)
                }
            }
        }
        glDeleteTextures(2, intArrayOf(input, other), 0)
        assertEquals(emptyList(), wrong, "$case")
    }

    private val GraphRun.targetBytes get() = checkNotNull(diagnostics.plannedMemory).targetBytes

    private fun texture(bitmap: Bitmap): Int {
        val texture = IntArray(1)
        glGenTextures(1, texture, 0)
        glBindTexture(GL_TEXTURE_2D, texture[0])
        for (filter in listOf(GL_TEXTURE_MIN_FILTER, GL_TEXTURE_MAG_FILTER)) glTexParameteri(GL_TEXTURE_2D, filter, GL_LINEAR)
        for (wrap in listOf(GL_TEXTURE_WRAP_S, GL_TEXTURE_WRAP_T)) glTexParameteri(GL_TEXTURE_2D, wrap, GL_CLAMP_TO_EDGE)
        GLUtils.texImage2D(GL_TEXTURE_2D, 0, bitmap, 0)
        return texture[0]
    }

    private fun report(text: String) {
        Log.i(TAG, text)
        instrumentation.sendStatus(0, Bundle().apply { putString("picture", text) })
    }

    /** One PNG with the picture before, after, and the difference from black to white at eight steps of 255. */
    private fun save(name: String, before: FloatArray, after: FloatArray, size: Size) {
        fun channel(value: Float) = if (value.isNaN()) 0 else (value.coerceIn(0f, 1f) * 255).toInt()
        fun picture(value: (Int) -> Float) = IntArray(size.width * size.height) { i ->
            Color.rgb(channel(value(i * 4)), channel(value(i * 4 + 1)), channel(value(i * 4 + 2)))
        }
        val sheet = Bitmap.createBitmap(size.width * 3, size.height, Bitmap.Config.ARGB_8888)
        val parts = listOf(picture { before[it] }, picture { after[it] }, picture { PictureDifference.step(before[it], after[it]) * 32 })
        for ((i, part) in parts.withIndex()) sheet.setPixels(part, 0, size.width, i * size.width, 0, size.width, size.height)
        val folder = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")?.let(::File)
            ?: instrumentation.targetContext.getExternalFilesDir("optimizations") ?: return
        folder.mkdirs()
        val file = File(folder, "optimization-${name.replace(' ', '-')}.png")
        file.outputStream().use { sheet.compress(Bitmap.CompressFormat.PNG, 100, it) }
        Log.i(TAG, "$name: before, after and difference saved to ${file.absolutePath}")
    }

    companion object {
        private const val TAG = "OptimizationPictures"
        private const val EXACT = 0f

        /** Another program may round differently, half a step of 255. */
        private const val ROUNDING = 0.002f

        /** As in [ComputePrecisionTest]. */
        private const val PRECISION = 8f / 255

        /** The limit for Adreno, forced on every GPU. */
        private const val WORKGROUP_THREADS = 128

        private val offered = mutableSetOf<String>()
        private val used = mutableSetOf<String>()

        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun cases(): List<OracleCase> = InstrumentationRegistry.getInstrumentation().context.assets
            .open("oracle-cases.txt").bufferedReader().use { OracleCase.parse(it.readText()) }.filterNot { it.idle }

        /** Otherwise an optimization that is never applied would pass. Only for a run of all cases. */
        @JvmStatic
        @AfterClass
        fun everyOptimizationWasCompared() {
            if (InstrumentationRegistry.getArguments().getString("class")?.contains('#') == true) return
            assertEquals(emptySet(), offered - used, "these optimizations changed no case")
        }
    }
}
