package com.rinwave.media3.usershader.internal.adaptive

import androidx.media3.common.util.Size
import com.rinwave.media3.usershader.CandidateReport
import com.rinwave.media3.usershader.CandidateStatus
import com.rinwave.media3.usershader.ComputePrecision
import com.rinwave.media3.usershader.SelectionReason
import com.rinwave.media3.usershader.ShaderCandidate
import com.rinwave.media3.usershader.ShaderDocument
import com.rinwave.media3.usershader.ShaderSelection
import com.rinwave.media3.usershader.UserShaderParser
import com.rinwave.media3.usershader.internal.graph.ShaderGraphPlanner
import com.rinwave.media3.usershader.internal.graph.forecast
import kotlin.test.*

class CandidateSelectionTest {
    private val candidates = listOf("best", "good", "light").map { ShaderCandidate(it, ShaderDocument.EMPTY) }
    private val measured = mutableListOf<String>()

    private fun select(
        known: Map<String, Measurement> = emptyMap(),
        fresh: Map<String, Measurement> = emptyMap(),
        overloaded: Set<String> = emptySet(),
    ) = selectCandidate(
        candidates.flatMap { it.variants }, limitNs = 100, maxBytes = 1000,
        candidates.flatMap { it.variants }.filter { it.candidate.name in overloaded }.toSet(), { known[it.candidate.name] },
    ) { variant -> measured += variant.candidate.name; fresh[variant.candidate.name] }.map { it.status }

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

    private val small = Size(1280, 720)
    private val large = Size(1920, 1080)

    /** For a 1080p target, measured at 720p with 100 ns and 40 bytes. */
    private fun forecast(shader: String, size: Size = large, measured: Pair<Measurement.Timed, Size>? = timed(100, 40) to small, maxBytes: Long = 1000) =
        forecast(
            size, maxBytes, measured,
            plan = { ShaderGraphPlanner.plan(UserShaderParser.parse(shader), it.width, it.height, large.width, large.height) },
            memory = { 50L * it.passes.size },
        )

    private fun pass(whenLine: String = "", size: String = "") = "//!HOOK MAIN\n//!BIND HOOKED\n$whenLine${size}vec4 hook() { return vec4(1.0); }\n"
    private val upscales = "//!WHEN OUTPUT.w HOOKED.w >\n"

    @Test fun estimatesFollowThePixelsButPlanTheMemory() {
        assertEquals(timed(225, 50), forecast(pass()))
        assertEquals(timed(100, 50), forecast(pass(), large, timed(100, 40) to large))
    }

    @Test fun aShaderWithoutPassesAtTheNewSizeIsInactive() {
        assertEquals(Measurement.Inactive, forecast(pass(upscales)))
        assertEquals(Measurement.Inactive, forecast(pass(upscales), measured = null))
    }

    @Test fun aTimeOfOtherPassesSaysNothing() {
        assertNull(forecast(pass() + pass(upscales)))
        assertNull(forecast(pass(), measured = null))
        // From two passes to one, and back.
        assertNull(forecast(pass() + pass(upscales), small, timed(100) to large))
    }

    @Test fun planningAloneFindsWhatCannotRun() {
        assertEquals(Measurement.OverMemory(100), forecast(pass() + pass(), measured = null, maxBytes = 99))
        assertIs<Measurement.Unsupported>(forecast(pass(size = "//!WIDTH HOOKED.w 1920 -\n")))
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
            ShaderCandidate("a", UserShaderParser.parse(text), values, precision).fingerprint(precision)
        assertEquals(print(), print())
        val different = listOf(
            print(), print(shader(body = "0.5")), print(shader(data = "00000001")), print(shader(width = "MAIN.w 2 *")),
            print(values = mapOf("strength" to 1f)), print(precision = ComputePrecision.MIXED),
        )
        assertEquals(different.size, different.toSet().size)
    }

    @Test fun aCandidateDoesNotFollowTheMapOfTheCaller() {
        fun candidate(values: Map<String, Float>) = ShaderCandidate("a", ShaderDocument.EMPTY, values)
        fun ShaderCandidate.print() = fingerprint(ComputePrecision.HIGH)
        val expected = candidate(mapOf("gain" to 1f)).print()
        val values = mutableMapOf("gain" to 1f)
        val early = candidate(values)
        val late = candidate(values)
        assertEquals(expected, early.print())
        values["gain"] = 3f
        for (candidate in listOf(early, late)) {
            assertEquals(mapOf("gain" to 1f), candidate.paramValues)
            assertEquals(expected, candidate.print())
        }
    }

    private fun bundled(name: String, vararg precisions: ComputePrecision) =
        ShaderCandidate(name, UserShaderParser.parse(checkNotNull(javaClass.getResource("/usershader/$name")).readText()), precisions.toList())

    @Test fun onlyPrecisionsThatMakeADifferenceAreTried() {
        val all = ComputePrecision.entries.toTypedArray()
        assertEquals(all.toList(), bundled("ArtCNN_C4F16.glsl", *all).variants.map { it.precision })
        assertEquals(all.toList(), bundled("CuNNy-2x12-DS.glsl", *all).variants.map { it.precision })
        for (name in listOf("ravu-lite-r3.hook", "Anime4K_Upscale_CNN_x2_S.glsl")) {
            assertEquals(listOf(ComputePrecision.HIGH), bundled(name, *all).variants.map { it.precision }, name)
        }
        val given = arrayOf(ComputePrecision.MIXED, ComputePrecision.HIGH, ComputePrecision.MIXED)
        assertEquals(given.take(2), bundled("ArtCNN_C4F16.glsl", *given).variants.map { it.precision })
        assertFailsWith<IllegalArgumentException> { bundled("ArtCNN_C4F16.glsl") }
    }

