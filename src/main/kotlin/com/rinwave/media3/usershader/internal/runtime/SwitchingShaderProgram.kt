@file:OptIn(UnstableApi::class)

package com.rinwave.media3.usershader.internal.runtime

import androidx.annotation.OptIn
import androidx.media3.common.GlObjectsProvider
import androidx.media3.common.GlTextureInfo
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.GlShaderProgram
import com.rinwave.media3.usershader.UserShaderException
import java.util.concurrent.Executor

/**
 * Lets one program take over from another between two frames, without Media3 noticing.
 *
 * [next] runs before each frame with its size and gives a new program, or null to go on with the
 * current one. Every program must have [capacity] output textures. A replaced program lives until
 * Media3 has returned its last output, and no longer. [onRelease] runs once, at the end.
 */
internal class SwitchingShaderProgram(
    private val capacity: Int,
    private val onRelease: () -> Unit = {},
    private val next: (width: Int, height: Int) -> GlShaderProgram?,
) : GlShaderProgram {
    private var current: GlShaderProgram? = null
    private var released = false
    /** Outputs that Media3 holds, and the programs they belong to. */
    private val owners = mutableMapOf<GlTextureInfo, GlShaderProgram>()
    private var inputListener: GlShaderProgram.InputListener = object : GlShaderProgram.InputListener {}
    private var outputListener: GlShaderProgram.OutputListener = object : GlShaderProgram.OutputListener {}
    private var errorListener = GlShaderProgram.ErrorListener {}
    private var errorExecutor = Executor { it.run() }

    override fun setInputListener(inputListener: GlShaderProgram.InputListener) {
        this.inputListener = inputListener
        repeat(capacity - owners.size) { inputListener.onReadyToAcceptInputFrame() }
    }

    override fun setOutputListener(outputListener: GlShaderProgram.OutputListener) {
        this.outputListener = outputListener
    }

    override fun setErrorListener(executor: Executor, errorListener: GlShaderProgram.ErrorListener) {
        errorExecutor = executor
        this.errorListener = errorListener
        current?.setErrorListener(executor, errorListener)
    }

    override fun queueInputFrame(provider: GlObjectsProvider, inputTexture: GlTextureInfo, presentationTimeUs: Long) {
        try {
            next(inputTexture.width, inputTexture.height)?.let(::replace)
        } catch (e: VideoFrameProcessingException) {
            return fail(e)
        } catch (e: UserShaderException) {
            return fail(e)
        }
        checkNotNull(current).queueInputFrame(provider, inputTexture, presentationTimeUs)
    }

    private fun fail(e: Exception) =
        errorExecutor.execute { errorListener.onError(VideoFrameProcessingException.from(e)) }

    private fun replace(program: GlShaderProgram) {
        val old = current
        current = program
        // A program offers all its outputs at once. Media3 already counts them, from the first program.
        var attached = false
        program.setInputListener(object : GlShaderProgram.InputListener {
            override fun onReadyToAcceptInputFrame() { if (attached) inputListener.onReadyToAcceptInputFrame() }
            override fun onInputFrameProcessed(inputTexture: GlTextureInfo) = inputListener.onInputFrameProcessed(inputTexture)
            override fun onFlush() = inputListener.onFlush()
        })
        attached = true
        program.setOutputListener(object : GlShaderProgram.OutputListener {
            override fun onOutputFrameAvailable(outputTexture: GlTextureInfo, presentationTimeUs: Long) {
                owners[outputTexture] = program
                outputListener.onOutputFrameAvailable(outputTexture, presentationTimeUs)
            }
            override fun onCurrentOutputStreamEnded() = outputListener.onCurrentOutputStreamEnded()
        })
        program.setErrorListener(errorExecutor, errorListener)
        if (old != null && old !in owners.values) old.release()
    }

    override fun releaseOutputFrame(outputTexture: GlTextureInfo) {
        // Media3 may still return an output from before a flush.
        val owner = owners.remove(outputTexture) ?: return
        owner.releaseOutputFrame(outputTexture)
        if (owner !== current && owner !in owners.values) {
            try {
                owner.release()
            } catch (e: VideoFrameProcessingException) {
                fail(e)
            }
        }
    }

    override fun signalEndOfCurrentInputStream() {
        current?.signalEndOfCurrentInputStream() ?: outputListener.onCurrentOutputStreamEnded()
    }

    override fun flush() {
        releaseReplaced()
        owners.clear()
        val program = current
        if (program != null) return program.flush()
        inputListener.onFlush()
        repeat(capacity) { inputListener.onReadyToAcceptInputFrame() }
    }

    private fun releaseReplaced() = owners.values.filter { it !== current }.distinct().forEach { it.release() }

    override fun release() {
        try {
            releaseReplaced()
        } finally {
            owners.clear()
            val last = current
            current = null
            try {
                last?.release()
            } finally {
                if (!released) onRelease()
                released = true
            }
        }
    }
}
