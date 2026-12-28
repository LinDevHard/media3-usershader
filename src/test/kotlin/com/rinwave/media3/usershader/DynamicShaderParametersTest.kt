package com.rinwave.media3.usershader

import com.rinwave.media3.usershader.internal.glsl.ShaderPreamble
import kotlin.test.*

class DynamicShaderParametersTest {
    private fun shader(extra: String = "", type: String = "DYNAMIC float") = UserShaderParser.parse(
        """
        //!PARAM gain
        //!TYPE $type
        1
        //!HOOK MAIN
        //!BIND HOOKED
        $extra
        vec4 hook() { return vec4(gain); }
        """.trimIndent(),
    )

    @Test fun updatesAreAtomicAndSnapshotsRemainStable() {
        val params = DynamicShaderParameters(shader())
        params["gain"] = .5f
        val snapshot = params.snapshot
        assertFailsWith<IllegalArgumentException> { params.update(mapOf("gain" to 0f, "missing" to 1f)) }
        assertFailsWith<IllegalArgumentException> { params["gain"] = Float.NaN }
        assertSame(snapshot, params.snapshot)
        params.reset()
        assertTrue(params.snapshot.isEmpty())
        assertEquals(.5f, snapshot["gain"])
    }

    @Test fun fixedAndGraphParametersStayConstants() {
        for (directive in listOf("WIDTH", "HEIGHT", "WHEN")) {
            val doc = shader("//!$directive gain")
            assertTrue(doc.dynamicNames.isEmpty())
            assertContains(ShaderPreamble.fragmentShader(doc.passes.first(), document = doc), "const float gain")
        }
        for (type in listOf("float", "CONSTANT float", "DEFINE", "DYNAMIC DEFINE")) {
            assertTrue(shader(type = type).dynamicNames.isEmpty())
        }
    }

    @Test fun pinnedFilesKeepTheirOverrides() {
        val doc = ShaderDocument.merge(listOf(shader(), shader()), listOf(mapOf("gain" to .25f)))
        assertEquals(setOf("gain"), doc.dynamicNames)
        assertContains(ShaderPreamble.fragmentShader(doc.passes[0], document = doc), "const float gain = 0.25")
        assertContains(ShaderPreamble.fragmentShader(doc.passes[1], document = doc), "uniform highp float gain")
    }

    @Test fun withParametersPinsLiveParameters() {
        assertTrue(shader().withParameters("gain" to .25f).dynamicNames.isEmpty())
    }
}
