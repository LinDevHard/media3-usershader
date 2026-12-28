package com.rinwave.media3.usershader.internal.profiling

import android.os.Build
import android.os.Trace
import java.util.concurrent.atomic.AtomicInteger

internal interface TraceSink {
    fun begin(name: String)
    fun end()
    fun beginHold(cookie: Int)
    fun endHold(cookie: Int)
}

private object AndroidTraceSink : TraceSink {
    private const val HOLD = "UserShader.outputHold"
    override fun begin(name: String) = Trace.beginSection(name)
    override fun end() = Trace.endSection()
    override fun beginHold(cookie: Int) {
        if (Build.VERSION.SDK_INT >= 29) Trace.beginAsyncSection(HOLD, cookie)
    }
    override fun endHold(cookie: Int) {
        if (Build.VERSION.SDK_INT >= 29) Trace.endAsyncSection(HOLD, cookie)
    }
}

/** GL-thread only. Each outstanding output needs a distinct async cookie. */
internal class ShaderTrace(val sink: TraceSink = AndroidTraceSink) {
    private val ids = IntArray(3) { cookies.incrementAndGet() }
    private val pending = IntArray(ids.size) { -1 }

    fun submitted(fbo: Int) {
        release(fbo)
        val slot = pending.indexOf(-1)
        if (slot < 0) return
        pending[slot] = fbo
        sink.beginHold(ids[slot])
    }

    fun release(fbo: Int? = null) {
        for (i in pending.indices) {
            if (pending[i] < 0 || (fbo != null && pending[i] != fbo)) continue
            pending[i] = -1
            sink.endHold(ids[i])
        }
    }

    companion object {
        private val cookies = AtomicInteger()

        // Build once at configure time. Android limits section names to 127 characters.
        fun passName(index: Int, compute: Boolean, description: String): String {
            val kind = if (compute) "compute" else "fragment"
            return "UserShader.$kind[$index] $description".take(127)
                .map { if (it == '|' || it.isISOControl() || it.isSurrogate()) ' ' else it }
                .joinToString("").trimEnd()
        }
    }
}

internal inline fun <T> ShaderTrace?.section(name: String, block: () -> T): T {
    if (this == null) return block()
    sink.begin(name)
    return try {
        block()
    } finally {
        sink.end()
    }
}
