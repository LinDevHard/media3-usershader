package com.rinwave.media3.usershader

import android.opengl.EGL14
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertIs
import org.junit.Test

/** Import check against the real driver: GLSL errors must surface before playback. */
class DeviceCheckTest {
    private val broken = "vec4 hook() { return missing_function(HOOKED_pos); }"

    private fun pass(body: String, extra: String = "") =
        listOf("//!HOOK MAIN", "//!BIND HOOKED", "//!DESC sample pass", extra, body).filter { it.isNotEmpty() }.joinToString("\n")

    @Test fun workingShadersPass() {
        assertEquals(ShaderCheck.Ok, UserShaderValidator.checkOnDevice(pass("vec4 hook() { return HOOKED_tex(HOOKED_pos); }")))
        val compute = "void hook() { imageStore(out_image, ivec2(gl_GlobalInvocationID.xy), vec4(1.0)); }"
        assertEquals(ShaderCheck.Ok, UserShaderValidator.checkOnDevice(pass(compute, "//!COMPUTE 8 8")))
    }

    @Test fun compilerErrorNamesThePass() {
        assertEquals(ShaderCheck.Ok, UserShaderValidator.check(pass(broken)))
        val result = assertIs<ShaderCheck.Unsupported>(UserShaderValidator.checkOnDevice(pass(broken)))
        assertContains(result.reason, "sample pass")
        assertContains(result.reason, "missing_function")
    }

    @Test fun passesGatedByScaleAreCompiled() {
        for (gate in listOf("//!WHEN OUTPUT.w MAIN.w >", "//!WHEN OUTPUT.w MAIN.w <", "//!WHEN OUTPUT.w MAIN.w =")) {
            assertIs<ShaderCheck.Unsupported>(UserShaderValidator.checkOnDevice(pass(broken, gate)), gate)
        }
    }

    @Test fun oversizedWorkgroupIsUnsupported() {
        val body = "void hook() { imageStore(out_image, ivec2(0), vec4(1.0)); }"
        val result = assertIs<ShaderCheck.Unsupported>(
            UserShaderValidator.checkOnDevice(pass(body, "//!COMPUTE 1 1 100000 1")),
        )
        assertContains(result.reason, "exceeds device limits")
    }

    @Test fun malformedFileIsInvalid() {
        assertIs<ShaderCheck.Invalid>(UserShaderValidator.checkOnDevice("not a shader"))
    }

    @Test fun callerContextIsRestored() {
        val before = EGL14.eglGetCurrentContext()
        UserShaderValidator.checkOnDevice(pass(broken))
        assertEquals(before, EGL14.eglGetCurrentContext())
    }
}
