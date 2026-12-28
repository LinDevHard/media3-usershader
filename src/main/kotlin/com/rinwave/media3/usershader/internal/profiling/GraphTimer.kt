package com.rinwave.media3.usershader.internal.profiling

import android.annotation.TargetApi
import android.hardware.SyncFence
import android.opengl.EGL14
import android.opengl.EGL15
import android.opengl.EGLExt
import android.opengl.GLES20
import android.os.Build
import com.rinwave.media3.usershader.GpuTimingMethod
import com.rinwave.media3.usershader.ShaderDiagnostics
import com.rinwave.media3.usershader.internal.runtime.FramePacer

/** Times whole graphs and single passes without blocking. Results arrive some frames later. */
internal interface GraphTimer {
    val method: GpuTimingMethod

    /** Starts a sample of the pass with this index, or of the whole [GRAPH]. False when none was started. */
    fun begin(pass: Int = GRAPH): Boolean
    fun end()

    /** The newest whole-graph sample completed since the last call, or null. Pass samples go to the diagnostics. */
    fun poll(): Long?
    /** Never compare adjacent graphs across a Media3 discontinuity. */
    fun discontinuity() {}
    fun release()

    companion object {
        const val GRAPH = -1
        const val PRESENT = -2

        /** Call on the GL thread. Null when this context has no trustworthy timing. */
        fun create(diagnostics: ShaderDiagnostics, hasCompute: Boolean, pacer: FramePacer? = null): GraphTimer? {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && NativeFence.supported()) {
                return FenceTimer(diagnostics, pacer = pacer, fence = NativeFence::create)
            }
            // Adreno leaves compute passes out of timer queries. No number beats a wrong one.
            val misleading = hasCompute && GLES20.glGetString(GLES20.GL_RENDERER).orEmpty().contains("Adreno")
            return if (!misleading && GpuTimer.supported()) GpuTimer(diagnostics) else null
        }
    }
}

/** A point in the GL command stream that records when the GPU reached it. */
internal interface GraphFence {
    /** Monotonic time, or [PENDING] / [INVALID]. Never waits. */
    fun signalTimeNs(): Long
    fun close()

    companion object {
        const val PENDING = Long.MAX_VALUE
        const val INVALID = -1L
    }
}

/**
 * Brackets a graph with two fences and subtracts their signal times. The first
 * one signals when earlier GPU work is done, so a queued previous frame is not
 * counted. If the GPU was idle, some drivers (Adreno) report when it went idle, so
 * a sample never starts before the frame was submitted. Gaps are counted: time the
 * GPU spends waiting for this frame's commands, or on another app's work, belongs
 * to the result.
 */
internal class FenceTimer(
    private val diagnostics: ShaderDiagnostics,
    private val clock: () -> Long = System::nanoTime,
    private val pacer: FramePacer? = null,
    private val fence: () -> GraphFence?,
) : GraphTimer {
    private class Sample(val sequence: Long, val pass: Int, val submittedNs: Long, val start: GraphFence, val end: GraphFence) {
        var delayed = false

        fun close() {
            start.close()
            end.close()
        }
    }

    override val method: GpuTimingMethod get() = GpuTimingMethod.FENCE

    private val pending = ArrayDeque<Sample>(CAPACITY)
    private var started: GraphFence? = null
    private var submittedNs = 0L
    private var pass = GraphTimer.GRAPH

    private var sequence = 0L
    private var pacingAfter = 0L
    private var lastGraphSequence = -1L
    private var lastGraphEnd = 0L

    override fun discontinuity() {
        pacingAfter = ++sequence
    }

    override fun begin(pass: Int): Boolean {
        // Count all attempts, including missing fences and non-graph turns.
        sequence++
        poll()
        // The GPU is behind: skip this frame's sample instead of piling up fences.
        for (sample in pending) sample.delayed = true
        if (pending.size == CAPACITY) {
            diagnostics.countDropped()
            return false
        }
        this.pass = pass
        submittedNs = clock()
        started = fence()
        if (started == null) diagnostics.countDropped()
        return started != null
    }

    override fun end() {
        val start = started ?: return
        started = null
        val end = fence()
        if (end == null) {
            start.close()
            diagnostics.countDropped()
        } else {
            pending.addLast(Sample(sequence, pass, submittedNs, start, end))
        }
    }

    override fun poll(): Long? {
        var latest: Long? = null
        while (true) {
            val sample = pending.firstOrNull() ?: break
            val signalled = sample.start.signalTimeNs()
            val end = sample.end.signalTimeNs()
            val invalid = signalled == GraphFence.INVALID || end == GraphFence.INVALID
            if (!invalid && (signalled == GraphFence.PENDING || end == GraphFence.PENDING)) break
            // Both clocks are CLOCK_MONOTONIC.
            val start = maxOf(signalled, sample.submittedNs)
            if (!invalid && end > start) {
                diagnostics.pipeline?.gpu(sample.pass, end - start)
                if (sample.pass == GraphTimer.GRAPH) {
                    latest = end - start
                    diagnostics.onGraphSample?.invoke(end - start)
                    if (sample.sequence > pacingAfter) pacer?.sample(end - start)
                    val idle = if (sample.sequence == lastGraphSequence + 1 && start >= lastGraphEnd) {
                        (sample.submittedNs - lastGraphEnd).coerceAtLeast(0L)
                    } else null
                    diagnostics.pipeline?.graphFence(start - sample.submittedNs, idle)
                    lastGraphSequence = sample.sequence
                    lastGraphEnd = end
                } else {
                    diagnostics.addPassSample(sample.pass, end - start)
                }
                diagnostics.countCompleted(sample.delayed)
            } else {
                diagnostics.countDisjoint()
            }
            pending.removeFirst().close()
        }
        if (latest != null) diagnostics.gpuTimeNs = latest
        return latest
    }

    override fun release() {
        started?.close()
        started = null
        pending.forEach { it.close() }
        pending.clear()
    }

    private companion object {
        const val CAPACITY = 8
    }
}

/** `EGL_ANDROID_native_fence_sync`: the kernel timestamps the fence when the GPU signals it. */
@TargetApi(Build.VERSION_CODES.TIRAMISU)
private class NativeFence(private val fence: SyncFence) : GraphFence {
    override fun signalTimeNs(): Long = when (val time = fence.signalTime) {
        SyncFence.SIGNAL_TIME_PENDING -> GraphFence.PENDING
        SyncFence.SIGNAL_TIME_INVALID -> GraphFence.INVALID
        else -> time
    }

    override fun close() = fence.close()

    companion object {
        /** Creates one fence, because an advertised extension may still fail. */
        fun supported(): Boolean {
            val extensions = EGL14.eglQueryString(EGL14.eglGetCurrentDisplay(), EGL14.EGL_EXTENSIONS)
            if (extensions?.split(' ')?.contains("EGL_ANDROID_native_fence_sync") != true) return false
            return create()?.close() != null
        }

        fun create(): NativeFence? {
            val display = EGL14.eglGetCurrentDisplay()
            val sync = EGL15.eglCreateSync(
                display, EGLExt.EGL_SYNC_NATIVE_FENCE_ANDROID, longArrayOf(EGL14.EGL_NONE.toLong()), 0,
            )
            if (sync == null || sync == EGL15.EGL_NO_SYNC) return null
            // The descriptor exists only once the fence command has been flushed.
            GLES20.glFlush()
            val fence = EGLExt.eglDupNativeFenceFDANDROID(display, sync)
            EGL15.eglDestroySync(display, sync)
            if (fence.isValid) return NativeFence(fence)
            fence.close()
            return null
        }
    }
}
