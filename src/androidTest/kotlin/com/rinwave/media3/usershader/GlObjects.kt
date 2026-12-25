package com.rinwave.media3.usershader

import android.opengl.GLES30.*

/** Counts live objects of the current GL context. Drivers hand out small ids, so a scan finds all of them. */
internal data class GlObjects(
    val textures: Int, val framebuffers: Int, val buffers: Int, val programs: Int, val shaders: Int, val queries: Int,
) {
    companion object {
        private const val LAST_ID = 2048

        fun count(): GlObjects {
            fun live(test: (Int) -> Boolean) = (1..LAST_ID).count(test)
            return GlObjects(
                live(::glIsTexture), live(::glIsFramebuffer), live(::glIsBuffer),
                live(::glIsProgram), live(::glIsShader), live(::glIsQuery),
            )
        }
    }
}
