package com.rinwave.media3.usershader

import android.opengl.GLES30.*
import androidx.media3.common.util.UnstableApi
import com.rinwave.media3.usershader.internal.gl.OffscreenEgl
import com.rinwave.media3.usershader.internal.runtime.UserShaderProgram
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Every GL object of a graph must be gone after a new size, a failed build or a release. */
@UnstableApi
class GraphTeardownTest {
    private val fragment = "//!TEXTURE lut\n//!SIZE 2 1\n//!FORMAT rgba8\n00ff00ff00ff00ff\n\n" +
        "//!HOOK MAIN\n//!BIND HOOKED\n//!SAVE A\n//!WIDTH HOOKED.w 2 *\nvec4 hook() { return HOOKED_tex(HOOKED_pos); }\n" +
        "//!HOOK MAIN\n//!BIND A\n//!BIND lut\nvec4 hook() { return A_tex(A_pos) * texture(lut, vec2(0.5)); }\n"
    private val compute = "//!TEXTURE image\n//!SIZE 8 8\n//!FORMAT rgba16f\n//!STORAGE\n\n" +
        "//!BUFFER state\n//!VAR float total\n//!STORAGE\n\n" +
        "//!HOOK MAIN\n//!BIND HOOKED\n//!BIND image\n//!BIND state\n//!COMPUTE 8 8\n" +
        "void hook() {\n  total = 1.0;\n  imageStore(image, ivec2(0), vec4(total));\n" +
        "  imageStore(out_image, ivec2(gl_GlobalInvocationID.xy), HOOKED_tex(HOOKED_pos));\n}\n"
    private val broken = fragment + "//!HOOK MAIN\n//!BIND HOOKED\nvec4 hook() { return missing; }\n"

    @Test fun fragmentGraphLeavesNothing() = checkTeardown(fragment, builds = true)

    @Test fun computeGraphLeavesNothing() {
        assumeTrue(GpuCapabilities.probe()?.es31 == true)
        checkTeardown(compute, builds = true)
    }

    @Test fun failedGraphLeavesNothing() = checkTeardown(broken, builds = false)

    private fun checkTeardown(source: String, builds: Boolean) {
        val document = UserShaderParser.parse(source)
        val egl = checkNotNull(OffscreenEgl.create())
        try {
            check(egl.makeCurrent())
            val frame = IntArray(2)
            val fbo = IntArray(1)
            glGenTextures(2, frame, 0)
            glGenFramebuffers(1, fbo, 0)
            glBindFramebuffer(GL_FRAMEBUFFER, fbo[0])
            for (id in frame) {
                glBindTexture(GL_TEXTURE_2D, id)
                glTexStorage2D(GL_TEXTURE_2D, 1, GL_RGBA8, 64, 64)
                glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, id, 0)
            }
            val before = GlObjects.count()
            var configured: GlObjects? = null
            repeat(3) {
                var stats: ShaderGraphRuntimeStats? = null
                val diagnostics = ShaderDiagnostics().apply { profilingEnabled = true }
                val program = UserShaderProgram(document, diagnostics = diagnostics) { stats = it }
                for ((width, height) in listOf(64 to 64, 48 to 32, 64 to 64)) {
                    program.configure(width, height)
                    assertEquals(builds, stats?.degradedReason == null, stats?.degradedReason)
                    repeat(3) { program.drawFrame(frame[0], 0L) }
                    assertEquals(GL_NO_ERROR, glGetError())
                    val now = GlObjects.count()
                    assertEquals(configured ?: now, now, "objects of a configured graph")
                    configured = now
                }
                program.release()
                // Programs in use are deleted when the next one replaces them.
                glUseProgram(0)
                assertEquals(before, GlObjects.count(), "objects after release")
            }
            assertTrue(configured != before, "the count must see the graph")
        } finally {
            egl.destroy()
        }
    }
}
