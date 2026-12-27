package com.rinwave.media3.usershader

import androidx.media3.common.util.Size
import kotlin.test.*

class CandidateSelectionTest {
    private val candidates = listOf("best", "good", "light").map { ShaderCandidate(it, ShaderDocument.EMPTY) }
    private val measured = mutableListOf<String>()

    private fun select(
        known: Map<String, Measurement> = emptyMap(),
        fresh: Map<String, Measurement> = emptyMap(),
        overloaded: Set<String> = emptySet(),
    ) = selectCandidate(
        candidates, limitNs = 100, maxBytes = 1000, candidates.filter { it.name in overloaded }.toSet(), { known[it.name] },
    ) { candidate -> measured += candidate.name; fresh[candidate.name] }.map { it.status }

    private fun timed(ns: Long, bytes: Long = 10) = Measurement.Timed(ns, bytes)

    @Test fun takesTheFirstThatFitsAndMeasuresNoFurther() {
        assertEquals(
            listOf(CandidateStatus.TOO_SLOW, CandidateStatus.SELECTED, CandidateStatus.NOT_NEEDED),
            select(fresh = mapOf("best" to timed(101), "good" to timed(100), "light" to timed(1))),
        )
        assertEquals(listOf("best", "good"), measured)
    }

    @Test fun knownTimesAreNotMeasuredAgain() {
        select(known = mapOf("best" to timed(200), "good" to timed(50)))
        assertEquals(emptyList(), measured)
    }

    @Test fun everyReasonToRefuseIsReported() {
        assertEquals(
            listOf(CandidateStatus.UNSUPPORTED, CandidateStatus.OVER_MEMORY, CandidateStatus.INACTIVE),
            select(mapOf("best" to Measurement.Unsupported("x"), "good" to timed(1, 1001), "light" to Measurement.Inactive)),
        )
        assertEquals(
            listOf(CandidateStatus.OVER_MEMORY, CandidateStatus.OVERLOADED, CandidateStatus.SELECTED),
            select(mapOf("best" to Measurement.OverMemory(2000), "good" to timed(1), "light" to timed(1)), overloaded = setOf("good")),
        )
    }

    @Test fun withoutAKnownFitTheLastUnmeasuredIsTheBestGuess() {
        assertEquals(listOf(CandidateStatus.NOT_MEASURED, CandidateStatus.SELECTED, CandidateStatus.TOO_SLOW), select(mapOf("light" to timed(500))))
        assertEquals(listOf(CandidateStatus.NOT_MEASURED, CandidateStatus.NOT_MEASURED, CandidateStatus.SELECTED), select(mapOf("light" to timed(5))))
    }

    @Test fun estimatesFollowThePixels() {
        assertEquals(timed(225, 90), timed(100, 40).scaled(Size(1280, 720), Size(1920, 1080)))
    }

    @Test fun theFingerprintDependsOnContentsOnly() {
        fun shader(body: String = "1.0", data: String = "00000000", width: String = "MAIN.w") = """
            //!PARAM strength
            //!TYPE float
            0.5
            //!TEXTURE LUT
            //!SIZE 1 1
            //!FORMAT rgba8
            $data
            //!HOOK MAIN
            //!BIND HOOKED
            //!BIND LUT
            //!WIDTH $width
            vec4 hook() { return vec4($body); }
        """.trimIndent()
        fun print(text: String = shader(), values: Map<String, Float> = emptyMap(), precision: ComputePrecision = ComputePrecision.HIGH) =
            ShaderCandidate("a", UserShaderParser.parse(text), values, precision).fingerprint
        assertEquals(print(), print())
        val different = listOf(
            print(), print(shader(body = "0.5")), print(shader(data = "00000001")), print(shader(width = "MAIN.w 2 *")),
            print(values = mapOf("strength" to 1f)), print(precision = ComputePrecision.MIXED),
        )
        assertEquals(different.size, different.toSet().size)
    }

    @Test fun measuringEnds() {
        val ms = 1_000_000L
        assertFalse(isMeasured(0, 9000 * ms))
        assertTrue(isMeasured(1, 1000 * ms))
        assertFalse(isMeasured(7, 600 * ms))
        assertTrue(isMeasured(8, 600 * ms))
        assertTrue(isMeasured(30, 60 * ms))
        assertEquals(5, typicalTime(listOf(90, 80, 5, 6, 4)))
        assertEquals(7, typicalTime(listOf(7)))
    }
}
