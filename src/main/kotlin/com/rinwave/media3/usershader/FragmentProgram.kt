@file:OptIn(UnstableApi::class)

package com.rinwave.media3.usershader

import android.opengl.GLES20
import androidx.annotation.OptIn
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * Fragment program with explicit construction ownership. Media3's GlProgram constructor
 * does not release its program/shader IDs on compilation failure, so imported GLSL uses
 * our exception-safe compiler. This wrapper binds the vertex attribute used
 * by the user-shader preamble and presenter; [owner] owns the linked program immediately.
 */
internal class FragmentProgram(vertex: String, fragment: String, owner: ResourceScope) {
    val id = owner.own(
        compileShaderProgram(listOf(GLES20.GL_VERTEX_SHADER to vertex, GLES20.GL_FRAGMENT_SHADER to fragment)),
    ) { GLES20.glDeleteProgram(it) }

    private val position = GLES20.glGetAttribLocation(id, "a_position")
    private val vertices: FloatBuffer = GlUtil.getNormalizedCoordinateBounds().let { values ->
        ByteBuffer.allocateDirect(values.size * Float.SIZE_BYTES)
            .order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
                put(values)
                position(0)
            }
    }

    fun draw() {
        // Media3 shares this context: FloatBuffer attributes require client-memory mode.
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        if (position >= 0) {
            GLES20.glEnableVertexAttribArray(position)
            GLES20.glVertexAttribPointer(position, 4, GLES20.GL_FLOAT, false, 0, vertices)
        }
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GlUtil.checkGlError()
    }
}
