package com.rinwave.media3.usershader.internal.adaptive

import java.io.File
import java.nio.file.Files
import kotlin.test.*

class PlaybackProfileTest {
    private val folder = Files.createTempDirectory("playback").toFile()
    private val file = File(folder, "sub/playback")
    /** A new instance, as after a restart. */
    private val store get() = PlaybackProfileStore(file)
    private val recorder = PlaybackRecorder()
    private val ms = 1_000_000L
    private var now = 0L

    @AfterTest fun cleanUp() { folder.deleteRecursively() }

    private fun play(seconds: Int, gpuMs: Long = 10) = repeat(seconds * 25) {
        now += 40 * ms
        recorder.frame(now)
        recorder.sample(gpuMs * ms, now)
    }

    private fun histogram(vararg times: Long) = TimeHistogram().apply { times.forEach { add(it * ms) } }

    private fun assertNear(expected: Long, actual: Long?) =
        assertTrue(actual != null && actual in (expected * 97 / 100)..(expected * 103 / 100), "$actual instead of $expected")

    @Test fun percentilesAreCloseEnough() {
        val times = histogram(*LongArray(100) { it + 1L })
        assertNear(50 * ms, times.percentile(0.5))
        assertNear(95 * ms, times.percentile(0.95))
        assertNull(TimeHistogram().percentile(0.5))
        assertEquals("$times", "${TimeHistogram.parse("$times")}")
        for (broken in listOf("", "1", "1:", "a:1", "-1:1", "1:0")) assertNull(TimeHistogram.parse(broken), broken)
    }

    @Test fun newSamplesOutweighOldOnes() {
        var times = TimeHistogram(mapOf(100 to TimeHistogram.MAX_SAMPLES))
        repeat(3) { times += TimeHistogram(mapOf(120 to TimeHistogram.MAX_SAMPLES / 2)) }
        assertTrue(times.total <= TimeHistogram.MAX_SAMPLES)
        assertEquals(TimeHistogram(mapOf(120 to 1)).percentile(0.5), times.percentile(0.5))
    }

    @Test fun onlyWarmPlaybackCounts() {
        recorder.switchTo("a")
        play(29)
        now += 6_000 * ms
        play(29)
        assertEquals(emptyMap(), recorder.finish())
        recorder.switchTo("a")
        play(5)
        // Another shader does not cool the GPU.
        recorder.switchTo("b")
        play(2)
        assertEquals(setOf("a", "b"), recorder.finish().keys)
    }

    @Test fun onlySessionsWithoutOverloadSucceed() {
        recorder.switchTo("slow")
        play(40, gpuMs = 50)
        recorder.overloaded()
        recorder.switchTo("fast")
        play(1)
        recorder.switchTo(null)
        play(1)
        val result = recorder.finish()
        assertEquals(mapOf("slow" to false, "fast" to true), result.mapValues { it.value.succeeded })
        assertEquals(25, result.getValue("fast").times.total)
        assertEquals(emptyMap(), recorder.finish())
    }

    @Test fun savesOnceAMinuteWithoutCountingTwice() {
        recorder.switchTo("a")
        play(59)
        assertEquals(emptyMap(), recorder.due(now))
        play(2)
        val first = recorder.due(now).getValue("a")
        assertFalse(first.succeeded)
        assertEquals(emptyMap(), recorder.due(now))
        play(1)
        val rest = recorder.finish().getValue("a")
        assertEquals(25, rest.times.total)
        assertTrue(rest.succeeded)
    }

    @Test fun keepsTheHighestThermalStatusOfASession() {
        recorder.switchTo("a")
        recorder.thermal(3)
        play(29)
        for (status in listOf(1, 2, 1)) {
            recorder.thermal(status)
            play(1)
        }
        assertEquals(2, recorder.finish().getValue("a").thermalStatus)
    }

    @Test fun addsUpSessionsAcrossRestarts() {
        assertNull(store.find("a"))
        store.add(mapOf("a" to PlaybackDelta(histogram(10, 10), 2, succeeded = true)), nowMs = 5)
        store.add(mapOf("a" to PlaybackDelta(histogram(20), null, succeeded = false), "b" to PlaybackDelta(histogram(1), 0, true)), nowMs = 7)
        val profile = store.find("a")!!
        assertEquals(3, profile.frames)
        assertEquals(1, profile.sessions)
        assertNull(profile.thermalStatus)
        assertEquals(7, profile.lastMeasuredMs)
        assertNear(10 * ms, profile.times.percentile(0.5))
        assertNear(20 * ms, profile.times.percentile(0.95))
        store.clear()
        assertNull(store.find("a"))
    }

    /** All new samples may have been saved already when a player is released. */
    @Test fun aSuccessWithoutNewSamplesCounts() {
        store.add(mapOf("a" to PlaybackDelta(histogram(10), 0, succeeded = false)), nowMs = 1)
        store.add(mapOf("a" to PlaybackDelta(TimeHistogram(), 0, succeeded = true)), nowMs = 2)
        assertEquals(1, store.find("a")!!.sessions)
    }

    @Test fun survivesDamageAndStaysSmall() {
        file.parentFile!!.mkdirs()
        file.writeText("garbage\na 1 1 0 5 x\nb 1 1 - 5 3:1\nc 1 1")
        assertNull(store.find("a"))
        assertNotNull(store.find("b"))
        store.add(List(ShaderProfileStore.MAX_ENTRIES) { "k$it" to PlaybackDelta(histogram(1), 0, true) }.toMap(), nowMs = 1)
        assertNull(store.find("b"))
        assertEquals(ShaderProfileStore.MAX_ENTRIES, file.readLines().size)
        assertEquals(listOf("playback"), file.parentFile!!.list()!!.toList())
    }
}
