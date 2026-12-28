package com.rinwave.media3.usershader

import android.graphics.Bitmap
import android.graphics.Color
import android.opengl.GLES30.*
import android.os.Bundle
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import com.rinwave.media3.usershader.internal.gl.OffscreenEgl
import com.rinwave.media3.usershader.internal.runtime.UserShaderProgram
import java.io.File
import java.nio.ByteBuffer
import java.util.zip.CRC32
import kotlin.test.AfterTest
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

@UnstableApi
class ProgramCacheDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val arguments = InstrumentationRegistry.getArguments()
    private val folder = File(instrumentation.targetContext.cacheDir, "program-cache-test").apply { deleteRecursively() }
    private val picture = Bitmap.createBitmap(64, 36, Bitmap.Config.ARGB_8888).apply {
        for (y in 0 until height) for (x in 0 until width) setPixel(x, y, Color.rgb(x * 4, y * 7, (x * y) % 256))
    }

    @AfterTest fun cleanUp() { folder.deleteRecursively() }

    private fun asset(name: String) = UserShaderParser.parse(
        instrumentation.context.assets.open("usershader/$name").bufferedReader().use { it.readText() },
    )

    private class Drawn(val pixels: IntArray, val hits: Int, val misses: Int, val merged: Int, val refusals: List<OptimizationRefusal>)

    /** Every call is a new GL context. */
    private fun run(document: ShaderDocument, cached: Boolean = true, merging: Boolean = false): Drawn =
        UserShaderImageProcessor(document, targetSize = Size(128, 72)).use {
            if (cached) it.programCache = ShaderProgramCache(folder, 1 shl 24)
            it.diagnostics.passMergingEnabled = merging
            val result = it.process(picture)
            assertNull(result.stats.degradedReason)
            val pixels = IntArray(result.bitmap.width * result.bitmap.height)
            result.bitmap.getPixels(pixels, 0, result.bitmap.width, 0, 0, result.bitmap.width, result.bitmap.height)
            it.diagnostics.run { Drawn(pixels, programCacheHits, programCacheMisses, mergedPassCount, optimizationRefusals) }
        }

    private fun files() = folder.listFiles().orEmpty()

    @Test fun drawsTheSamePictureFromTheCache() {
        for (name in listOf("FSRCNNX_x2_8-0-4-1.glsl", "ravu-r3.hook", "ArtCNN_C4F16.glsl", "KrigBilateral.glsl")) {
            for (merging in listOf(false, true)) {
                folder.deleteRecursively()
                val document = asset(name)
                val plain = run(document, cached = false, merging)
                val expected = plain.pixels
                assertEquals(0 to 0, plain.hits to plain.misses)
                assertEquals(merging && name.startsWith("FSRCNNX"), plain.merged > 0, "$name: ${plain.refusals}")
                val first = run(document, merging = merging)
                assertTrue(expected.contentEquals(first.pixels), name)
                val stored = files().size
                assertTrue(stored > 1, "this driver stores no programs")
                assertTrue(first.misses >= stored, "$name: ${first.misses} of $stored")
                val second = run(document, merging = merging)
                assertTrue(second.hits >= stored, "$name: ${second.hits} of $stored")
                assertEquals(0, second.misses, name)
                assertEquals(first.merged, second.merged, name)
                assertTrue(expected.contentEquals(second.pixels), name)
                assertEquals(stored, files().size)
            }
        }
    }

    /** The checksum is right in all of these, so only the driver can refuse them. */
    @Test fun survivesProgramsThatTheDriverRefuses() {
        val document = asset("Anime4K_Upscale_CNN_x2_S.glsl")
        val expected = run(document).pixels
        val kept = files().associate { it.name to it.readBytes() }
        fun file(format: Int, bytes: ByteArray) = ByteBuffer.allocate(16 + bytes.size)
            .putInt(0x55535031).putInt(format).putLong(CRC32().apply { update(bytes) }.value).put(bytes).array()
        for ((why, damage) in listOf<Pair<String, (Int, ByteArray) -> ByteArray>>(
            "unknown format" to { _, bytes -> file(1, bytes) },
            "noise" to { format, bytes -> file(format, ByteArray(bytes.size) { (it * 31).toByte() }) },
            "too short" to { format, bytes -> file(format, bytes.copyOf(bytes.size / 2)) },
        )) {
            for ((name, content) in kept) {
                val format = ByteBuffer.wrap(content).getInt(4)
                File(folder, name).writeBytes(damage(format, content.copyOfRange(16, content.size)))
            }
            val actual = run(document)
            assertEquals(0, actual.hits, why)
            assertTrue(actual.refusals.any { it.optimization == ShaderOptimization.PROGRAM_CACHE }, why)
            assertTrue(expected.contentEquals(actual.pixels), why)
            assertTrue(run(document).hits > 0, "$why: not stored again")
        }
    }

    /**
     * Times the graph and its first frame. Run it twice with the same `-e startup <number>`: the first
     * process compiles, the second one shows what Android's own cache and ours save.
     */
    @Test fun startup() {
        val nonce = arguments.getString("startup")?.toInt()
        assumeTrue(nonce != null)
        val cache = File(instrumentation.targetContext.cacheDir, "program-cache-time")
        val names = arguments.getString("shaders")?.split(',') ?: listOf(
            "FSRCNNX_x2_8-0-4-1.glsl", "Anime4K_Upscale_CNN_x2_S.glsl", "ravu-r3.hook", "nnedi3-nns32-win8x4.hook",
            "ArtCNN_C4F16.glsl", "CuNNy-2x12-DS.glsl",
        )
        // Reading the assets and loading classes should not count for the first shader.
        start(asset("adaptive-sharpen.glsl"), null, 0)
        for ((index, name) in names.withIndex()) {
            val document = asset(name)
            // Both ways compile sources that this device has never seen.
            val ways = listOf(null, cache).let { if (index % 2 == 0) it else it.reversed() }.associateWith { way ->
                start(document, way, nonce!! * 2 + if (way == null) 0 else 1)
            }
            instrumentation.sendStatus(0, Bundle().apply {
                putString("merge", "$name\twithout ${ways[null]}\twith ${ways[cache]}")
            })
        }
        instrumentation.sendStatus(0, Bundle().apply {
            putString("merge", "${cache.listFiles().orEmpty().size} files, ${cache.listFiles().orEmpty().sumOf { it.length() } / 1024} KiB")
        })
        if (arguments.getString("last") == "true") cache.deleteRecursively()
        // Android writes its own cache a few seconds later.
        else Thread.sleep(5000)
    }

    private fun start(document: ShaderDocument, cache: File?, nonce: Int): String {
        val unseen = document.copy(passes = document.passes.map { it.copy(body = "${it.body}\nconst int unseen = $nonce;\n") })
        val egl = checkNotNull(OffscreenEgl.create())
        check(egl.makeCurrent())
        val diagnostics = ShaderDiagnostics().apply { passMergingEnabled = true }
        val program = UserShaderProgram(
            unseen, Size(2560, 1440), diagnostics = diagnostics, programCache = { cache?.let { ShaderProgramCache(it, 1 shl 24) } },
        ) { assertNull(it.degradedReason) }
        val ids = IntArray(3)
        try {
            glGenTextures(2, ids, 0)
            for ((i, size) in listOf(Size(1280, 720), Size(2560, 1440)).withIndex()) {
                glBindTexture(GL_TEXTURE_2D, ids[i])
                glTexStorage2D(GL_TEXTURE_2D, 1, GL_RGBA8, size.width, size.height)
            }
            glGenFramebuffers(1, ids, 2)
            glBindFramebuffer(GL_FRAMEBUFFER, ids[2])
            glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, ids[1], 0)
            val begin = System.nanoTime()
            program.configure(1280, 720)
            val configured = System.nanoTime()
            glBindFramebuffer(GL_FRAMEBUFFER, ids[2])
            program.drawFrame(ids[0], 0)
            glFinish()
            val drawn = System.nanoTime()
            return "%d + %d ms, %d cached".format((configured - begin) / 1_000_000, (drawn - configured) / 1_000_000, diagnostics.programCacheHits)
        } finally {
            program.release()
            egl.releaseCurrent()
            egl.destroy()
        }
    }
}
