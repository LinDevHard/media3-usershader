package com.rinwave.media3.usershader.internal.profiling

import kotlin.test.*

class ShaderTraceTest {
    private val events = mutableListOf<String>()
    private val sink = object : TraceSink {
        override fun begin(name: String) { events += name }
        override fun end() { events += "end" }
        override fun beginHold(cookie: Int) { events += "+$cookie" }
        override fun endHold(cookie: Int) { events += "-$cookie" }
    }

    @Test fun failureClosesNestedSections() {
        val trace = ShaderTrace(sink)
        assertFailsWith<IllegalStateException> {
            trace.section("graph") { trace.section("pass") { error("driver") } }
        }
        assertEquals(listOf("graph", "pass", "end", "end"), events)
    }

    @Test fun disabledTraceStillDrawsOnce() {
        val trace: ShaderTrace? = null
        var draws = 0
        trace.section("draw") { draws++ }
        assertEquals(1, draws)
    }

    @Test fun concurrentProgramsHaveSeparateHoldsAndFlushClosesOnlyOnce() {
        val first = ShaderTrace(sink)
        val second = ShaderTrace(sink)
        first.submitted(4)
        second.submitted(4)
        first.release(9)
        first.release(4)
        first.release()
        second.release()
        assertEquals(4, events.size)
        assertNotEquals(events[0], events[1])
        assertEquals(events.take(2).map { it.replace('+', '-') }, events.drop(2))
    }

    @Test fun passLabelsAreBoundedAndSingleLine() {
        val name = ShaderTrace.passName(2, true, "a|b\nc" + "z".repeat(150))
        assertEquals(127, name.length)
        assertTrue(name.startsWith("UserShader.compute[2] a b c"))
        assertEquals("UserShader.fragment[0]", ShaderTrace.passName(0, false, ""))
    }

    @Test fun overlappingLeasesUseDistinctCookiesAndCloseOnce() {
        val trace = ShaderTrace(sink)
        trace.submitted(7)
        trace.submitted(8)
        trace.submitted(9)
        assertEquals(3, events.toSet().size)
        trace.release(8)
        trace.release(8)
        trace.release()
        assertEquals(listOf(1, 0, 2).map { events[it].replace('+', '-') }, events.drop(3))
    }
}