    @Test fun everyPrecisionIsTriedBeforeTheNextShader() {
        val shaders = listOf(bundled("CuNNy-2x12-DS.glsl", *ComputePrecision.entries.toTypedArray()), candidates.last())
        val times = mapOf(ComputePrecision.HIGH to 300L, ComputePrecision.MIXED_STORAGE to 200L, ComputePrecision.MIXED to 90L)
        fun select(vararg overloaded: ShaderVariant) = selectCandidate(
            shaders.flatMap { it.variants }, limitNs = 100, maxBytes = 1000, overloaded.toSet(),
            { if (it.candidate === shaders[0]) timed(times.getValue(it.precision)) else timed(1) },
        )
        val reports = select()
        assertEquals(
            listOf(CandidateStatus.TOO_SLOW, CandidateStatus.TOO_SLOW, CandidateStatus.SELECTED, CandidateStatus.NOT_NEEDED),
            reports.map { it.status },
        )
        assertEquals(ComputePrecision.entries + ComputePrecision.HIGH, reports.map { it.computePrecision })
        assertEquals(ComputePrecision.MIXED, ShaderSelection(shaders[0], SelectionReason.START, 1, 1, reports).computePrecision)
        assertEquals(CandidateStatus.SELECTED, select(ShaderVariant(shaders[0], ComputePrecision.MIXED)).last().status)
    }

    @Test fun aReportKeepsItsPrecision() {
        val shader = bundled("CuNNy-2x12-DS.glsl", ComputePrecision.HIGH, ComputePrecision.MIXED)
        val mixed = CandidateReport(shader, CandidateStatus.SELECTED, 1, 2, null, ComputePrecision.MIXED)
        assertEquals(ComputePrecision.MIXED, mixed.copy(detail = "x").computePrecision)
        assertEquals(mixed, mixed.copy())
        assertNotEquals(mixed, CandidateReport(shader, CandidateStatus.SELECTED, 1, 2))
        assertEquals(ComputePrecision.HIGH, mixed.copy(candidate = candidates[0]).computePrecision)
    }

    @Test fun measuringEnds() {
        val ms = 1_000_000L
        assertFalse(isWarm(0, 9000 * ms))
        assertTrue(isWarm(15, 60 * ms))
        assertFalse(isWarm(3, 300 * ms))
        assertTrue(isWarm(4, 300 * ms))
        assertTrue(isWarm(1, 1500 * ms))
        assertFalse(isMeasured(1, 9000 * ms))
        assertFalse(isMeasured(7, 60 * ms))
        assertTrue(isMeasured(8, 60 * ms))
        assertTrue(isMeasured(2, 160 * ms))
    }

    private fun frames(vararg times: Pair<Long?, Long>) = times.map { (gpu, wall) -> FrameTime(gpu, wall) }

    @Test fun everyPictureHasItsOwnTime() {
        val times = mapOf("flat" to frames(5L to 9L, 4L to 9L, 90L to 99L), "film" to frames(8L to 11L, 7L to 10L))
        assertEquals(mapOf("flat" to 5L, "film" to 7L), typicalTimes(times))
    }

    @Test fun missingGpuTimesAreReplacedForAllPictures() {
        val times = mapOf("flat" to frames(5L to 9L, 5L to 9L), "film" to frames(null to 11L, null to 12L, 1L to 13L))
        assertEquals(mapOf("flat" to 9L, "film" to 12L), typicalTimes(times))
    }

    @Test fun aRepeatWithGpuTimesIsNotComparedWithWallTimes() {
        val times = mapOf("flat" to frames(null to 35L, null to 35L), "film" to frames(12L to 19L, 12L to 19L))
        val again = mapOf("flat" to frames(18L to 34L, 18L to 34L))
        assertEquals(mapOf("flat" to 34L, "film" to 19L), typicalTimes(times, again))
    }

    @Test fun aRepeatWithoutGpuTimesMakesWallTimesCountForAllPictures() {
        val times = mapOf("flat" to frames(18L to 35L, 18L to 35L), "film" to frames(12L to 19L, 12L to 19L))
        val again = mapOf("flat" to frames(null to 34L, null to 34L))
        assertEquals(mapOf("flat" to 34L, "film" to 19L), typicalTimes(times, again))
    }

    @Test fun theShorterOfTwoRunsCounts() {
        val times = mapOf("flat" to frames(5L to 9L, 5L to 9L), "film" to frames(8L to 11L, 8L to 11L))
        assertEquals(mapOf("flat" to 5L, "film" to 7L), typicalTimes(times, mapOf("film" to frames(7L to 12L, 7L to 12L))))
        assertEquals(mapOf("flat" to 5L, "film" to 8L), typicalTimes(times, mapOf("film" to frames(9L to 10L, 9L to 10L))))
    }
}
