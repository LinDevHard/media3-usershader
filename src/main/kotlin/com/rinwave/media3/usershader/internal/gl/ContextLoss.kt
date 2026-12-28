package com.rinwave.media3.usershader.internal.gl

import android.opengl.GLES30.*
import androidx.media3.common.util.UnstableApi
import com.rinwave.media3.usershader.GpuContextLostException
import com.rinwave.media3.usershader.UserShaderImageProcessor
import java.nio.ByteBuffer

/*
 * Detects a GPU reset that has killed the current context. Media3 creates its context without reset
 * notification, and Adreno then reports no GL error at all: draws do nothing and reads return zeros.
 * The error must come before `eglSwapBuffers`, where Adreno's driver kills the whole process.
 */

/** Cheap check for every frame: once the driver has noticed the loss, it cannot create a fence. */
internal fun checkContextAlive() {
    val fence = glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE, 0)
    if (fence == 0L) throwContextLost()
    glDeleteSync(fence)
}

/**
 * Waits for the GPU and proves that it still works, by filling one pixel and reading it back.
 * An empty fence is not enough: it succeeds until the driver has rejected real work. The pixel is
 * not enough either: after a reset it can hold whatever was in memory. So the fence comes last.
 */
@UnstableApi
internal fun proveContextAlive() {
    val binding = IntArray(2)
    glGetIntegerv(GL_FRAMEBUFFER_BINDING, binding, 0)
    glGetIntegerv(GL_TEXTURE_BINDING_2D, binding, 1)
    val clear = FloatArray(4)
    glGetFloatv(GL_COLOR_CLEAR_VALUE, clear, 0)
    val texture = IntArray(1)
    val framebuffer = IntArray(1)
    val pixel = ByteBuffer.allocateDirect(4)
    glGenTextures(1, texture, 0)
    glGenFramebuffers(1, framebuffer, 0)
    glBindTexture(GL_TEXTURE_2D, texture[0])
    UserShaderImageProcessor.allocateReadbackStorage(1, 1)
    glBindFramebuffer(GL_FRAMEBUFFER, framebuffer[0])
    glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, texture[0], 0)
    glClearColor(1f, 1f, 1f, 1f)
    glClear(GL_COLOR_BUFFER_BIT)
    glReadPixels(0, 0, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, pixel)
    glClearColor(clear[0], clear[1], clear[2], clear[3])
    glBindFramebuffer(GL_FRAMEBUFFER, binding[0])
    glBindTexture(GL_TEXTURE_2D, binding[1])
    glDeleteFramebuffers(1, framebuffer, 0)
    glDeleteTextures(1, texture, 0)
    if (pixel.get(3).toInt() == 0) throwContextLost()
    checkContextAlive()
}

internal fun throwContextLost(): Nothing {
    // A lost context leaves errors behind. The next owner of this thread must not find them.
    for (i in 0 until 8) if (glGetError() == GL_NO_ERROR) break
    throw GpuContextLostException("the GPU reset and the GL context is lost; the shader is probably too heavy")
}
