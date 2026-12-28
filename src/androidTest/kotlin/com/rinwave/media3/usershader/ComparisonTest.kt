package com.rinwave.media3.usershader

import android.opengl.GLES30.*
import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import com.rinwave.media3.usershader.internal.gl.OffscreenEgl
import com.rinwave.media3.usershader.internal.runtime.UserShaderProgram
import java.nio.ByteBuffer
import kotlin.test.assertEquals
import org.junit.Test

@UnstableApi
class ComparisonTest {
    @Test fun splitChangesBetweenFramesWithoutReconfiguration() {
        val egl = checkNotNull(OffscreenEgl.create())
        try {
            check(egl.makeCurrent())
            val shader = UserShaderParser.parse("""
                //!HOOK MAIN
                //!BIND HOOKED
                vec4 hook() { return vec4(0., 1., 0., 1.); }
            """.trimIndent())
            var split = .5f
            val effect = UserShaderGlEffect(shader).withComparison { split }
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val program = effect.toGlShaderProgram(context, false) as UserShaderProgram
            try {
                program.configure(8, 4)
                val textures = IntArray(2)
                glGenTextures(2, textures, 0)
                val framebuffer = IntArray(1)
                glGenFramebuffers(1, framebuffer, 0)
                glBindFramebuffer(GL_FRAMEBUFFER, framebuffer[0])
                for (texture in textures) {
                    glBindTexture(GL_TEXTURE_2D, texture)
                    glTexStorage2D(GL_TEXTURE_2D, 1, GL_RGBA8, 8, 4)
                    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
                    glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, texture, 0)
                    glClearColor(1f, 0f, 0f, 1f)
                    glClear(GL_COLOR_BUFFER_BIT)
                }
                val row = ByteBuffer.allocateDirect(32)
                for ((value, left) in listOf(.25f to 2, 2f to 8, -1f to 0, Float.NaN to 4)) {
                    split = value
                    program.drawFrame(textures[0], 0L)
                    glReadPixels(0, 1, 8, 1, GL_RGBA, GL_UNSIGNED_BYTE, row)
                    for (x in 0..7) {
                        assertEquals(if (x < left) 255 else 0, row.get(x * 4).toInt() and 255)
                        assertEquals(if (x < left) 0 else 255, row.get(x * 4 + 1).toInt() and 255)
                    }
                }
            } finally {
                program.release()
            }
        } finally {
            egl.releaseCurrent()
            egl.destroy()
        }
    }
}
