package com.rinwave.media3.usershader

import androidx.media3.common.util.Size
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class ShaderConfigTest {
    /** Every value differs from the default. */
    private val custom = shaderConfig {
        targetSize = Size(256, 144)
        scaler = ShaderScaler.Lanczos
        programCache = ShaderProgramCache(File("unused"), 1)
        computePrecision = ComputePrecision.entries.last()
        framePacing = FramePacing.Fixed(2)
        outputBufferCount = 2
        maxGraphBytes = 1024
        passMergingEnabled = true
        lumaPackingEnabled = false
        narrowTargetsEnabled = false
        directRenderingEnabled = false
        profilingEnabled = true
        passProfilingEnabled = true
        hostProfilingEnabled = true
        pipelineProfilingEnabled = true
        tracingEnabled = true
    }

    private fun properties(value: Any) = value.javaClass.methods
        .filter { it.parameterCount == 0 && it.name.startsWith("get") && it.name != "getClass" }
        .associate { it.name to it.invoke(value) }

    @Test fun buildUponKeepsEveryValue() {
        val defaults = properties(shaderConfig {})
        for ((name, value) in properties(custom)) assertNotEquals(defaults[name], value, "$name is not covered by this test")
        assertEquals(properties(custom), properties(custom.buildUpon().build()))
        assertEquals(custom, custom.buildUpon().build())
        assertNotEquals(custom, custom.buildUpon().apply { tracingEnabled = false }.build())
    }

    @Test fun defaultsAreThoseOfTheEffect() {
        val plain = UserShaderGlEffect(ShaderDocument.EMPTY)
        val configured = UserShaderGlEffect(ShaderDocument.EMPTY, shaderConfig {})
        assertEquals(settings(plain), settings(configured))
        assertEquals(settings(ShaderDiagnostics()), settings(configured.diagnostics))
    }

    private fun settings(value: Any): Map<String, Any?> {
        val names = value.javaClass.methods.filter { it.name.startsWith("set") }.map { "get" + it.name.drop(3).substringBefore('$') }
        return properties(value).filterKeys { it in names }
    }

    @Test fun effectStartsWithTheConfig() {
        val effect = UserShaderGlEffect(ShaderDocument.EMPTY, custom)
        val expected = properties(custom)
        val applied = settings(effect) + settings(effect.diagnostics)
        assertEquals(expected.keys - "getTargetSize", applied.keys.intersect(expected.keys))
        for ((name, value) in applied) if (name in expected) assertEquals(expected[name], value, name)
    }

    @Test fun rejectsInvalidValues() {
        assertFailsWith<IllegalArgumentException> { shaderConfig { targetSize = Size(0, 10) } }
        assertFailsWith<IllegalArgumentException> { shaderConfig { scaler = ShaderScaler.Bicubic } }
        assertFailsWith<IllegalArgumentException> { shaderConfig { outputBufferCount = 4 } }
        assertFailsWith<IllegalArgumentException> { shaderConfig { maxGraphBytes = -1 } }
    }

    @Test fun adaptiveEffectTakesCommonSettings() {
        val config = shaderConfig {
            targetSize = Size(256, 144)
            maxGraphBytes = 1024
            outputBufferCount = 2
            passMergingEnabled = true
        }
        val effect = AdaptiveShaderEffect(emptyList(), 23.976, config)
        assertEquals(1024, effect.diagnostics.maxGraphBytes)
        assertEquals(2, effect.outputBufferCount)
        assertTrue(effect.diagnostics.passMergingEnabled)
        assertTrue(effect.diagnostics.profilingEnabled)
    }

    @Test fun adaptiveEffectRejectsWhatItDoesNotSupport() {
        val unsupported = listOf(
            shaderConfig { targetSize = Size(256, 144); scaler = ShaderScaler.Bicubic },
            shaderConfig { framePacing = FramePacing.Fixed(2) },
            shaderConfig { computePrecision = ComputePrecision.MIXED },
        )
        for (config in unsupported) {
            assertFailsWith<IllegalArgumentException> { AdaptiveShaderEffect(emptyList(), 24.0, config) }
        }
        assertFailsWith<IllegalArgumentException> { AdaptiveShaderEffect(emptyList(), 24, maxMemoryMb = 0) }
    }
}
