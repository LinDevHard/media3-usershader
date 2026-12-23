package com.rinwave.media3.usershader

import kotlin.test.Test
import kotlin.test.assertIs

class ExpressionValidationTest {
    @Test
    fun invalidExpressionsAreReportedWithoutThrowing() {
        for (directive in listOf("WIDTH", "HEIGHT", "WHEN")) {
            for (expression in listOf("", "MAIN.w +", "0 0 /", "1 0 /", "2 0 %", "NaN", "Infinity", "1 2", "!", "1e30 1e30 * 0 >")) {
                val source = "//!HOOK MAIN\n//!BIND HOOKED\n//!$directive $expression\nvec4 hook(){return vec4(1.0);}"
                assertIs<ShaderCheck.Invalid>(UserShaderValidator.check(source), "$directive $expression")
            }
        }
    }

    @Test
    fun malformedSizeIsInvalidEvenWhenThePassIsSkipped() {
        val source = "//!HOOK MAIN\n//!WHEN 0\n//!WIDTH MAIN.w +\nvec4 hook(){return vec4(1.0);}"
        assertIs<ShaderCheck.Invalid>(UserShaderValidator.check(source))
    }

    @Test
    fun unrepresentableDimensionIsInvalid() {
        val source = "//!HOOK MAIN\n//!WIDTH 1e20\nvec4 hook(){return vec4(1.0);}"
        assertIs<ShaderCheck.Invalid>(UserShaderValidator.check(source))
    }
}
