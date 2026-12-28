package com.rinwave.media3.usershader

import android.opengl.GLES30
import android.util.Log
import com.rinwave.media3.usershader.internal.gl.OffscreenEgl
import com.rinwave.media3.usershader.internal.graph.RuntimeCapabilities
import com.rinwave.media3.usershader.internal.optimization.SharedMemory
import com.rinwave.media3.usershader.internal.optimization.WorkgroupSize

/**
 * What this device's GPU offers the user-shader runtime, probed once in a
 * throwaway offscreen context so the app can tell — before playback — which
 * shaders will run here.
 */
public data class GpuCapabilities(
    public val glesMajor: Int,
    public val glesMinor: Int,
    /** `GL_RENDERER`, e.g. "Adreno (TM) 740". */
    public val renderer: String,
    /** `GL_VENDOR`. */
    public val vendor: String,
    /** Full `GL_VERSION` string (driver build included). */
    public val glVersion: String,
    /**
     * An `RGBA16F` framebuffer is complete. Every pass renders into FP16
     * targets, so without it no shader graph can run at all.
     */
    public val fp16Renderable: Boolean,
) {
    /** ES 3.1+: compute passes, `//!BUFFER`, storage images and `textureGather`. */
    public val es31: Boolean get() = glesMajor > 3 || (glesMajor == 3 && glesMinor >= 1)

    /** One line for logs and the debug overlay. */
    public fun summary(): String =
        "$renderer · ES $glesMajor.$glesMinor · fp16 ${if (fp16Renderable) "yes" else "no"}"

    internal fun runtimeCapabilities(): RuntimeCapabilities =
        RuntimeCapabilities(
            gather = es31,
            compute = es31,
            ssbo = es31,
            sharedMemoryLimit = SharedMemory.reliableBytes(renderer),
            workgroupThreads = WorkgroupSize.fastThreads(renderer),
        )

    public companion object {
        private const val TAG = "UserShaderGpu"

        /**
         * Creates a 1×1 pbuffer ES 3 context, reads the version and strings and
         * test-renders an `RGBA16F` FBO the way the runtime does. Returns null
         * when no ES 3 context can be created (the runtime cannot run either).
         * Blocks for a few milliseconds — call it off the main thread.
         */
        @Suppress("TooGenericExceptionCaught")
        public fun probe(): GpuCapabilities? {
            // Include context creation and restoration in the best-effort probe.
            return try {
                val egl = OffscreenEgl.create() ?: return null
                try {
                    if (egl.makeCurrent()) readCapabilities() else null
                } finally {
                    egl.destroy()
                }
            } catch (e: RuntimeException) {
                Log.w(TAG, "GPU probe failed", e)
                null
            }
        }

        private fun readCapabilities(): GpuCapabilities {
            val major = IntArray(1)
            val minor = IntArray(1)
            GLES30.glGetIntegerv(GLES30.GL_MAJOR_VERSION, major, 0)
            GLES30.glGetIntegerv(GLES30.GL_MINOR_VERSION, minor, 0)
            return GpuCapabilities(
                glesMajor = major[0],
                glesMinor = minor[0],
                renderer = GLES30.glGetString(GLES30.GL_RENDERER).orEmpty(),
                vendor = GLES30.glGetString(GLES30.GL_VENDOR).orEmpty(),
                glVersion = GLES30.glGetString(GLES30.GL_VERSION).orEmpty(),
                fp16Renderable = canRender(GLES30.GL_RGBA16F),
            )
        }

        /** Tries a framebuffer with these colour formats, allocated like the runtime's pass targets. */
        internal fun canRender(vararg formats: Int): Boolean {
            val textures = IntArray(formats.size)
            val fbo = IntArray(1)
            GLES30.glGenTextures(textures.size, textures, 0)
            GLES30.glGenFramebuffers(1, fbo, 0)
            try {
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo[0])
                for ((i, format) in formats.withIndex()) {
                    GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textures[i])
                    GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, format, 4, 4)
                    GLES30.glFramebufferTexture2D(
                        GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0 + i, GLES30.GL_TEXTURE_2D, textures[i], 0,
                    )
                }
                GLES30.glDrawBuffers(formats.size, IntArray(formats.size) { GLES30.GL_COLOR_ATTACHMENT0 + it }, 0)
                val complete = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) ==
                    GLES30.GL_FRAMEBUFFER_COMPLETE
                return complete && GLES30.glGetError() == GLES30.GL_NO_ERROR
            } finally {
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
                GLES30.glDeleteFramebuffers(1, fbo, 0)
                GLES30.glDeleteTextures(textures.size, textures, 0)
            }
        }
    }
}
