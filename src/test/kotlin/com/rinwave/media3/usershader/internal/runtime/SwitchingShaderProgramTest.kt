@file:OptIn(UnstableApi::class)

package com.rinwave.media3.usershader.internal.runtime

import androidx.annotation.OptIn
import androidx.media3.common.GlObjectsProvider
import androidx.media3.common.GlTextureInfo
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.GlShaderProgram
import java.lang.reflect.Proxy
import java.util.concurrent.Executor
import kotlin.test.*

class SwitchingShaderProgramTest {
    private val gl = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(GlObjectsProvider::class.java)) { _, _, _ -> null } as GlObjectsProvider
    private var ids = 0
    private fun texture() = (++ids).let { GlTextureInfo(it, it, 0, 4, 4) }

    /** Behaves like Media3's BaseGlShaderProgram. */
    private inner class Program(val capacity: Int) : GlShaderProgram {
        val used = mutableListOf<GlTextureInfo>()
        var released = 0
        lateinit var input: GlShaderProgram.InputListener
        lateinit var output: GlShaderProgram.OutputListener
        override fun setInputListener(inputListener: GlShaderProgram.InputListener) {
            input = inputListener
            repeat(capacity) { input.onReadyToAcceptInputFrame() }
        }
        override fun setOutputListener(outputListener: GlShaderProgram.OutputListener) { output = outputListener }
        override fun setErrorListener(executor: Executor, errorListener: GlShaderProgram.ErrorListener) = Unit
        override fun queueInputFrame(provider: GlObjectsProvider, inputTexture: GlTextureInfo, presentationTimeUs: Long) {
            check(released == 0 && used.size < capacity)
            val out = texture().also { used += it }
            input.onInputFrameProcessed(inputTexture)
            output.onOutputFrameAvailable(out, presentationTimeUs)
        }
        override fun releaseOutputFrame(outputTexture: GlTextureInfo) {
            check(released == 0 && used.remove(outputTexture))
            input.onReadyToAcceptInputFrame()
        }
        override fun signalEndOfCurrentInputStream() = output.onCurrentOutputStreamEnded()
        override fun flush() {
            used.clear()
            input.onFlush()
            repeat(capacity) { input.onReadyToAcceptInputFrame() }
        }
        override fun release() { released++ }
    }

    private var upcoming: Program? = null
    private var credits = 0
    private var ended = 0
    private var finished = 0
    private val shown = ArrayDeque<GlTextureInfo>()

    private fun switching(capacity: Int) = SwitchingShaderProgram(capacity, { finished++ }) { _, _ -> upcoming.also { upcoming = null } }.apply {
        setInputListener(object : GlShaderProgram.InputListener {
            override fun onReadyToAcceptInputFrame() { credits++ }
            override fun onFlush() { credits = 0 }
        })
        setOutputListener(object : GlShaderProgram.OutputListener {
            override fun onOutputFrameAvailable(outputTexture: GlTextureInfo, presentationTimeUs: Long) { shown += outputTexture }
            override fun onCurrentOutputStreamEnded() { ended++ }
        })
    }

    private fun SwitchingShaderProgram.frame() {
        check(credits-- > 0)
        queueInputFrame(gl, texture(), 0)
    }

    @Test fun replacesAnIdleProgramAtOnce() {
        val programs = List(2) { Program(1) }
        val switching = switching(1)
        assertEquals(1, credits)
        for (program in programs) {
            upcoming = program
            switching.frame()
            assertEquals(0, credits)
            switching.releaseOutputFrame(shown.removeFirst())
            assertEquals(1, credits)
        }
        assertEquals(listOf(1, 0), programs.map { it.released })
        switching.release()
        assertEquals(listOf(1, 1), programs.map { it.released })
    }

    @Test fun aReplacedProgramLivesUntilItsOutputsReturn() {
        val (old, new) = List(2) { Program(3) }
        val switching = switching(3)
        upcoming = old
        repeat(2) { switching.frame() }
        upcoming = new
        switching.frame()
        assertEquals(0, credits)
        switching.releaseOutputFrame(shown.removeFirst())
        assertEquals(0, old.released)
        switching.releaseOutputFrame(shown.removeFirst())
        assertEquals(1, old.released)
        assertEquals(2, credits)
        repeat(2) { switching.frame() }
        while (shown.isNotEmpty()) switching.releaseOutputFrame(shown.removeFirst())
        assertEquals(3, credits)
        assertEquals(0, new.released)
    }

    @Test fun flushReleasesReplacedProgramsAndIgnoresLateReturns() {
        val (old, new) = List(2) { Program(2) }
        val switching = switching(2)
        upcoming = old
        switching.frame()
        upcoming = new
        switching.frame()
        switching.flush()
        assertEquals(listOf(1, 0), listOf(old.released, new.released))
        assertEquals(2, credits)
        while (shown.isNotEmpty()) switching.releaseOutputFrame(shown.removeFirst())
        assertEquals(2, credits)
        switching.release()
        assertEquals(listOf(1, 1), listOf(old.released, new.released))
    }

    @Test fun worksBeforeTheFirstFrame() {
        val switching = switching(2)
        switching.signalEndOfCurrentInputStream()
        assertEquals(1, ended)
        switching.flush()
        assertEquals(2, credits)
        switching.release()
    }

    @Test fun tellsOnceThatItWasReleased() {
        val program = switching(1)
        program.release()
        program.release()
        assertEquals(1, finished)
    }
}
