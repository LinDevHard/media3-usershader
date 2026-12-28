package com.rinwave.media3.usershader

import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ShaderDiagnosticsSnapshotTest {
    private val diagnostics = ShaderDiagnostics()

    /** Like the GL thread: every result of graph [index] carries its index. */
    private fun configure(index: Int) {
        diagnostics.graph = null
        diagnostics.resetPlanning()
        diagnostics.frameCounts = ShaderFrameCounts()
        diagnostics.plannedMemory = ShaderMemoryEstimate(index.toLong(), 0, 0)
        diagnostics.mergedPassCount = index
        diagnostics.frameCounts = ShaderFrameCounts(received = index.toLong())
        diagnostics.gpuTimeNs = index.toLong()
        diagnostics.graph = ShaderGraphRuntimeStats(index, index, emptyList())
    }

    @Test fun isNullWithoutAGraph() {
        assertNull(diagnostics.snapshot())
        configure(1)
        assertNotNull(diagnostics.snapshot())
        diagnostics.graph = null
        assertNull(diagnostics.snapshot())
    }

    @Test fun keepsItsValues() {
        configure(1)
        val first = diagnostics.snapshot()!!
        configure(2)
        assertEquals(1, first.graph.outputWidth)
        assertEquals(1L, first.timing.gpuTimeNs)
        assertEquals(2L, diagnostics.snapshot()!!.timing.gpuTimeNs)
    }

    @Test fun neverMixesTwoGraphs() {
        val writer = thread { for (index in 1..200_000) configure(index) }
        var seen = 0
        while (writer.isAlive || seen == 0) {
            val snapshot = diagnostics.snapshot() ?: continue
            val index = snapshot.graph.outputWidth
            assertEquals(index, snapshot.optimizations.mergedPassCount)
            assertEquals(index.toLong(), snapshot.memory?.targetBytes)
            assertEquals(index.toLong(), snapshot.frames.received)
            assertEquals(index.toLong(), snapshot.timing.gpuTimeNs)
            seen++
        }
        writer.join()
    }
}
