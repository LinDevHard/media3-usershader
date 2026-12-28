package com.rinwave.media3.usershader.internal.profiling

import com.rinwave.media3.usershader.GpuTimingMethod

/**
 * Takes one sample per frame: first the whole graph, then each of [passCount] passes in turn.
 * Samples therefore never nest, which timer queries forbid, and the graph time stays free of
 * what the extra measuring points inside the graph would cost.
 */
internal class TimingCycle(
    private val timer: GraphTimer,
    private val passCount: Int,
    private val present: Boolean = false,
    pipeline: Boolean = present,
) {
    // Only fence timing can measure gaps. Keep query sampling and graph-only mode unchanged.
    private val pairGraphs = pipeline && timer.method == GpuTimingMethod.FENCE
    private var secondGraph = false
    private var turn = GraphTimer.GRAPH

    fun beginFrame() {
        if (turn == GraphTimer.GRAPH) begin()
    }

    fun pass(index: Int, draw: () -> Unit) {
        if (index != turn || index >= passCount || !begin()) return draw()
        draw()
        timer.end()
    }

    fun beginPresent() {
        if (turn == GraphTimer.PRESENT) begin()
    }

    fun endPresent() {
        if (turn == GraphTimer.PRESENT) timer.end()
    }

    /** Also closes the sample of a pass that failed. */
    fun endFrame() {
        timer.end()
        if (!sampled) return
        sampled = false
        if (pairGraphs && turn == GraphTimer.GRAPH) {
            secondGraph = !secondGraph
            if (secondGraph) return
        }
        turn = when {
            turn == GraphTimer.PRESENT -> GraphTimer.GRAPH
            turn + 1 < passCount -> turn + 1
            present -> GraphTimer.PRESENT
            else -> GraphTimer.GRAPH
        }
    }

    private var sampled = false

    /** A busy GPU gives no sample: the turn stays for the next frame. */
    private fun begin(): Boolean = timer.begin(turn).also { sampled = it }
}
