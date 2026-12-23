package com.rinwave.media3.usershader

import kotlin.test.Test
import kotlin.test.assertEquals

class ParserCompatibilityTest {
    @Test
    @Suppress("DEPRECATION")
    fun legacyParserReturnsTheSameDocument() {
        val source = """
            //!HOOK MAIN
            //!BIND HOOKED
            vec4 hook() { return HOOKED_tex(HOOKED_pos); }
        """.trimIndent()
        assertEquals(UserShaderParser.parse(source), MpvUserShaderParser.parse(source = source))
    }
}
