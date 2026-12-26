package com.rinwave.media3.usershader

/** Host measurements for a single graph pass, in execution order. Compute call times are wall times. */
public data class ShaderHostTiming(
    public val pass: RuntimeShaderPass,
    public val threadCpu: FrameDurations?,
    public val wall: FrameDurations?,
    public val dispatch: FrameDurations?,
    public val barrier: FrameDurations?,
    public val flush: FrameDurations?,
)

/** One GL writer. Publish all measurements together only after a successful draw. */
internal class HostPassProfiler(
    private val pass: RuntimeShaderPass,
    private val wallClock: () -> Long = System::nanoTime,
    private val cpuClock: () -> Long = android.os.Debug::threadCpuTimeNanos,
) {
    private val cpu = DurationWindow()
    private val wall = DurationWindow()
    private val dispatch = DurationWindow()
    private val barrier = DurationWindow()
    private val flush = DurationWindow()
    private var dispatchNs = -1L
    private var barrierNs = -1L
    private var flushNs = -1L

    fun wrap(draw: () -> Unit): () -> Unit = {
        dispatchNs = -1
        barrierNs = -1
        flushNs = -1
        val start = wallClock()
        val active = cpuClock()
        draw()
        val endCpu = cpuClock()
        val elapsed = wallClock() - start
        synchronized(this) {
            wall.add(elapsed)
            if (active >= 0 && endCpu >= active) cpu.add(endCpu - active)
            if (dispatchNs >= 0) dispatch.add(dispatchNs)
            if (barrierNs >= 0) barrier.add(barrierNs)
            if (flushNs >= 0) flush.add(flushNs)
        }
    }

    enum class Call { DISPATCH, BARRIER, FLUSH }

    fun now() = wallClock()

    fun record(call: Call, start: Long) {
        val ns = wallClock() - start
        when (call) {
            Call.DISPATCH -> dispatchNs = ns
            Call.BARRIER -> barrierNs = ns
            Call.FLUSH -> flushNs = ns
        }
    }

    @Synchronized fun snapshot() = ShaderHostTiming(
        pass, cpu.snapshot(), wall.snapshot(), dispatch.snapshot(), barrier.snapshot(), flush.snapshot(),
    )

    @Synchronized fun reset() {
        cpu.clear()
        wall.clear()
        dispatch.clear()
        barrier.clear()
        flush.clear()
    }
}

internal inline fun HostPassProfiler?.measure(call: HostPassProfiler.Call, block: () -> Unit) {
    if (this == null) return block()
    val start = now()
    block()
    record(call, start)
}
