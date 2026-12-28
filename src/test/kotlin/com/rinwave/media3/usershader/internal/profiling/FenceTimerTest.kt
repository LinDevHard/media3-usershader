package com.rinwave.media3.usershader.internal.profiling

import com.rinwave.media3.usershader.FrameDurations
import com.rinwave.media3.usershader.ShaderDiagnostics
import com.rinwave.media3.usershader.ShaderTimingSamples
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FenceTimerTest {
    private class FakeFence(var time: Long = GraphFence.PENDING) : GraphFence {
        var closed = 0
        override fun signalTimeNs(): Long = time
        override fun close() { closed++ }
    }

    private val fences = mutableListOf<FakeFence>()
    private var available = true
    private val diagnostics = ShaderDiagnostics()
    private var now = 0L
    private val timer = FenceTimer(diagnostics, clock = { now }) { if (available) FakeFence().also { fences.add(it) } else null }

    private fun frame() { timer.begin(); timer.end() }

    @Test fun queueAndIdleUseAdjacentGraphsEvenWhenResultsArriveTogether() {
        diagnostics.pipeline = FramePipeline()
        now = 100
        frame()
        now = 150
        frame()
        now = 300
        frame()
        listOf(120L, 180L, 190L, 220L, 220L, 350L).forEachIndexed { i, time -> fences[i].time = time }
        timer.poll()
        val stats = checkNotNull(diagnostics.framePipeline)
        assertEquals(FrameDurations(3, 20, 40), stats.gpuQueueLatency)
        assertEquals(FrameDurations(2, 0, 80), stats.gpuIdleEstimate)
    }

    @Test fun gapsNeverBridgeUnmeasuredFramesOrFlush() {
        diagnostics.pipeline = FramePipeline()
        fun graph() {
            now += 100
            frame()
            fences[fences.size - 2].time = now
            fences.last().time = now + 50
            timer.poll()
        }
        graph()
        available = false
        frame()
        available = true
        graph()
        timer.discontinuity()
        graph()
        timer.begin(GraphTimer.PRESENT)
        timer.end()
        fences[fences.size - 2].time = now + 60
        fences.last().time = now + 70
        graph()
        frame()
        fences[fences.size - 2].time = GraphFence.INVALID
        graph()
        assertNull(diagnostics.framePipeline?.gpuIdleEstimate)
        assertEquals(5, diagnostics.framePipeline?.gpuQueueLatency?.samples)
        graph()
        assertEquals(FrameDurations(1, 50, 50), diagnostics.framePipeline?.gpuIdleEstimate)
    }

    @Test fun reportsTheTimeBetweenFencesOnceBothSignal() {
        frame()
        assertNull(timer.poll())
        fences[0].time = 1_000
        assertNull(timer.poll())
        fences[1].time = 6_000
        assertEquals(5_000, timer.poll())
        assertEquals(5_000, diagnostics.gpuTimeNs)
        assertTrue(fences.all { it.closed == 1 })
        assertNull(timer.poll(), "a sample must be reported once")
        assertEquals(5_000, diagnostics.gpuTimeNs)
    }

    @Test fun idleTimeBeforeTheFrameIsNotCounted() {
        // Adreno gives a fence without new work the time its previous work finished.
        now = 1_000
        frame()
        fences[0].time = 200
        fences[1].time = 1_500
        assertEquals(500, timer.poll())
    }

    @Test fun handsOverEverySampleOnceEvenWhenSeveralFinishTogether() {
        val samples = mutableListOf<Long>()
        diagnostics.onGraphSample = { samples += it }
        repeat(2) { frame() }
        timer.begin(0)
        timer.end()
        listOf(0L, 10L, 10L, 40L, 40L, 45L).forEachIndexed { i, time -> fences[i].time = time }
        repeat(3) { timer.poll() }
        assertEquals(listOf(10L, 30L), samples)
    }

    @Test fun keepsTheNewestOfSeveralFinishedFrames() {
        repeat(2) { frame() }
        listOf(0L, 10L, 10L, 40L).forEachIndexed { i, time -> fences[i].time = time }
        assertEquals(30, timer.poll())
    }

    @Test fun skipsFramesInsteadOfWaitingForABusyGpu() {
        repeat(17) { frame() }
        assertEquals(16, fences.size)
        fences[0].time = 1
        fences[1].time = 3
        frame()
        assertEquals(18, fences.size)
        assertEquals(2, diagnostics.gpuTimeNs)
    }

    @Test fun invalidFencesProduceNoSample() {
        frame()
        fences[0].time = GraphFence.INVALID
        fences[1].time = 50
        assertNull(timer.poll())
        assertTrue(fences.all { it.closed == 1 })
        frame()
        fences[2].time = 60
        fences[3].time = 70
        assertEquals(10, timer.poll())
    }

    @Test fun failedFenceCreationSkipsTheFrame() {
        available = false
        frame()
        available = true
        timer.begin()
        available = false
        timer.end()
        assertEquals(1, fences.single().closed)
        assertNull(timer.poll())
    }

    @Test fun passSamplesDoNotChangeTheGraphTime() {
        diagnostics.startPasses(passes(2))
        frame()
        assertTrue(timer.begin(pass = 1))
        timer.end()
        listOf(0L, 100L, 200L, 230L).forEachIndexed { i, time -> fences[i].time = time }
        assertEquals(100, timer.poll())
        assertEquals(100, diagnostics.gpuTimeNs)
        assertEquals(listOf(null, 30L), diagnostics.passTimings.map { it.gpuTimeNs })
    }

    @Test fun beginTellsWhetherASampleStarted() {
        repeat(8) { frame() }
        assertFalse(timer.begin(pass = 0))
    }

    @Test fun framesWithoutASampleAreCountedAsDropped() {
        repeat(10) { frame() }
        assertEquals(ShaderTimingSamples(completed = 0, delayed = 0, dropped = 2, disjoint = 0), diagnostics.timingSamples)
        available = false
        fences.forEach { it.time = 10 }
        frame()
        assertEquals(3, diagnostics.timingSamples.dropped)
    }

    @Test fun aSampleThatIsNotReadyByTheNextFrameIsDelayed() {
        frame()
        fences[0].time = 0
        fences[1].time = 10
        frame()
        assertEquals(ShaderTimingSamples(completed = 1), diagnostics.timingSamples)
        // The second sample misses two frames but counts once.
        repeat(2) { frame() }
        fences[2].time = 10
        fences[3].time = 30
        timer.poll()
        assertEquals(ShaderTimingSamples(completed = 2, delayed = 1), diagnostics.timingSamples)
    }

    @Test fun samplesWithoutAUsableTimeAreCountedAsDisjoint() {
        repeat(2) { frame() }
        fences[0].time = GraphFence.INVALID
        fences[1].time = 50
        fences[2].time = 60
        fences[3].time = 60
        timer.poll()
        assertEquals(ShaderTimingSamples(disjoint = 2), diagnostics.timingSamples)
    }

    @Test fun passSamplesAreCountedToo() {
        diagnostics.startPasses(passes(1))
        timer.begin(pass = 0)
        timer.end()
        fences[0].time = 0
        fences[1].time = 10
        timer.poll()
        assertEquals(1, diagnostics.timingSamples.completed)
    }

    @Test fun releaseClosesEverything() {
        frame()
        timer.begin()
        timer.release()
        assertTrue(fences.size == 3 && fences.all { it.closed == 1 })
    }
}
