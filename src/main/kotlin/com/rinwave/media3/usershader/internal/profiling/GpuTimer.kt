package com.rinwave.media3.usershader.internal.profiling

import android.opengl.GLES30.*
import com.rinwave.media3.usershader.GpuTimingMethod
import com.rinwave.media3.usershader.ShaderDiagnostics

/** Poll old samples only. Never wait for a busy GPU or nest another client's query. */
internal class GpuTimer(private val diagnostics: ShaderDiagnostics) : GraphTimer {
    override val method: GpuTimingMethod get() = GpuTimingMethod.TIMER_QUERY
    private val ids = IntArray(4)
    private val passes = IntArray(4)
    private val delayed = BooleanArray(4)
    private val result = IntArray(1)
    private var head = 0
    private var pending = 0
    private var active = false

    init {
        glGenQueries(ids.size, ids, 0)
    }

    override fun poll(): Long? {
        var latest: Long? = null
        glGetIntegerv(DISJOINT, result, 0)
        if (result[0] != 0) {
            diagnostics.gpuTimeNs = null
            diagnostics.countDisjoint(pending)
            glDeleteQueries(ids.size, ids, 0)
            glGenQueries(ids.size, ids, 0)
            pending = 0
        }
        while (pending > 0) {
            glGetQueryObjectuiv(ids[head], GL_QUERY_RESULT_AVAILABLE, result, 0)
            if (result[0] == 0) break
            glGetQueryObjectuiv(ids[head], GL_QUERY_RESULT, result, 0)
            val ns = result[0].toLong() and 0xffffffffL
            if (ns in 1 until 0xffffffffL) {
                diagnostics.pipeline?.gpu(passes[head], ns)
                if (passes[head] == GraphTimer.GRAPH) {
                    latest = ns
                    diagnostics.onGraphSample?.invoke(ns)
                } else {
                    diagnostics.addPassSample(passes[head], ns)
                }
                diagnostics.countCompleted(delayed[head])
            } else {
                diagnostics.countDisjoint()
            }
            head = (head + 1) % ids.size
            pending--
        }
        if (latest != null) diagnostics.gpuTimeNs = latest
        return latest
    }

    override fun begin(pass: Int): Boolean {
        poll()
        for (i in 0 until pending) delayed[(head + i) % ids.size] = true
        // Another client's query may be active, and queries must not nest.
        glGetQueryiv(ELAPSED, GL_CURRENT_QUERY, result, 0)
        if (pending == ids.size || result[0] != 0) {
            diagnostics.countDropped()
            return false
        }
        val next = (head + pending) % ids.size
        passes[next] = pass
        delayed[next] = false
        glBeginQuery(ELAPSED, ids[next])
        active = true
        return true
    }

    override fun end() {
        if (!active) return
        glEndQuery(ELAPSED)
        active = false
        pending++
    }

    override fun release() = glDeleteQueries(ids.size, ids, 0)

    companion object {
        private const val ELAPSED = 0x88BF
        private const val DISJOINT = 0x8FBB

        fun supported(): Boolean =
            glGetString(GL_EXTENSIONS)?.split(' ')?.contains("GL_EXT_disjoint_timer_query") == true
    }
}
