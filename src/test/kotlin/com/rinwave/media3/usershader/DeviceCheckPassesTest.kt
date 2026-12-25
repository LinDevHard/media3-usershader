package com.rinwave.media3.usershader

import kotlin.test.Test
import kotlin.test.assertEquals

/** Which passes the on-device import check hands to the driver. */
class DeviceCheckPassesTest {
    private val document = UserShaderParser.parse(
        """
        //!PARAM extra
        //!TYPE float
        0
        //!HOOK MAIN
        //!DESC upscale
        //!WHEN OUTPUT.w MAIN.w >
        vec4 hook() { return vec4(1.0); }
        //!HOOK MAIN
        //!DESC downscale
        //!WHEN OUTPUT.w MAIN.w <
        vec4 hook() { return vec4(1.0); }
        //!HOOK MAIN
        //!DESC optional
        //!WHEN extra 0 >
        vec4 hook() { return vec4(1.0); }
        //!HOOK RGB
        //!DESC never
        vec4 hook() { return vec4(1.0); }
        """.trimIndent(),
    )

    private fun active(values: Map<String, Float> = emptyMap()) =
        UserShaderValidator.activePlans(document, RuntimeCapabilities.ES31, values)
            .flatMap { it.passes }.map { it.pass.desc }.toSet()

    @Test fun coversPassesActiveAtAnyCommonScale() = assertEquals(setOf("upscale", "downscale"), active())

    @Test fun parameterValuesActivateOptionalPasses() =
        assertEquals(setOf("upscale", "downscale", "optional"), active(mapOf("extra" to 1f)))
}
