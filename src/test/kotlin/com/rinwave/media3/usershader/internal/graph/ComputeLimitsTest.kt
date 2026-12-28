package com.rinwave.media3.usershader.internal.graph

import com.rinwave.media3.usershader.UserShaderException
import com.rinwave.media3.usershader.UserShaderParser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ComputeLimitsTest {
    private val limits = ComputeLimits(256, 128, 256, 32, 16)
    private fun pass(size: String, width: Int = 512, height: Int = 256): PlannedPass {
        val source = "//!HOOK MAIN\n//!COMPUTE $size\nvoid hook() {}"
        return PlannedPass(UserShaderParser.parse(source).passes.single(), "MAIN", "MAIN", width, height)
    }

    @Test
    fun invocationAndAxisBoundsAreIndependent() {
        limits.check(pass("16 16"))
        limits.check(pass("16 16 256 1"))
        for (size in listOf("16 16 1 129", "16 16 257 1", "16 16 32 16", "16 16 65536 65536")) {
            assertFailsWith<UserShaderException> { limits.check(pass(size)) }
        }
    }

    @Test
    fun dispatchUsesBlockSizeAndRoundsUpWithoutOverflow() {
        assertEquals(1, groupCount(4096, Int.MAX_VALUE))
        limits.check(pass("16 16 8 8"))
        assertFailsWith<UserShaderException> { limits.check(pass("16 16 8 8", width = 513)) }
        assertFailsWith<UserShaderException> { limits.check(pass("16 16 8 8", height = 257)) }
    }
}
