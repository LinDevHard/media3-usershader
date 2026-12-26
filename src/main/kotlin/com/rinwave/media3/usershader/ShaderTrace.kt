package com.rinwave.media3.usershader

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

/** GL-thread only. One output can be outstanding per program. */
internal class ShaderTrace(val sink: TraceSink = AndroidTraceSink) {
    private val cookie = cookies.incrementAndGet()
    private var pending = -1

    fun submitted(fbo: Int) {
        release()
        pending = fbo
        sink.beginHold(cookie)
    }

    fun release(fbo: Int = pending) {
        if (pending < 0 || pending != fbo) return
        pending = -1
        sink.endHold(cookie)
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
